package com.aleksandarsabev.rosterforge.eventstore.exception;

import java.util.UUID;

/**
 * The history changed since the caller read it, so nothing was saved. Reload it and try again.
 */
public class ConcurrencyConflictException extends RuntimeException {

    private static final String MESSAGE = "History %s is not at version %d; reload it and retry";

    private final UUID aggregateId;
    private final long expectedVersion;

    public ConcurrencyConflictException(UUID aggregateId, long expectedVersion, Throwable cause) {
        super(MESSAGE.formatted(aggregateId, expectedVersion), cause);
        this.aggregateId = aggregateId;
        this.expectedVersion = expectedVersion;
    }

    public UUID aggregateId() {
        return aggregateId;
    }

    public long expectedVersion() {
        return expectedVersion;
    }
}
