package com.aleksandarsabev.rosterforge.crew.view;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberEventSerializer;

/** TICKET-022: the crew roster listener stopping and starting again, against real Kafka and Postgres. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CrewRosterListenerTests {

    static final String TOPIC = "rosterforge.CrewMember.events";
    static final String GROUP = "rosterforge.view.crew-roster";
    static final Instant START = Instant.parse("2026-12-10T06:00:00Z");
    static final Instant END = Instant.parse("2026-12-10T09:30:00Z");
    static final Instant OCCURRED_AT = Instant.parse("2026-12-01T05:00:00Z");
    static final Instant CREATED_AT = Instant.parse("2026-12-01T07:30:00Z");

    final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    KafkaTemplate<String, String> kafka;

    /** The main pool, for inspecting the view. */
    @Autowired
    JdbcClient jdbc;

    final UUID crew = UUID.randomUUID();

    /**
     * Events sent while the listener is down are applied once it is back, from where it left
     * off. v1 is sent again while it is down, as a redelivery would bring it: it changes nothing.
     */
    @Test
    void afterARestartProcessingResumesWithNoLostAndNoDuplicatedEffects() {
        DutyAssigned first = assigned();
        send(1, first);
        awaitUntil(() -> lastApplied() == 1);

        MessageListenerContainer container = crewRosterContainer();
        container.stop();
        try {
            assertThat(container.isRunning()).isFalse();
            send(1, first);
            send(2, assigned());
            send(3, assigned());
            assertThat(lastApplied()).as("nothing applied while stopped").isEqualTo(1);
        } finally {
            container.start();
        }

        awaitUntil(() -> lastApplied() == 3);
        assertThat(roster()).hasSize(3);
    }

    private MessageListenerContainer crewRosterContainer() {
        return listeners.getAllListenerContainers().stream()
                .filter(container -> GROUP.equals(container.getGroupId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no listener container for " + GROUP));
    }

    // --- helpers -----------------------------------------------------------------------------

    /** A record as the relay publishes it (ADR-0003): key = crew member, envelope in headers. */
    private void send(long version, CrewMemberEvent event) {
        ProducerRecord<String, String> record =
                new ProducerRecord<>(TOPIC, crew.toString(), serializer.toPayload(event));
        header(record, "id", String.valueOf(version));
        header(record, "eventType", serializer.typeName(event));
        header(record, "version", String.valueOf(version));
        header(record, "occurredAt", OCCURRED_AT.toString());
        header(record, "createdAt", CREATED_AT.toString());
        kafka.send(record).join();
    }

    private static void header(ProducerRecord<String, String> record, String name, String value) {
        record.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }

    private static DutyAssigned assigned() {
        return new DutyAssigned(UUID.randomUUID(), DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);
    }

    private long lastApplied() {
        return jdbc.sql("SELECT last_applied_version FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crew).query(Long.class).optional().orElse(0L);
    }

    private List<Map<String, Object>> roster() {
        return jdbc.sql("SELECT * FROM read_model.crew_roster WHERE crew_member_id = :crew")
                .param("crew", crew).query().listOfRows();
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
