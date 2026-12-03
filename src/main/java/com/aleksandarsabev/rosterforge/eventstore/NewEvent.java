package com.aleksandarsabev.rosterforge.eventstore;

import java.util.Objects;

/**
 * An event ready to be stored, already converted by its aggregate's codec. The store knows no
 * aggregate's event types; it only stores the declared type name and the JSON payload.
 *
 * @param eventType the declared type name, e.g. {@code DutyAssigned}
 * @param payload   the event's JSON
 */
public record NewEvent(String eventType, String payload) {

    public NewEvent {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
    }
}
