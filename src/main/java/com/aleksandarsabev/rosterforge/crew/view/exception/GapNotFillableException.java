package com.aleksandarsabev.rosterforge.crew.view.exception;

import java.util.UUID;

import com.aleksandarsabev.rosterforge.eventstore.exception.CorruptedHistoryException;

/**
 * A version gap can't be filled from the event store (TICKET-023): the crew member's history
 * stops short of the arriving version, or has a hole. The store and Kafka disagree, so nothing
 * of the gap is applied and the crew member is blocked for someone to investigate. Retrying
 * won't help: the store won't grow the missing versions on its own.
 */
public class GapNotFillableException extends RuntimeException {

    private static final String TOO_SHORT =
            "Can't fill the gap of crew member %s: last applied v%d, arrived v%d, so %d missing "
            + "versions were expected from the event store but %d were found";

    private static final String CORRUPTED =
            "Can't fill the gap of crew member %s: last applied v%d, arrived v%d, but the event "
            + "store's history is corrupted";

    /** The history ends before the version just below the arriving one. */
    public GapNotFillableException(UUID crewMemberId, long lastApplied, long arrivingVersion, int found) {
        super(TOO_SHORT.formatted(crewMemberId, lastApplied, arrivingVersion,
                arrivingVersion - lastApplied - 1, found));
    }

    /** The history has a hole; the cause says where. */
    public GapNotFillableException(UUID crewMemberId, long lastApplied, long arrivingVersion,
            CorruptedHistoryException cause) {
        super(CORRUPTED.formatted(crewMemberId, lastApplied, arrivingVersion), cause);
    }
}
