package com.aleksandarsabev.rosterforge.crew.view;

import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER;

import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.stereotype.Component;

import com.aleksandarsabev.rosterforge.crew.view.exception.MalformedRecordException;

/**
 * Blocks a crew member whose event still fails after the retries, so their later events wait
 * while others carry on. Returning commits the offset; throwing redelivers the record.
 */
@Component
public class CrewRosterBlocker implements ConsumerRecordRecoverer {

    private static final Logger log = LoggerFactory.getLogger("rosterforge.view.crew-roster");

    // One statement, so no transaction is needed. A crew member whose first event failed has
    // no progress row yet and gets one. The first block is kept: it holds the original cause.
    // An event at or below the last applied version is not blocked (see accept).
    private static final String BLOCK = """
            INSERT INTO read_model.crew_roster_progress AS p
                (crew_member_id, blocked_version, blocked_at, blocked_reason)
            VALUES (:crewMemberId, :version, now(), :reason)
            ON CONFLICT (crew_member_id) DO UPDATE
            SET blocked_version = EXCLUDED.blocked_version,
                blocked_at = EXCLUDED.blocked_at,
                blocked_reason = EXCLUDED.blocked_reason
            WHERE p.blocked_version IS NULL
              AND EXCLUDED.blocked_version > p.last_applied_version
            """;

    private static final String PROGRESS = """
            SELECT last_applied_version, blocked_version
            FROM read_model.crew_roster_progress
            WHERE crew_member_id = :crewMemberId
            """;

    private final CrewRosterRecordParser parser = new CrewRosterRecordParser();
    private final JdbcClient jdbc;

    public CrewRosterBlocker(@Qualifier(VIEW_UPDATER) JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Blocks the record's crew member; throws if the record doesn't say who it is about. */
    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
        FailedEvent failed = identify(record, cause);

        if (block(failed, cause)) {
            log.error("blocked crew member {} at v{}: its event can't be applied ({})",
                    failed.crewMemberId(), failed.version(), failed.where(), cause);
        } else {
            reportNotBlocked(failed, cause);
        }
    }

    /** Which crew member and version failed. Throws when the record doesn't say. */
    private FailedEvent identify(ConsumerRecord<?, ?> record, Throwable cause) {
        String where = record.topic() + "-" + record.partition() + "@" + record.offset();
        try {
            return new FailedEvent(parser.crewMemberId(record), parser.version(record), where);
        } catch (MalformedRecordException unidentifiable) {
            // No crew member to block. Rethrowing keeps the offset, so the record comes back
            // and its partition stops: loud, never a silent skip.
            log.error("can't block: record {} doesn't say which crew member or version it is; "
                    + "its partition stops until it is dealt with", where, cause);
            throw unidentifiable;
        }
    }

    /** Saves the block. False when nothing was written: see {@link #reportNotBlocked}. */
    private boolean block(FailedEvent failed, Throwable cause) {
        return jdbc.sql(BLOCK)
                .param("crewMemberId", failed.crewMemberId())
                .param("version", failed.version())
                .param("reason", cause.getClass().getName() + ": " + cause.getMessage())
                .update() == 1;
    }

    /** Says why nothing was blocked: an earlier block is kept, or the event was already applied. */
    private void reportNotBlocked(FailedEvent failed, Throwable cause) {
        Progress progress = progress(failed.crewMemberId());
        if (progress.blocked() != null) {
            log.warn("crew member {} v{} failed but is already blocked at v{} ({})",
                    failed.crewMemberId(), failed.version(), progress.blocked(), failed.where(), cause);
        } else {
            // At or below the last applied version: already in the view, so treated like a duplicate.
            log.warn("crew member {} v{} failed but was already applied (last applied v{}); not blocked ({})",
                    failed.crewMemberId(), failed.version(), progress.lastApplied(), failed.where(), cause);
        }
    }

    private Progress progress(UUID crewMemberId) {
        return jdbc.sql(PROGRESS)
                .param("crewMemberId", crewMemberId)
                .query((rs, rowNum) -> new Progress(
                        rs.getLong("last_applied_version"),
                        rs.getObject("blocked_version", Long.class)))
                .single();
    }

    /** The event that failed, and where it sits in Kafka (topic-partition@offset) for the logs. */
    private record FailedEvent(UUID crewMemberId, long version, String where) {}

    private record Progress(long lastApplied, Long blocked) {}
}
