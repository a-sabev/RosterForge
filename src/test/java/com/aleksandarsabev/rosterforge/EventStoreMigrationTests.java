package com.aleksandarsabev.rosterforge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asserts the outcome of the migrations (the schema exists as ADR-0001 and ADR-0002 define
 * it), not merely that Flyway ran: contextLoads passes even when no migration is applied.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EventStoreMigrationTests {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void everyMigrationIsRecordedAsSuccessfullyApplied() {
        List<Map<String, Object>> history = jdbc.queryForList(
                "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank");

        assertThat(history).extracting(row -> row.get("version")).containsExactly("1", "2", "3", "4", "5", "6", "7", "8");
        assertThat(history).allSatisfy(row -> assertThat(row.get("success")).isEqualTo(true));
    }

    /** ADR-0003: the relay streams inserts into the event table, plus its own heartbeat (V6). */
    @Test
    void theEventTableIsPublishedForChangeDataCapture() {
        List<String> tables = jdbc.queryForList(
                "SELECT schemaname || '.' || tablename FROM pg_publication_tables WHERE pubname = 'rosterforge_events'",
                String.class);
        Map<String, Object> publishes = jdbc.queryForMap(
                "SELECT pubinsert, pubupdate, pubdelete, pubtruncate FROM pg_publication WHERE pubname = 'rosterforge_events'");

        assertThat(tables).containsExactlyInAnyOrder("event_store.events", "event_store.relay_heartbeat");
        assertThat(publishes).containsExactlyInAnyOrderEntriesOf(Map.of(
                "pubinsert", true, "pubupdate", false, "pubdelete", false, "pubtruncate", false));
    }

    /** INF-3: the relay's role can read the event table, and can't change it. */
    @Test
    void theRelayRoleCanOnlyReadTheEventTable() {
        Map<String, Object> rights = jdbc.queryForMap("""
                SELECT has_table_privilege('debezium', 'event_store.events', 'SELECT') AS can_select,
                       has_table_privilege('debezium', 'event_store.events', 'INSERT, UPDATE, DELETE, TRUNCATE') AS can_write
                """);

        assertThat(rights).containsExactlyInAnyOrderEntriesOf(Map.of("can_select", true, "can_write", false));
    }

    /** The only table the relay writes is its heartbeat, and only by replacing the row. */
    @Test
    void theRelayRoleWritesOnlyItsHeartbeat() {
        Map<String, Object> rights = jdbc.queryForMap("""
                SELECT has_table_privilege('debezium', 'event_store.relay_heartbeat', 'INSERT') AS can_insert,
                       has_table_privilege('debezium', 'event_store.relay_heartbeat', 'DELETE') AS can_delete,
                       has_table_privilege('debezium', 'event_store.relay_heartbeat', 'UPDATE, TRUNCATE') AS can_change
                """);

        assertThat(rights).containsExactlyInAnyOrderEntriesOf(Map.of("can_insert", true, "can_delete", true, "can_change", false));
    }

    @Test
    void eventsTableHasTheEnvelopeAdr0002Defines() {
        Map<String, String> columns = jdbc.queryForList("""
                        SELECT column_name, data_type, is_nullable
                        FROM information_schema.columns
                        WHERE table_schema = 'event_store' AND table_name = 'events'
                        """)
                .stream()
                .collect(Collectors.toMap(
                        row -> (String) row.get("column_name"),
                        row -> row.get("data_type") + ("YES".equals(row.get("is_nullable")) ? " null" : " not null")));

        assertThat(columns).containsOnly(
                Map.entry("id", "bigint not null"),
                Map.entry("aggregate_id", "uuid not null"),
                Map.entry("aggregate_type", "text not null"),
                Map.entry("version", "bigint not null"),
                Map.entry("event_type", "text not null"),
                Map.entry("payload", "jsonb not null"),
                Map.entry("occurred_at", "timestamp with time zone not null"),
                Map.entry("created_at", "timestamp with time zone not null"),
                Map.entry("actor_type", "text not null"),
                Map.entry("actor_id", "text not null"),
                Map.entry("actor_role", "text null"),
                Map.entry("correlation_id", "uuid not null"),
                Map.entry("causation_id", "uuid null"));
    }

    @Test
    void aggregateVersionIsUnique() {
        Integer constraints = jdbc.queryForObject("""
                        SELECT count(*)
                        FROM information_schema.table_constraints
                        WHERE table_schema = 'event_store' AND table_name = 'events'
                          AND constraint_name = 'uq_aggregate_version' AND constraint_type = 'UNIQUE'
                        """, Integer.class);

        assertThat(constraints).isEqualTo(1);
    }

    // The insert tests below are @Transactional and roll back. Other test classes commit rows
    // into the same database, and stored events can never be deleted (V3), so every test uses
    // its own aggregate id and counts only its own rows.

    @Test
    @Transactional
    void acceptsAUserAndASystemActor() {
        UUID aggregate = UUID.randomUUID();
        insert(aggregate, 1, "USER", "3f2c9a1e-0000-4000-8000-000000000001", "CREW_CONTROLLER");
        insert(aggregate, 2, "SYSTEM", "roster-generator", null);

        assertThat(countFor(aggregate)).isEqualTo(2);
    }

    @Test
    @Transactional
    void rejectsAUserActorWithoutARole() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), 1, "USER", "3f2c9a1e-0000-4000-8000-000000000001", null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_events_user_has_role");
    }

    @Test
    @Transactional
    void rejectsAnUnknownActorType() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), 1, "DEPARTMENT", "crew-operations", "CREW_PLANNER"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_events_actor_type");
    }

    @Test
    @Transactional
    void storedEventsCannotBeUpdated() {
        UUID aggregate = UUID.randomUUID();
        insert(aggregate, 1, "SYSTEM", "roster-generator", null);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE event_store.events SET event_type = 'Changed' WHERE aggregate_id = ?", aggregate))
                .hasMessageContaining("event_store.events is append-only: UPDATE is not allowed");
    }

    @Test
    @Transactional
    void storedEventsCannotBeDeleted() {
        UUID aggregate = UUID.randomUUID();
        insert(aggregate, 1, "SYSTEM", "roster-generator", null);

        assertThatThrownBy(() -> jdbc.update("DELETE FROM event_store.events WHERE aggregate_id = ?", aggregate))
                .hasMessageContaining("event_store.events is append-only: DELETE is not allowed");
    }

    @Test
    @Transactional
    void theEventTableCannotBeTruncated() {
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE event_store.events"))
                .hasMessageContaining("event_store.events is append-only: TRUNCATE is not allowed");
    }

    private void insert(UUID aggregateId, long version, String actorType, String actorId, String actorRole) {
        jdbc.update("""
                        INSERT INTO event_store.events
                            (aggregate_id, aggregate_type, version, event_type, payload, occurred_at,
                             actor_type, actor_id, actor_role, correlation_id)
                        VALUES (?, 'CrewMember', ?, 'DutyAssigned', '{}'::jsonb, now(),
                                ?, ?, ?, gen_random_uuid())
                        """, aggregateId, version, actorType, actorId, actorRole);
    }

    private int countFor(UUID aggregateId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM event_store.events WHERE aggregate_id = ?", Integer.class, aggregateId);
    }
}
