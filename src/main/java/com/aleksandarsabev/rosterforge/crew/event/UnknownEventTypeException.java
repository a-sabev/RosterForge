package com.aleksandarsabev.rosterforge.crew.event;

/**
 * A stored event has an {@code event_type} no Java type is registered for. Reading must stop:
 * skipping the row or substituting a default would rebuild the wrong state without warning.
 */
public class UnknownEventTypeException extends RuntimeException {

    private final String eventType;
    private final long eventId;

    public UnknownEventTypeException(String eventType, long eventId) {
        super("Unknown event type '" + eventType + "' (event id " + eventId
                + "); no Java type is registered for it");
        this.eventType = eventType;
        this.eventId = eventId;
    }

    public String eventType() {
        return eventType;
    }

    public long eventId() {
        return eventId;
    }
}
