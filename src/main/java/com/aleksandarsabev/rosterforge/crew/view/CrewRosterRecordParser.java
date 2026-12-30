package com.aleksandarsabev.rosterforge.crew.view;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;

import com.aleksandarsabev.rosterforge.crew.view.exception.MalformedRecordException;

/**
 * Parses a crew event record from {@code rosterforge.CrewMember.events}, as the
 * relay publishes it (ADR-0003): the key is the crew member's id, the envelope is in headers.
 * Used by the listener and by the blocker.
 *
 * <p>Every problem throws {@link MalformedRecordException} naming the record and what is wrong
 * with it. Nothing here returns a default: a broken record must stop processing, never be read
 * as something else.
 */
class CrewRosterRecordParser {

    /** The record's key: the crew member's id (the event's aggregate_id). */
    UUID crewMemberId(ConsumerRecord<?, ?> record) {
        if (!(record.key() instanceof String key)) {
            throw malformed(record, "no key", null);
        }
        return parse(record, "key", key, UUID::fromString);
    }

    /** Header "version": the event's version in the crew member's history, at least 1. */
    long version(ConsumerRecord<?, ?> record) {
        long version = parse(record, "version", header(record, "version"), Long::parseLong);
        if (version < 1) {
            throw malformed(record, "version " + version + " is below 1", null);
        }
        return version;
    }

    /** Header "id": the event's id in event_store.events, used in error messages. */
    long eventId(ConsumerRecord<?, ?> record) {
        return parse(record, "id", header(record, "id"), Long::parseLong);
    }

    /** Header "eventType": the stored type name, passed to the serializer as is. */
    String eventType(ConsumerRecord<?, ?> record) {
        return header(record, "eventType");
    }

    /** Header "occurredAt" or "createdAt": an ISO-8601 instant. */
    Instant instant(ConsumerRecord<?, ?> record, String name) {
        return parse(record, name, header(record, name), Instant::parse);
    }

    /** A header's value as text. Missing or empty headers are an error, never null. */
    private String header(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            throw malformed(record, "header '" + name + "' is missing", null);
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    /** Converts {@code text}; a conversion failure names the field and keeps the cause. */
    private <T> T parse(ConsumerRecord<?, ?> record, String field, String text, Function<String, T> converter) {
        try {
            return converter.apply(text);
        } catch (RuntimeException e) {
            throw malformed(record, field + " '" + text + "' can't be read", e);
        }
    }

    private MalformedRecordException malformed(ConsumerRecord<?, ?> record, String problem, Throwable cause) {
        return new MalformedRecordException(record.topic(), record.partition(), record.offset(), problem, cause);
    }
}
