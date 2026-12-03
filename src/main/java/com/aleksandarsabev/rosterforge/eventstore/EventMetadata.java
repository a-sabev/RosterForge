package com.aleksandarsabev.rosterforge.eventstore;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The envelope shared by every event of one append (ADR-0002 §4). Always supplied by the caller:
 * the store records facts, it never decides when they happened or which flow they belong to.
 *
 * @param actor         who caused the facts
 * @param occurredAt    when they happen or happened in the real world
 * @param correlationId the flow they belong to; a single command is a flow of one
 * @param causationId   the message that directly caused them; {@code null} for a direct action
 */
public record EventMetadata(Actor actor, Instant occurredAt, UUID correlationId, UUID causationId) {

    public EventMetadata {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(correlationId, "correlationId");
    }
}
