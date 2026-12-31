package com.aleksandarsabev.rosterforge.crew.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEventSerializer;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.event.exception.UnknownEventTypeException;
import com.aleksandarsabev.rosterforge.eventstore.EventStore;
import com.aleksandarsabev.rosterforge.eventstore.ExpectedVersion;
import com.aleksandarsabev.rosterforge.eventstore.NewEvent;
import com.aleksandarsabev.rosterforge.eventstore.RecordedEvent;
import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;

/** A crew member's history loads back as the TICKET-007 event types (TICKET-010). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CrewMemberHistoryTests {

    static final Instant START = Instant.parse("2026-12-10T04:00:00Z");
    static final Instant END = Instant.parse("2026-12-10T09:30:00Z");

    @Autowired
    CrewMemberHistory history;

    @Autowired
    EventStore store;

    final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();

    @Test
    void loadsTheStoredEventsAsCrewMemberEventsInOrder() {
        UUID crew = UUID.randomUUID();
        UUID flight = UUID.randomUUID();
        UUID training = UUID.randomUUID();
        List<CrewMemberEvent> events = List.of(
                new DutyAssigned(flight, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN),
                new DutyAssigned(training, DutyKind.TRAINING, START.plusSeconds(86_400), END.plusSeconds(86_400), DutyRole.CAPTAIN),
                new DutyUnassigned(flight, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN));
        append(crew, ExpectedVersion.NONE, events);

        List<RecordedEvent<CrewMemberEvent>> loaded = history.load(crew);

        assertThat(loaded).extracting(RecordedEvent::event).containsExactlyElementsOf(events);
        assertThat(loaded).extracting(RecordedEvent::version).containsExactly(1L, 2L, 3L);
    }

    @Test
    void aCrewMemberWithNoHistoryLoadsAsEmpty() {
        assertThat(history.load(UUID.randomUUID())).isEmpty();
    }

    @Test
    void loadingTwiceGivesIdenticalResults() {
        UUID crew = UUID.randomUUID();
        append(crew, ExpectedVersion.NONE,
                List.of(new DutyAssigned(UUID.randomUUID(), DutyKind.FLIGHT, START, END, DutyRole.FIRST_OFFICER)));

        assertThat(history.load(crew)).isEqualTo(history.load(crew));
    }

    @Test
    void anUnknownEventTypeFailsTheLoadAndNamesIt() {
        UUID crew = UUID.randomUUID();
        append(crew, ExpectedVersion.NONE,
                List.of(new DutyAssigned(UUID.randomUUID(), DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN)));
        store.append(crew, CrewMemberHistory.AGGREGATE_TYPE, 1, List.of(new NewEvent("DutyMoved", "{}")), metadata());

        assertThatThrownBy(() -> history.load(crew))
                .isInstanceOf(UnknownEventTypeException.class)
                .hasMessageContaining("'DutyMoved'");
    }

    @Test
    void anotherKindOfHistoryIsRefused() {
        UUID swap = UUID.randomUUID();
        store.append(swap, "Swap", ExpectedVersion.NONE, List.of(new NewEvent("SwapRequested", "{}")), metadata());

        assertThatThrownBy(() -> history.load(swap))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'Swap'");
    }

    private void append(UUID crew, long expectedVersion, List<CrewMemberEvent> events) {
        List<NewEvent> encoded = events.stream()
                .map(e -> new NewEvent(serializer.typeName(e), serializer.toPayload(e)))
                .toList();
        store.append(crew, CrewMemberHistory.AGGREGATE_TYPE, expectedVersion, encoded, metadata());
    }

    private static EventMetadata metadata() {
        return new EventMetadata(Actor.user(UUID.randomUUID().toString(), "CREW_PLANNER"),
                Instant.parse("2026-12-03T10:00:00Z"), UUID.randomUUID(), null);
    }
}
