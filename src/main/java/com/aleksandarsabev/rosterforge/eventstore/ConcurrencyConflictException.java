package com.aleksandarsabev.rosterforge.eventstore;

import java.util.UUID;

/**
 * The history was not at the version the caller expected: someone else appended first, or the
 * caller's expected version is wrong. Nothing was stored. The caller can reload the history,
 * decide again and retry.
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
