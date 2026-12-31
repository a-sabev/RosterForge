package com.aleksandarsabev.rosterforge.crew.command;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEventSerializer;
import com.aleksandarsabev.rosterforge.crew.event.exception.UnknownEventTypeException;
import com.aleksandarsabev.rosterforge.eventstore.EventStore;
import com.aleksandarsabev.rosterforge.eventstore.RecordedEvent;

/** Reads a crew member's history from the event store and turns it back into crew events. */
@Component
public class CrewMemberHistory {

    /** Marks every crew member's history in the events table. Saved rows keep it, so never change it. */
    public static final String AGGREGATE_TYPE = "CrewMember";

    private static final String WRONG_AGGREGATE_TYPE =
            "History %s is a '%s' history, not a '" + AGGREGATE_TYPE + "' history (event id %d)";

    private final EventStore store;
    private final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();

    public CrewMemberHistory(EventStore store) {
        this.store = store;
    }

    /**
     * Every event of one crew member, oldest first. Empty if they have no history yet.
     *
     * @throws IllegalStateException     if the id belongs to another kind of history
     * @throws UnknownEventTypeException if a saved event has a type this code doesn't know
     */
    public List<RecordedEvent<CrewMemberEvent>> load(UUID crewMemberId) {
        return store.load(crewMemberId).stream()
                .map(this::decode)
                .toList();
    }

    private RecordedEvent<CrewMemberEvent> decode(RecordedEvent<String> stored) {
        if (!AGGREGATE_TYPE.equals(stored.aggregateType())) {
            throw new IllegalStateException(WRONG_AGGREGATE_TYPE.formatted(
                    stored.aggregateId(), stored.aggregateType(), stored.id()));
        }
        return stored.withEvent(serializer.fromStored(stored.id(), stored.eventType(), stored.event()));
    }
}
