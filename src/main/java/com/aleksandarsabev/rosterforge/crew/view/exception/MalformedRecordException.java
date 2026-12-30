package com.aleksandarsabev.rosterforge.crew.view.exception;

/** A Kafka record's key or a header is missing or unreadable; not retried. */
public class MalformedRecordException extends RuntimeException {

    private static final String MESSAGE = "Malformed record %s-%d@%d: %s";

    public MalformedRecordException(String topic, int partition, long offset, String problem, Throwable cause) {
        super(MESSAGE.formatted(topic, partition, offset, problem), cause);
    }
}
