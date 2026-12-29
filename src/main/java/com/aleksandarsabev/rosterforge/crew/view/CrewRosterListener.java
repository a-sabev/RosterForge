package com.aleksandarsabev.rosterforge.crew.view;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberEventCodec;
import com.aleksandarsabev.rosterforge.crew.view.exception.MalformedRecordException;
import com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision;

@Component
public class CrewRosterListener {

    // Named after the view's consumer group (ADR-0004), so the name tags every line and its
    // level can be set on its own: logging.level.rosterforge.view.crew-roster=debug
    private static final Logger log = LoggerFactory.getLogger("rosterforge.view.crew-roster");

    private final CrewMemberEventCodec codec = new CrewMemberEventCodec();
    private final CrewRosterUpdater updater;

    public CrewRosterListener(CrewRosterUpdater updater) {
        this.updater = updater;
    }

    @KafkaListener(
            topics = "rosterforge.CrewMember.events",   // which topic to read
            groupId = "rosterforge.view.crew-roster")   // who is reading: Kafka keeps this group's position
    public void onEvent(ConsumerRecord<String, String> record) {
        UUID crewMemberId = crewMemberId(record);
        long version = version(record);
        long eventId = eventId(record);
        String eventType = eventType(record);
        Instant occurredAt = instant(record, "occurredAt");
        Instant createdAt = instant(record, "createdAt");

        CrewMemberEvent event = codec.fromStored(eventId, eventType, record.value());
        Decision result = updater.handle(crewMemberId, version, occurredAt, createdAt, event);
        report(result, crewMemberId, version, eventType, record);
    }

    /**
     * Gaps and blocked crew members are warnings: a person should look at them. Applied events
     * and duplicates are expected (duplicates come with every restart), so they are debug only.
     * Failures are not logged here: they propagate to the container's error handler.
     */
    private static void report(Decision result, UUID crewMemberId, long version, String eventType,
            ConsumerRecord<String, String> record) {
        switch (result) {
            case APPLY -> log.debug("applied {} v{} of crew member {} ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
            case SKIP_DUPLICATE -> log.debug("skipped duplicate {} v{} of crew member {} ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
            case REPORT_GAP -> log.warn("gap: {} v{} of crew member {} not applied, an earlier version is missing ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
            case REPORT_BLOCKED -> log.warn("blocked: {} v{} of crew member {} not applied, the crew member is blocked ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
        }
    }

    // --- parsing the record ----------------------------------------------------------------
    // Every problem throws MalformedRecordException naming the record and what is wrong with
    // it. Nothing here returns a default: a broken record must stop processing, never be read
    // as something else.

    /** The record's key: the crew member's id (the event's aggregate_id). */
    private static UUID crewMemberId(ConsumerRecord<String, String> record) {
        if (record.key() == null) {
            throw malformed(record, "no key", null);
        }
        return parse(record, "key", record.key(), UUID::fromString);
    }

    /** Header "version": the event's version in the crew member's history, at least 1. */
    private static long version(ConsumerRecord<String, String> record) {
        long version = parse(record, "version", header(record, "version"), Long::parseLong);
        if (version < 1) {
            throw malformed(record, "version " + version + " is below 1", null);
        }
        return version;
    }

    /** Header "id": the event's id in event_store.events, used in error messages. */
    private static long eventId(ConsumerRecord<String, String> record) {
        return parse(record, "id", header(record, "id"), Long::parseLong);
    }

    /** Header "eventType": the stored type name, passed to the codec as is. */
    private static String eventType(ConsumerRecord<String, String> record) {
        return header(record, "eventType");
    }

    /** Header "occurredAt" or "createdAt": an ISO-8601 instant. */
    private static Instant instant(ConsumerRecord<String, String> record, String name) {
        return parse(record, name, header(record, name), Instant::parse);
    }

    /** A header's value as text. Missing or empty headers are an error, never null. */
    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            throw malformed(record, "header '" + name + "' is missing", null);
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    /** Converts {@code text}; a conversion failure names the field and keeps the cause. */
    private static <T> T parse(ConsumerRecord<String, String> record, String field, String text,
            Function<String, T> converter) {
        try {
            return converter.apply(text);
        } catch (RuntimeException e) {
            throw malformed(record, field + " '" + text + "' can't be read", e);
        }
    }

    private static MalformedRecordException malformed(ConsumerRecord<String, String> record, String problem,
            Throwable cause) {
        return new MalformedRecordException(record.topic(), record.partition(), record.offset(), problem, cause);
    }
}
