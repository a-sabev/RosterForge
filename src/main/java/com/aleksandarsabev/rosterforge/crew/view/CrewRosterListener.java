package com.aleksandarsabev.rosterforge.crew.view;

import java.time.Instant;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberEventSerializer;
import com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision;

@Component
public class CrewRosterListener {

    // Named after the view's consumer group (ADR-0004), so the name tags every line and its
    // level can be set on its own: logging.level.rosterforge.view.crew-roster=debug
    private static final Logger log = LoggerFactory.getLogger("rosterforge.view.crew-roster");

    private final CrewRosterRecordParser parser = new CrewRosterRecordParser();
    private final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();
    private final CrewRosterUpdater updater;

    public CrewRosterListener(CrewRosterUpdater updater) {
        this.updater = updater;
    }

    /**
     * Consumes one record: reads the key and headers, decodes the payload into an event and
     * passes it to the updater, which applies it, skips it as a duplicate, or reports a gap or
     * an already blocked crew member. A failure is not caught here: it goes to the container's
     * error handler, which retries and blocks the crew member.
     */
    @KafkaListener(
            topics = "rosterforge.CrewMember.events",   // which topic to read
            groupId = "rosterforge.view.crew-roster")   // who is reading: Kafka keeps this group's position
    public void onEvent(ConsumerRecord<String, String> record) {
        UUID crewMemberId = parser.crewMemberId(record);
        long version = parser.version(record);
        long eventId = parser.eventId(record);
        String eventType = parser.eventType(record);
        Instant occurredAt = parser.instant(record, "occurredAt");
        Instant createdAt = parser.instant(record, "createdAt");

        CrewMemberEvent event = serializer.fromStored(eventId, eventType, record.value());
        Decision result = updater.handle(crewMemberId, version, occurredAt, createdAt, event);
        report(result, crewMemberId, version, eventType, record);
    }

    /** Logs the outcome based on the returned decision. */
    private static void report(Decision result, UUID crewMemberId, long version, String eventType,
            ConsumerRecord<String, String> record) {
        switch (result) {
            case APPLY -> log.info("applied {} v{} of crew member {} ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
            case SKIP_DUPLICATE -> log.debug("skipped duplicate {} v{} of crew member {} ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
            // The updater has already warned with the filled range.
            case FILL_GAP -> log.info("applied {} v{} of crew member {} after filling its gap ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
            case REPORT_BLOCKED -> log.warn("blocked: {} v{} of crew member {} not applied, the crew member is blocked ({}-{}@{})",
                    eventType, version, crewMemberId, record.topic(), record.partition(), record.offset());
        }
    }
}
