package com.aleksandarsabev.rosterforge.eventstore.envelope;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Who caused an event, when it happened and which action it belongs to. The caller always
 * supplies it; the store never makes these values up.
 *
 * @param occurredAt    when it happened in the real world, not when it was saved
 * @param correlationId groups the events of one action, e.g. both sides of a swap
 * @param causationId   what directly triggered it; empty for a direct user action
 */
public record EventMetadata(Actor actor, Instant occurredAt, UUID correlationId, UUID causationId) {

    public EventMetadata {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(correlationId, "correlationId");
    }
}
