package com.aleksandarsabev.rosterforge.crew.view;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberEventSerializer;
import com.aleksandarsabev.rosterforge.crew.view.exception.MalformedRecordException;

/**
 * TICKET-022: a crew member whose event can't be applied is blocked, never skipped silently,
 * and other crew members carry on. Against real Postgres and Kafka.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CrewRosterBlockerTests {

    static final String TOPIC = "rosterforge.CrewMember.events";
    static final Instant START = Instant.parse("2026-12-10T06:00:00Z");
    static final Instant END = Instant.parse("2026-12-10T09:30:00Z");
    static final Instant OCCURRED_AT = Instant.parse("2026-12-01T05:00:00Z");
    static final Instant CREATED_AT = Instant.parse("2026-12-01T07:30:00Z");

    final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();

    @Autowired
    CrewRosterBlocker blocker;

    @Autowired
    CrewRosterUpdater updater;

    /** The main pool, for inspecting the view. */
    @Autowired
    JdbcClient jdbc;

    final UUID crew = UUID.randomUUID();

    /** The blocker on its own, called as the error handler calls it. */
    @Nested
    class Blocking {

        @Test
        void aCrewMemberWhoseFirstEventFailsGetsABlockedProgressRow() {
            blocker.accept(record(crew, 1, assigned()), new IllegalStateException("boom"));

            assertThat(progress(crew))
                    .containsEntry("last_applied_version", 0L)
                    .containsEntry("blocked_version", 1L);
            assertThat(progress(crew).get("blocked_at")).isNotNull();
            assertThat((String) progress(crew).get("blocked_reason"))
                    .isEqualTo("java.lang.IllegalStateException: boom");
        }

        @Test
        void aCrewMemberIsBlockedAtTheFailedVersionAndKeepsWhatWasApplied() {
            apply(crew, 1);
            apply(crew, 2);

            blocker.accept(record(crew, 3, assigned()), new IllegalStateException("boom"));

            assertThat(progress(crew))
                    .containsEntry("last_applied_version", 2L)
                    .containsEntry("blocked_version", 3L);
            assertThat(roster(crew)).hasSize(2);
        }

        @Test
        void theReasonIsTheInnermostCause() {
            Exception wrapped = new RuntimeException("listener failed",
                    new IllegalArgumentException("the real cause"));

            blocker.accept(record(crew, 1, assigned()), wrapped);

            assertThat((String) progress(crew).get("blocked_reason"))
                    .isEqualTo("java.lang.IllegalArgumentException: the real cause");
        }

        @Test
        void aSecondFailureKeepsTheFirstBlock() {
            blocker.accept(record(crew, 1, assigned()), new IllegalStateException("first"));

            blocker.accept(record(crew, 2, assigned()), new IllegalStateException("second"));

            assertThat(progress(crew)).containsEntry("blocked_version", 1L);
            assertThat((String) progress(crew).get("blocked_reason")).endsWith("first");
        }

        @Test
        void anAlreadyAppliedEventDoesNotBlock() {
            apply(crew, 1);
            apply(crew, 2);

            blocker.accept(record(crew, 2, assigned()), new IllegalStateException("boom"));

            assertThat(progress(crew))
                    .containsEntry("last_applied_version", 2L)
                    .containsEntry("blocked_version", null);
        }

        @Test
        void aRecordThatDoesNotNameItsCrewMemberIsRethrownAndNothingIsSaved() {
            ConsumerRecord<String, String> noKey = new ConsumerRecord<>(TOPIC, 0, 7L, null, "{}");
            headers(noKey.headers(), 1, assigned());

            assertThatThrownBy(() -> blocker.accept(noKey, new IllegalStateException("boom")))
                    .isInstanceOf(MalformedRecordException.class);
        }
    }

    /** The whole path: a record on the topic, the listener, the error handler, the blocker. */
    @Nested
    class ThroughKafka {

        @Autowired
        KafkaTemplate<String, String> kafka;

        @Test
        void aPublishedEventAppearsInTheView() {
            send(crew, 1, assigned(), serializer.toPayload(assigned()));

            awaitUntil(() -> roster(crew).size() == 1);
            assertThat(progress(crew)).containsEntry("last_applied_version", 1L);
        }

        @Test
        void anUnreadablePayloadBlocksOnlyItsCrewMember() {
            UUID other = UUID.randomUUID();

            send(crew, 1, assigned(), "{ not json");
            send(crew, 2, assigned(), serializer.toPayload(assigned()));
            send(other, 1, assigned(), serializer.toPayload(assigned()));

            awaitUntil(() -> roster(other).size() == 1);
            awaitUntil(() -> progressRows(crew).size() == 1);
            assertThat(progress(crew))
                    .containsEntry("last_applied_version", 0L)
                    .containsEntry("blocked_version", 1L);
            assertThat(roster(crew)).isEmpty();
        }

        private void send(UUID crewMemberId, long version, CrewMemberEvent event, String payload) {
            ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, crewMemberId.toString(), payload);
            headers(record.headers(), version, event);
            kafka.send(record).join();
        }
    }

    // --- helpers -----------------------------------------------------------------------------

    private ConsumerRecord<String, String> record(UUID crewMemberId, long version, CrewMemberEvent event) {
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>(TOPIC, 0, 42L, crewMemberId.toString(), serializer.toPayload(event));
        headers(record.headers(), version, event);
        return record;
    }

    /** The headers the relay sets (ADR-0003). */
    private void headers(Headers headers, long version, CrewMemberEvent event) {
        header(headers, "id", String.valueOf(version));
        header(headers, "eventType", serializer.typeName(event));
        header(headers, "version", String.valueOf(version));
        header(headers, "occurredAt", OCCURRED_AT.toString());
        header(headers, "createdAt", CREATED_AT.toString());
    }

    private static void header(Headers headers, String name, String value) {
        headers.add(name, value.getBytes(StandardCharsets.UTF_8));
    }

    private void apply(UUID crewMemberId, long version) {
        updater.handle(crewMemberId, version, OCCURRED_AT, CREATED_AT,
                new DutyAssigned(UUID.randomUUID(), DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN));
    }

    private static DutyAssigned assigned() {
        return new DutyAssigned(UUID.randomUUID(), DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);
    }

    private List<Map<String, Object>> roster(UUID crewMemberId) {
        return jdbc.sql("SELECT * FROM read_model.crew_roster WHERE crew_member_id = :crew")
                .param("crew", crewMemberId).query().listOfRows();
    }

    private List<Map<String, Object>> progressRows(UUID crewMemberId) {
        return jdbc.sql("SELECT * FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crewMemberId).query().listOfRows();
    }

    private Map<String, Object> progress(UUID crewMemberId) {
        return progressRows(crewMemberId).getFirst();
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
