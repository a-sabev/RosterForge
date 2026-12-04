package com.aleksandarsabev.rosterforge.eventstore;

import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.CREW_MEMBER;
import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.OCCURRED_AT;
import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.event;
import static com.aleksandarsabev.rosterforge.eventstore.EventStoreTests.metadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;
import com.aleksandarsabev.rosterforge.eventstore.exception.CorruptedHistoryException;

/**
 * Loading one history back (TICKET-010), against a real Postgres. Every test uses a fresh
 * aggregate id, because stored events can never be deleted.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EventStoreLoadTests {

    @Autowired
    EventStore store;

    @Autowired
    JdbcClient jdbc;

    @Test
    void loadsEveryEventInVersionOrder() {
        UUID crew = UUID.randomUUID();
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE,
                List.of(event("DutyAssigned", 1), event("DutyAssigned", 2)), metadata());
        store.append(crew, CREW_MEMBER, 2, List.of(event("DutyUnassigned", 3)), metadata());

        List<RecordedEvent<String>> history = store.load(crew);

        assertThat(history).extracting(RecordedEvent::version).containsExactly(1L, 2L, 3L);
        assertThat(history).extracting(RecordedEvent::eventType)
                .containsExactly("DutyAssigned", "DutyAssigned", "DutyUnassigned");
        // Postgres normalises jsonb spacing ({"n":1} comes back as {"n": 1}); the content is what counts.
        assertThat(history).extracting(e -> e.event().replace(" ", ""))
                .containsExactly("{\"n\":1}", "{\"n\":2}", "{\"n\":3}");
        assertThat(history).allSatisfy(e -> {
            assertThat(e.aggregateId()).isEqualTo(crew);
            assertThat(e.aggregateType()).isEqualTo(CREW_MEMBER);
        });
    }

    @Test
    void readsBackTheWholeEnvelope() {
        UUID crew = UUID.randomUUID();
        EventMetadata metadata = new EventMetadata(
                Actor.user(UUID.randomUUID().toString(), "CREW_CONTROLLER"), OCCURRED_AT,
                UUID.randomUUID(), UUID.randomUUID());
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 1)), metadata);

        RecordedEvent<String> loaded = store.load(crew).getFirst();

        assertThat(loaded.metadata()).isEqualTo(metadata);
        assertThat(loaded.id()).isPositive();
        assertThat(loaded.recordedAt()).isNotNull();
    }

    @Test
    void readsBackASystemActorAndAMissingCause() {
        UUID crew = UUID.randomUUID();
        EventMetadata metadata = new EventMetadata(
                Actor.system("roster-generator"), OCCURRED_AT, UUID.randomUUID(), null);
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 1)), metadata);

        assertThat(store.load(crew).getFirst().metadata()).isEqualTo(metadata);
    }

    @Test
    void aHistoryWithNoEventsLoadsAsEmpty() {
        assertThat(store.load(UUID.randomUUID())).isEmpty();
    }

    @Test
    void neverReturnsAnotherHistorysEvents() {
        UUID ana = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        store.append(ana, CREW_MEMBER, ExpectedVersion.NONE, List.of(event("DutyAssigned", 1)), metadata());
        store.append(bob, CREW_MEMBER, ExpectedVersion.NONE,
                List.of(event("DutyAssigned", 2), event("DutyAssigned", 3)), metadata());

        assertThat(store.load(ana)).extracting(RecordedEvent::aggregateId).containsExactly(ana);
        assertThat(store.load(bob)).extracting(RecordedEvent::aggregateId).containsOnly(bob).hasSize(2);
    }

    @Test
    void loadingTwiceGivesIdenticalResults() {
        UUID crew = UUID.randomUUID();
        store.append(crew, CREW_MEMBER, ExpectedVersion.NONE,
                List.of(event("DutyAssigned", 1), event("DutyUnassigned", 1)), metadata());

        assertThat(store.load(crew)).isEqualTo(store.load(crew));
    }

    /**
     * append_events makes a gap impossible, so this writes rows directly (the trigger allows
     * INSERT) to prove load would refuse a corrupted history rather than replay it.
     */
    @Test
    void aHistoryWithAGapFailsToLoad() {
        UUID crew = UUID.randomUUID();
        insertDirectly(crew, 1);
        insertDirectly(crew, 3);

        assertThatThrownBy(() -> store.load(crew))
                .isInstanceOf(CorruptedHistoryException.class)
                .hasMessage("History %s has version 3 where version 2 was expected", crew)
                .satisfies(e -> {
                    CorruptedHistoryException corrupted = (CorruptedHistoryException) e;
                    assertThat(corrupted.aggregateId()).isEqualTo(crew);
                    assertThat(corrupted.expectedVersion()).isEqualTo(2);
                    assertThat(corrupted.actualVersion()).isEqualTo(3);
                });
    }

    private void insertDirectly(UUID aggregateId, long version) {
        jdbc.sql("""
                        INSERT INTO event_store.events
                            (aggregate_id, aggregate_type, version, event_type, payload, occurred_at,
                             actor_type, actor_id, correlation_id)
                        VALUES (?, 'CrewMember', ?, 'DutyAssigned', '{}'::jsonb, now(),
                                'SYSTEM', 'test', gen_random_uuid())
                        """)
                .params(aggregateId, version)
                .update();
    }
}
