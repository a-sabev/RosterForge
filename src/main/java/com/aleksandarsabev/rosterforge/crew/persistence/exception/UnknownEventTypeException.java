package com.aleksandarsabev.rosterforge.crew.persistence.exception;

/**
 * A saved event has a type name this code doesn't know. Loading stops here: skipping the event
 * would quietly rebuild the wrong roster.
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
