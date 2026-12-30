package com.aleksandarsabev.rosterforge.eventstore;

import java.util.Objects;

/** An event ready to be saved: its type name and JSON. */
public record NewEvent(String eventType, String payload) {

    public NewEvent {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
    }
}
