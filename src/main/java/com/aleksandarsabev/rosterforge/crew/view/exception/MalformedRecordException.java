package com.aleksandarsabev.rosterforge.crew.view.exception;

/**
 * A Kafka record can't be read: a header or the key is missing or not in the expected format.
 * Retrying won't help, because the record stays the same; processing stops for its crew member
 * rather than skipping it.
 */
public class MalformedRecordException extends RuntimeException {

    private static final String MESSAGE = "Malformed record %s-%d@%d: %s";

    public MalformedRecordException(String topic, int partition, long offset, String problem, Throwable cause) {
        super(MESSAGE.formatted(topic, partition, offset, problem), cause);
    }
}
