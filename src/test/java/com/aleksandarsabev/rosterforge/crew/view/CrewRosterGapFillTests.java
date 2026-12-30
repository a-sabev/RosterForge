package com.aleksandarsabev.rosterforge.crew.view;

import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.FILL_GAP;
import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.SKIP_DUPLICATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberEventSerializer;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberHistory;
import com.aleksandarsabev.rosterforge.crew.view.exception.GapNotFillableException;
import com.aleksandarsabev.rosterforge.eventstore.EventStore;
import com.aleksandarsabev.rosterforge.eventstore.NewEvent;
import com.aleksandarsabev.rosterforge.eventstore.RecordedEvent;
import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;
import com.aleksandarsabev.rosterforge.eventstore.exception.CorruptedHistoryException;

/**
 * TICKET-023: a version gap is filled from the event store, against real Postgres and Kafka.
 *
 * <p>How the tests make a real gap without changing production code: this test context has no
 * Debezium relay, so events stored here reach Kafka only when a test sends them. A test stores
 * every version in the event store but sends only some of them to the topic.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CrewRosterGapFillTests {

    static final String TOPIC = "rosterforge.CrewMember.events";
    static final Instant START = Instant.parse("2026-12-10T06:00:00Z");
    static final Instant END = Instant.parse("2026-12-10T09:30:00Z");
    static final Instant OCCURRED_AT = Instant.parse("2026-12-01T05:00:00Z");
    static final Instant CREATED_AT = Instant.parse("2026-12-01T07:30:00Z");

    final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();

    @Autowired
    CrewRosterUpdater updater;

    @Autowired
    EventStore store;

    /** The main pool: the container's superuser, for setting up and inspecting data. */
    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transactions;

    final UUID crew = UUID.randomUUID();
    final UUID first = UUID.randomUUID();
    final UUID second = UUID.randomUUID();
    final UUID third = UUID.randomUUID();

    /** v1 assigns first, v2 assigns second, v3 unassigns first, v4 assigns third. */
    final List<CrewMemberEvent> history = List.of(
            assigned(first), assigned(second), unassigned(first), assigned(third));

    /** The updater on its own, handed the arriving event as the listener would. */
    @Nested
    class Filling {

        @Test
        void aFilledGapLeavesTheViewAsIfEveryVersionHadArrivedInOrder() {
            UUID inOrder = UUID.randomUUID();
            for (int v = 1; v <= 4; v++) {
                updater.handle(inOrder, v, OCCURRED_AT, CREATED_AT, history.get(v - 1));
            }
            storeHistory(crew, history);
            handle(1);

            assertThat(handle(4)).isEqualTo(FILL_GAP);

            assertThat(rosterWithoutCrewMember(crew)).isEqualTo(rosterWithoutCrewMember(inOrder));
            assertThat(duties(crew)).containsExactlyInAnyOrder(second, third);
            assertThat(lastApplied(crew)).isEqualTo(4);
        }

        @Test
        void aGapBeforeTheFirstEventSeenIsFilled() {
            storeHistory(crew, history.subList(0, 3));

            assertThat(handle(3)).isEqualTo(FILL_GAP);

            assertThat(duties(crew)).containsExactly(second);
            assertThat(lastApplied(crew)).isEqualTo(3);
        }

        @Test
        void filledVersionsDeliveredAgainChangeNothing() {
            storeHistory(crew, history);
            handle(1);
            handle(4);

            assertThat(handle(2)).isEqualTo(SKIP_DUPLICATE);
            assertThat(handle(3)).isEqualTo(SKIP_DUPLICATE);

            assertThat(duties(crew)).containsExactlyInAnyOrder(second, third);
            assertThat(lastApplied(crew)).isEqualTo(4);
        }

        @Test
        void aHistoryThatStopsShortOfTheGapAppliesNothing() {
            storeHistory(crew, history.subList(0, 2));
            handle(1);

            assertThatThrownBy(() -> handle(4))
                    .isInstanceOf(GapNotFillableException.class)
                    .hasMessageContaining("2 missing versions were expected")
                    .hasMessageContaining("1 were found");

            assertThat(duties(crew)).containsExactly(first);
            assertThat(lastApplied(crew)).isEqualTo(1);
        }

        @Test
        void aHistoryWithAHoleAppliesNothing() {
            storeHistory(crew, history);
            handle(1);
            deleteFromTheEventStore(crew, 2);

            assertThatThrownBy(() -> handle(4))
                    .isInstanceOf(GapNotFillableException.class)
                    .hasCauseInstanceOf(CorruptedHistoryException.class);

            assertThat(duties(crew)).containsExactly(first);
            assertThat(lastApplied(crew)).isEqualTo(1);
        }

        private CrewRosterDecider.Decision handle(long version) {
            return updater.handle(crew, version, OCCURRED_AT, CREATED_AT, history.get((int) version - 1));
        }
    }

    /** The whole path: records on the topic, the listener, the updater, the error handler. */
    @Nested
    class ThroughKafka {

        @Autowired
        KafkaTemplate<String, String> kafka;

        @Test
        void aVersionThatNeverReachesTheTopicIsFilledFromTheEventStore() {
            storeHistory(crew, history.subList(0, 3));
            List<RecordedEvent<String>> stored = store.load(crew);

            send(stored.get(0));
            send(stored.get(2)); // v2 never reaches the topic: a real gap

            awaitUntil(() -> lastApplied(crew) == 3);
            assertThat(duties(crew)).containsExactly(second);
        }

        @Test
        void aGapTheEventStoreCannotFillBlocksTheCrewMember() {
            storeHistory(crew, history.subList(0, 1));
            send(store.load(crew).getFirst());
            awaitUntil(() -> lastApplied(crew) == 1);

            // v3 as the relay would publish it, though the store stops at v1.
            send(3, history.get(2), OCCURRED_AT, CREATED_AT, 999_999L);

            awaitUntil(() -> blockedVersion(crew) != null);
            assertThat(blockedVersion(crew)).isEqualTo(3L);
            assertThat(blockedReason(crew)).startsWith(GapNotFillableException.class.getName());
            assertThat(duties(crew)).containsExactly(first);
            assertThat(lastApplied(crew)).isEqualTo(1);
        }

        /** A stored event, sent exactly as the relay publishes it (ADR-0003). */
        private void send(RecordedEvent<String> stored) {
            ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, crew.toString(), stored.event());
            headers(record, stored.version(), stored.eventType(), stored.metadata().occurredAt(),
                    stored.recordedAt(), stored.id());
            kafka.send(record).join();
        }

        private void send(long version, CrewMemberEvent event, Instant occurredAt, Instant createdAt, long id) {
            ProducerRecord<String, String> record =
                    new ProducerRecord<>(TOPIC, crew.toString(), serializer.toPayload(event));
            headers(record, version, serializer.typeName(event), occurredAt, createdAt, id);
            kafka.send(record).join();
        }

        private static void headers(ProducerRecord<String, String> record, long version, String eventType,
                Instant occurredAt, Instant createdAt, long id) {
            header(record, "id", String.valueOf(id));
            header(record, "eventType", eventType);
            header(record, "version", String.valueOf(version));
            header(record, "occurredAt", occurredAt.toString());
            header(record, "createdAt", createdAt.toString());
        }

        private static void header(ProducerRecord<String, String> record, String name, String value) {
            record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    // --- helpers -----------------------------------------------------------------------------

    private void storeHistory(UUID crewMemberId, List<CrewMemberEvent> events) {
        List<NewEvent> newEvents = events.stream()
                .map(event -> new NewEvent(serializer.typeName(event), serializer.toPayload(event)))
                .toList();
        store.append(crewMemberId, CrewMemberHistory.AGGREGATE_TYPE, 0, newEvents,
                new EventMetadata(Actor.system("test"), OCCURRED_AT, UUID.randomUUID(), null));
    }

    /**
     * Makes a hole in a stored history, as a damaged database might have. Events are append-only
     * (V3's trigger); the superuser switches triggers off for this one transaction only.
     */
    private void deleteFromTheEventStore(UUID crewMemberId, long version) {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("SET LOCAL session_replication_role = replica").update();
            jdbc.sql("DELETE FROM event_store.events WHERE aggregate_id = :crew AND version = :version")
                    .param("crew", crewMemberId).param("version", version).update();
        });
    }

    private static DutyAssigned assigned(UUID dutyId) {
        return new DutyAssigned(dutyId, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);
    }

    private static DutyUnassigned unassigned(UUID dutyId) {
        return new DutyUnassigned(dutyId, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);
    }

    private List<UUID> duties(UUID crewMemberId) {
        return jdbc.sql("SELECT duty_id FROM read_model.crew_roster WHERE crew_member_id = :crew")
                .param("crew", crewMemberId).query(UUID.class).list();
    }

    /** Every column but crew_member_id, so two crew members' rosters can be compared. */
    private List<Map<String, Object>> rosterWithoutCrewMember(UUID crewMemberId) {
        return jdbc.sql("""
                        SELECT duty_id, kind, role, starts_at, ends_at, assigned_at
                        FROM read_model.crew_roster WHERE crew_member_id = :crew ORDER BY duty_id
                        """)
                .param("crew", crewMemberId).query().listOfRows();
    }

    private long lastApplied(UUID crewMemberId) {
        return jdbc.sql("SELECT last_applied_version FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crewMemberId).query(Long.class).optional().orElse(0L);
    }

    private Long blockedVersion(UUID crewMemberId) {
        return jdbc.sql("SELECT blocked_version FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crewMemberId).query((rs, rowNum) -> rs.getObject(1, Long.class))
                .optional().orElse(null);
    }

    private String blockedReason(UUID crewMemberId) {
        return jdbc.sql("SELECT blocked_reason FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crewMemberId).query(String.class).single();
    }

    private static void awaitUntil(BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("condition not met within 60 seconds");
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
