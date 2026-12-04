package com.aleksandarsabev.rosterforge.eventstore;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;

/**
 * A saved event, read back: where it sits in its history, who caused it, and the event itself.
 * The store returns the event as raw JSON; each aggregate swaps it for its own event type.
 *
 * @param id         the event's position across all histories
 * @param version    its position within its own history, starting at 1
 * @param recordedAt when it was saved
 * @param <E>        the event: raw JSON, or the decoded event
 */
public record RecordedEvent<E>(
        long id,
        UUID aggregateId,
        String aggregateType,
        long version,
        String eventType,
        E event,
        EventMetadata metadata,
        Instant recordedAt) {

    public RecordedEvent {
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(aggregateType, "aggregateType");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(recordedAt, "recordedAt");
    }

    /** The same saved event, carrying a different form of the event, e.g. decoded from JSON. */
    public <T> RecordedEvent<T> withEvent(T decoded) {
        return new RecordedEvent<>(id, aggregateId, aggregateType, version, eventType, decoded, metadata, recordedAt);
    }
}
