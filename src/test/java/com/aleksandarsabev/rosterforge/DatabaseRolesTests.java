package com.aleksandarsabev.rosterforge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.aleksandarsabev.rosterforge.eventstore.EventStore;
import com.aleksandarsabev.rosterforge.eventstore.ExpectedVersion;
import com.aleksandarsabev.rosterforge.eventstore.NewEvent;
import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;

/**
 * ADR-0004 §5 and INF-3: each role the running app uses can do what it needs and nothing
 * more (V7). Each check runs as that role through {@code SET LOCAL ROLE} in a transaction
 * that is rolled back, so Postgres checks rights exactly as for a login and no data stays.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DatabaseRolesTests {

    static final String EVENT_WRITER = "rosterforge_event_writer";
    static final String VIEW_UPDATER = "rosterforge_view_updater";
    static final String REBUILDER = "rosterforge_rebuilder";
    static final String READER = "rosterforge_reader";

    static final String PERMISSION_DENIED = "42501";
    static final String APPEND_EVENTS =
            "event_store.append_events(uuid, text, bigint, text[], text[], timestamptz, text, text, text, uuid, uuid)";

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    EventStore store;

    // --- event writer ----------------------------------------------------------------------

    @Test
    void theEventWriterAppendsAndLoadsThroughTheEventStore() {
        UUID crew = UUID.randomUUID();

        int loaded = as(EVENT_WRITER, () -> {
            store.append(crew, "CrewMember", ExpectedVersion.NONE,
                    List.of(new NewEvent("DutyAssigned", "{\"n\":1}")),
                    new EventMetadata(Actor.system("roles-test"), Instant.parse("2026-12-10T05:00:00Z"),
                            UUID.randomUUID(), null));
            return store.load(crew).size();
        });

        assertThat(loaded).isEqualTo(1);
    }

    /** Without this, the event writer could skip append_events and its version check. */
    @Test
    void theEventWriterCannotWriteTheEventTableDirectly() {
        Map<String, Object> rights = jdbc.sql("""
                SELECT has_table_privilege(:role, 'event_store.events', 'SELECT') AS can_select,
                       has_table_privilege(:role, 'event_store.events', 'INSERT, UPDATE, DELETE, TRUNCATE') AS can_write
                """).param("role", EVENT_WRITER).query().singleRow();

        assertThat(rights).containsExactlyInAnyOrderEntriesOf(Map.of("can_select", true, "can_write", false));
        assertDenied(EVENT_WRITER, """
                INSERT INTO event_store.events
                    (aggregate_id, aggregate_type, version, event_type, payload, occurred_at, actor_type, actor_id)
                VALUES (gen_random_uuid(), 'CrewMember', 1, 'DutyAssigned', '{}', now(), 'SYSTEM', 'roles-test')
                """);
    }

    /** Only the owner may alter the event table, so the V3 triggers are out of the app's reach. */
    @Test
    void theEventWriterCannotDisableTheTriggersOrDropTheTable() {
        assertDenied(EVENT_WRITER, "ALTER TABLE event_store.events DISABLE TRIGGER ALL");
        assertDenied(EVENT_WRITER, "DROP TABLE event_store.events");
    }

    @Test
    void onlyTheEventWriterMayAppend() {
        Map<String, Object> canAppend = jdbc.sql("""
                SELECT has_function_privilege('rosterforge_event_writer', :fn, 'EXECUTE') AS event_writer,
                       has_function_privilege('rosterforge_view_updater', :fn, 'EXECUTE') AS view_updater,
                       has_function_privilege('rosterforge_rebuilder', :fn, 'EXECUTE') AS rebuilder,
                       has_function_privilege('rosterforge_reader', :fn, 'EXECUTE') AS reader,
                       has_function_privilege('debezium', :fn, 'EXECUTE') AS debezium
                """).param("fn", APPEND_EVENTS).query().singleRow();

        assertThat(canAppend).containsExactlyInAnyOrderEntriesOf(Map.of(
                "event_writer", true, "view_updater", false, "rebuilder", false, "reader", false, "debezium", false));
    }

    /** The function runs with the owner's rights, so its name lookup must not be steerable. */
    @Test
    void appendEventsRunsWithTheOwnersRightsAndAFixedSearchPath() {
        Map<String, Object> function = jdbc.sql("""
                SELECT prosecdef AS security_definer, array_to_string(proconfig, ',') AS config
                FROM pg_proc WHERE oid = CAST(:fn AS regprocedure)
                """).param("fn", APPEND_EVENTS).query().singleRow();

        assertThat(function).containsExactlyInAnyOrderEntriesOf(Map.of(
                "security_definer", true, "config", "search_path=pg_catalog, event_store, pg_temp"));
    }

    // --- views -----------------------------------------------------------------------------

    @Test
    void theReaderCannotReadTheEventStore() {
        assertThat(jdbc.sql("SELECT has_schema_privilege(:role, 'event_store', 'USAGE')")
                .param("role", READER).query(Boolean.class).single()).isFalse();
        assertDenied(READER, "SELECT count(*) FROM event_store.events");
    }

    @Test
    void theViewUpdaterAndRebuilderCanReadTheEventStoreButNotWriteIt() {
        for (String role : List.of(VIEW_UPDATER, REBUILDER)) {
            assertThat(jdbc.sql("""
                    SELECT has_table_privilege(:role, 'event_store.events', 'SELECT')
                       AND NOT has_table_privilege(:role, 'event_store.events', 'INSERT, UPDATE, DELETE, TRUNCATE')
                    """).param("role", role).query(Boolean.class).single()).as(role).isTrue();
        }
    }

    /** Default privileges give every table a later migration creates in read_model these rights. */
    @Test
    void aNewViewTableGetsEachRolesRights() {
        Map<String, Object> rights = rolledBack(() -> {
            jdbc.sql("CREATE TABLE read_model.rights_probe (id bigserial PRIMARY KEY, n int)").update();
            return jdbc.sql("""
                    SELECT has_table_privilege('rosterforge_view_updater', 'read_model.rights_probe', 'SELECT, INSERT, UPDATE, DELETE')
                               AND NOT has_table_privilege('rosterforge_view_updater', 'read_model.rights_probe', 'TRUNCATE') AS view_updater,
                           has_table_privilege('rosterforge_rebuilder', 'read_model.rights_probe', 'SELECT, INSERT, UPDATE, DELETE')
                               AND has_table_privilege('rosterforge_rebuilder', 'read_model.rights_probe', 'TRUNCATE') AS rebuilder,
                           has_table_privilege('rosterforge_reader', 'read_model.rights_probe', 'SELECT')
                               AND NOT has_table_privilege('rosterforge_reader', 'read_model.rights_probe', 'INSERT, UPDATE, DELETE, TRUNCATE') AS reader,
                           NOT has_table_privilege('rosterforge_event_writer', 'read_model.rights_probe', 'SELECT') AS event_writer_kept_out,
                           has_sequence_privilege('rosterforge_view_updater', 'read_model.rights_probe_id_seq', 'USAGE') AS view_updater_sequence
                    """).query().singleRow();
        });

        assertThat(rights).allSatisfy((check, passed) -> assertThat(passed).as(check).isEqualTo(true));
    }

    // --- all app roles ---------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {EVENT_WRITER, VIEW_UPDATER, REBUILDER, READER})
    void noAppRoleCanCreateObjects(String role) {
        Map<String, Object> canCreate = jdbc.sql("""
                SELECT has_schema_privilege(:role, 'event_store', 'CREATE') AS event_store,
                       has_schema_privilege(:role, 'read_model', 'CREATE') AS read_model,
                       has_schema_privilege(:role, 'public', 'CREATE') AS public
                """).param("role", role).query().singleRow();

        assertThat(canCreate).containsExactlyInAnyOrderEntriesOf(Map.of(
                "event_store", false, "read_model", false, "public", false));
    }

    // --- helpers ---------------------------------------------------------------------------

    /** Runs {@code work} as {@code role}, in a transaction that is rolled back. */
    private <T> T as(String role, Supplier<T> work) {
        return rolledBack(() -> {
            jdbc.sql("SET LOCAL ROLE " + role).update();
            return work.get();
        });
    }

    private <T> T rolledBack(Supplier<T> work) {
        return tx.execute(status -> {
            status.setRollbackOnly();
            return work.get();
        });
    }

    private void assertDenied(String role, String sql) {
        assertThatThrownBy(() -> as(role, () -> jdbc.sql(sql).update()))
                .satisfies(e -> assertThat(sqlState(e)).as(sql).isEqualTo(PERMISSION_DENIED));
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
