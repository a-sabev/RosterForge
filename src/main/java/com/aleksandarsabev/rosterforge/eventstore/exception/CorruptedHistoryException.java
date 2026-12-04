package com.aleksandarsabev.rosterforge.eventstore.exception;

import java.util.UUID;

/**
 * A stored history has a gap in its versions, so it can't be trusted for replay. The normal
 * write path can't cause this, so retrying won't help: someone has to look at the data.
 */
public class CorruptedHistoryException extends RuntimeException {

    private static final String MESSAGE = "History %s has version %d where version %d was expected";

    private final UUID aggregateId;
    private final long expectedVersion;
    private final long actualVersion;

    public CorruptedHistoryException(UUID aggregateId, long expectedVersion, long actualVersion) {
        super(MESSAGE.formatted(aggregateId, actualVersion, expectedVersion));
        this.aggregateId = aggregateId;
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    public UUID aggregateId() {
        return aggregateId;
    }

    public long expectedVersion() {
        return expectedVersion;
    }

    public long actualVersion() {
        return actualVersion;
    }
}
