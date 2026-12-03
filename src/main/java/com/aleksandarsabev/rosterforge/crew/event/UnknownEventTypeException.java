package com.aleksandarsabev.rosterforge.crew.event;

/**
 * A stored event has an {@code event_type} no Java type is registered for. Reading must stop:
 * skipping the row or substituting a default would rebuild the wrong state without warning.
 */
public class UnknownEventTypeException extends RuntimeException {

    private static final String MESSAGE = "Unknown event type '%s' (event id %d); no Java type is registered for it";

    private final String eventType;
    private final long eventId;

    public UnknownEventTypeException(String eventType, long eventId) {
        super(MESSAGE.formatted(eventType, eventId));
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
