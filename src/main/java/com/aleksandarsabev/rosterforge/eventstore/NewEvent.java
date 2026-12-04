package com.aleksandarsabev.rosterforge.eventstore;

import java.util.Objects;

/**
 * An event ready to be saved: its type name and its JSON. Each aggregate converts its own
 * events into this, so the store never needs to know what a duty or a swap is.
 */
public record NewEvent(String eventType, String payload) {

    public NewEvent {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
    }
}
