package com.aleksandarsabev.rosterforge.eventstore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;
import com.aleksandarsabev.rosterforge.eventstore.exception.ConcurrencyConflictException;

/**
 * Appends against a real Postgres. Not @Transactional on purpose: append must commit or roll
 * back on its own, and a test transaction around it would hide exactly that. Stored events can
 * never be deleted (V3), so every test uses a fresh aggregate id and looks only at its own rows.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EventStoreTests {

    static final String CREW_MEMBER = "CrewMember";
    static final Instant OCCURRED_AT = Instant.parse("2026-12-10T05:00:00Z");
    static final UUID PLANNER = UUID.fromString("3f2c9a1e-0000-4000-8000-000000000001");

    @Autowired
    EventStore store;

    @Autowired
    JdbcClient jdbc;

    // --- appending -------------------------------------------------------------------------

    @Test
    void aNewHistoryStartsAtVersionOne() {
        UUID crew = UUID.randomUUID();

        long version = store.append(crew, CREW_MEMBER, ExpectedVersion.NONE,
                List.of(event("DutyAssigned", 1), event("DutyAssigned", 2)), metadata());

        assertThat(version).isEqualTo(2);
        assertThat(rows(crew)).extracting(row -> row.get("version"), row -> row.get("event_type"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1L, "DutyAssigned"),
                        org.assertj.core.groups.Tuple.tuple(2L, "DutyAssigned"));
    }

    @Test
    void appendsContinueFromTheExpectedVersion() {
        UUID crew = UUID.randomUUID();
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 1)), metadata());

        long version = store.append(crew, CREW_MEMBER, 1,
                List.of(event("DutyAssigned", 2), event("DutyUnassigned", 1)), metadata());

        assertThat(version).isEqualTo(3);
        assertThat(rows(crew)).extracting(row -> row.get("version")).containsExactly(1L, 2L, 3L);
    }

    @Test
    void storesThePayloadAndTheWholeEnvelope() {
        UUID crew = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        UUID causation = UUID.randomUUID();
        EventMetadata metadata = new EventMetadata(
                Actor.user(PLANNER.toString(), "CREW_PLANNER"), OCCURRED_AT, correlation, causation);

        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 7)), metadata);

        Map<String, Object> row = rows(crew).getFirst();
        assertThat(row.get("aggregate_type")).isEqualTo(CREW_MEMBER);
        assertThat(row.get("payload_n")).isEqualTo(7);
        assertThat(((Timestamp) row.get("occurred_at")).toInstant()).isEqualTo(OCCURRED_AT);
        assertThat(row.get("actor_type")).isEqualTo("USER");
        assertThat(row.get("actor_id")).isEqualTo(PLANNER.toString());
        assertThat(row.get("actor_role")).isEqualTo("CREW_PLANNER");
        assertThat(row.get("correlation_id")).isEqualTo(correlation);
        assertThat(row.get("causation_id")).isEqualTo(causation);
    }

    @Test
    void storesASystemActorWithoutARoleAndADirectActionWithoutACause() {
        UUID crew = UUID.randomUUID();
        EventMetadata metadata = new EventMetadata(
                Actor.system("roster-generator"), OCCURRED_AT, UUID.randomUUID(), null);

        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 1)), metadata);

        Map<String, Object> row = rows(crew).getFirst();
        assertThat(row.get("actor_type")).isEqualTo("SYSTEM");
        assertThat(row.get("actor_role")).isNull();
        assertThat(row.get("causation_id")).isNull();
    }

    // --- optimistic concurrency ------------------------------------------------------------

    @Test
    void aStaleExpectedVersionIsAConflictAndStoresNothing() {
        UUID crew = historyAtVersion(2);

        assertThatThrownBy(() -> store.append(crew, CREW_MEMBER, 1, List.of(event("DutyAssigned", 9)), metadata()))
                .isInstanceOf(ConcurrencyConflictException.class)
                .satisfies(e -> {
                    ConcurrencyConflictException conflict = (ConcurrencyConflictException) e;
                    assertThat(conflict.aggregateId()).isEqualTo(crew);
                    assertThat(conflict.expectedVersion()).isEqualTo(1);
                });
        assertThat(rows(crew)).hasSize(2);
    }

    @Test
    void anExpectedVersionAheadOfTheHistoryIsAConflictAndLeavesNoGap() {
        UUID crew = historyAtVersion(2);

        assertThatThrownBy(() -> store.append(crew, CREW_MEMBER, 5, List.of(event("DutyAssigned", 9)), metadata()))
                .isInstanceOf(ConcurrencyConflictException.class);
        assertThat(rows(crew)).extracting(row -> row.get("version")).containsExactly(1L, 2L);
    }

    @Test
    void anExistingHistoryCannotBeStartedAgain() {
        UUID crew = historyAtVersion(1);

        assertThatThrownBy(() -> store.append(
                crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 9)), metadata()))
                .isInstanceOf(ConcurrencyConflictException.class);
        assertThat(rows(crew)).hasSize(1);
    }

    @Test
    void anExpectedVersionOnAHistoryThatDoesNotExistIsAConflict() {
        UUID crew = UUID.randomUUID();

        assertThatThrownBy(() -> store.append(crew, CREW_MEMBER, 3, List.of(event("DutyAssigned", 1)), metadata()))
                .isInstanceOf(ConcurrencyConflictException.class);
        assertThat(rows(crew)).isEmpty();
    }

    // --- all or nothing ---------------------------------------------------------------------

    @Test
    void whenOneEventFailsNoneOfTheCallIsStored() {
        UUID crew = UUID.randomUUID();
        NewEvent broken = new NewEvent("DutyAssigned", "{not json");

        assertThatThrownBy(() -> store.append(crew, CREW_MEMBER, ExpectedVersion.NONE,
                List.of(event("DutyAssigned", 1), broken), metadata()))
                .isNotInstanceOf(ConcurrencyConflictException.class);
        assertThat(rows(crew)).isEmpty();
    }

    // --- invalid calls ----------------------------------------------------------------------

    @Test
    void appendingNothingIsRejected() {
        UUID crew = UUID.randomUUID();

        assertThatThrownBy(() -> store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(), metadata()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rows(crew)).isEmpty();
    }

    @Test
    void aNegativeExpectedVersionIsRejected() {
        assertThatThrownBy(() -> store.append(
                UUID.randomUUID(), CREW_MEMBER, -1, List.of(event("DutyAssigned", 1)), metadata()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aUserActorNeedsARole() {
        assertThatThrownBy(() -> Actor.user(PLANNER.toString(), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- helpers ----------------------------------------------------------------------------

    static NewEvent event(String type, int n) {
        return new NewEvent(type, "{\"n\":" + n + "}");
    }

    static EventMetadata metadata() {
        return new EventMetadata(Actor.user(PLANNER.toString(), "CREW_PLANNER"), OCCURRED_AT, UUID.randomUUID(), null);
    }

    private UUID historyAtVersion(int version) {
        UUID crew = UUID.randomUUID();
        for (int v = 1; v <= version; v++) {
            store.append(crew, CREW_MEMBER, v - 1, List.of(event("DutyAssigned", v)), metadata());
        }
        return crew;
    }

    private List<Map<String, Object>> rows(UUID aggregateId) {
        return jdbc.sql("""
                        SELECT version, aggregate_type, event_type, (payload->>'n')::int AS payload_n,
                               occurred_at, actor_type, actor_id, actor_role, correlation_id, causation_id
                        FROM event_store.events WHERE aggregate_id = ? ORDER BY version
                        """)
                .param(aggregateId)
                .query()
                .listOfRows();
    }
}
