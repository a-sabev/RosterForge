package com.aleksandarsabev.rosterforge.crew.view;

import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER;
import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER_TRANSACTIONS;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.aleksandarsabev.rosterforge.eventstore.RecordedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.persistence.CrewMemberHistory;
import com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision;
import com.aleksandarsabev.rosterforge.crew.view.exception.GapNotFillableException;
import com.aleksandarsabev.rosterforge.eventstore.exception.CorruptedHistoryException;

/**
 * Keeps {@code read_model.crew_roster} and its progress current, one event at a time
 * (ADR-0004 §2, TICKET-022). Runs on the view updater's pool and transactions.
 *
 * <p>Each event is handled in one transaction:
 * <ol>
 *   <li>the crew member's progress row is created if missing, then locked, so a second instance
 *       handling the same crew member (during a rebalance) waits for this one to commit;</li>
 *   <li>{@link CrewRosterDecider} decides what to do with the event;</li>
 *   <li>on APPLY, DutyAssigned adds a roster row, DutyUnassigned removes it, and the progress
 *       moves to this version;</li>
 *   <li>on FILL_GAP (TICKET-023), the missing versions are first read from the event store and
 *       applied in order, then the event is applied as on APPLY; if the store can't supply them
 *       all, {@link GapNotFillableException} rolls everything back and the crew member is blocked;</li>
 *   <li>a duplicate or a blocked crew member changes nothing.</li>
 * </ol>
 *
 * <p>The decision is returned for the listener to report.
 *
 * <p>Decisions recorded here:
 * <ul>
 *   <li>the kind and role columns hold the Java enum names;</li>
 *   <li>a DutyUnassigned whose duty has no roster row removes nothing and is not an error.</li>
 * </ul>
 */
@Component
public class CrewRosterUpdater {

    private static final String ENSURE_PROGRESS = """
            INSERT INTO read_model.crew_roster_progress (crew_member_id)
            VALUES (:crewMemberId)
            ON CONFLICT (crew_member_id) DO NOTHING
            """;

    private static final String LOCK_PROGRESS = """
            SELECT last_applied_version, blocked_version
            FROM read_model.crew_roster_progress
            WHERE crew_member_id = :crewMemberId
            FOR UPDATE
            """;

    private static final String ADD_DUTY = """
            INSERT INTO read_model.crew_roster
                (crew_member_id, duty_id, kind, role, starts_at, ends_at, assigned_at)
            VALUES (:crewMemberId, :dutyId, :kind, :role, :startsAt, :endsAt, :assignedAt)
            """;

    private static final String REMOVE_DUTY = """
            DELETE FROM read_model.crew_roster
            WHERE crew_member_id = :crewMemberId AND duty_id = :dutyId
            """;

    private static final String SAVE_PROGRESS = """
            UPDATE read_model.crew_roster_progress
            SET last_applied_version = :version,
                last_applied_created_at = :createdAt
            WHERE crew_member_id = :crewMemberId
            """;

    // The crew roster view's logger (see CrewRosterListener).
    private static final Logger log = LoggerFactory.getLogger("rosterforge.view.crew-roster");

    private final JdbcClient jdbc;
    private final CrewMemberHistory history;
    private final CrewRosterDecider decider = new CrewRosterDecider();

    public CrewRosterUpdater(@Qualifier(VIEW_UPDATER) JdbcClient jdbc, CrewMemberHistory history) {
        this.jdbc = jdbc;
        this.history = history;
    }

    /**
     * @param crewMemberId the record's key
     * @param version      the event's version (header {@code version}, checked to be at least 1)
     * @param occurredAt   when it happened (header {@code occurredAt}); a DutyAssigned's assigned_at
     * @param createdAt    when it was recorded (header {@code createdAt}); saved with the progress
     * @param event        the decoded payload
     * @return what was done, so the listener can report it
     */
    @Transactional(VIEW_UPDATER_TRANSACTIONS)
    public Decision handle(UUID crewMemberId, long version, Instant occurredAt, Instant createdAt,
                           CrewMemberEvent event) {
        Progress progress = lockProgress(crewMemberId);
        Decision decision = decider.decide(progress.lastApplied(), progress.blocked(), version);

        switch (decision) {
            case APPLY -> applyAndSaveProgress(crewMemberId, version, occurredAt, createdAt, event);
            case FILL_GAP -> {
                fillGap(crewMemberId, progress.lastApplied(), version);
                applyAndSaveProgress(crewMemberId, version, occurredAt, createdAt, event);
            }
            case SKIP_DUPLICATE, REPORT_BLOCKED -> {
                // nothing to change: the listener reports the decision
            }
        }
        return decision;
    }

    /** Applies the arriving event and moves the progress to its version, once. */
    private void applyAndSaveProgress(UUID crewMemberId, long version, Instant occurredAt, Instant createdAt,
            CrewMemberEvent event) {
        apply(event, crewMemberId, occurredAt);
        saveProgress(crewMemberId, version, createdAt);
    }

    /**
     * A crew member's progress: the last applied version (0 if none), and the blocked one or null.
     */
    private record Progress(long lastApplied, Long blocked) {
    }

    /**
     * TICKET-023: applies the versions between the last applied one and the arriving one, read
     * from the event store (ADR-0003 §5), so the view ends up as if every version had arrived.
     * Runs inside {@link #handle}'s transaction: if anything fails, nothing of the gap is kept.
     *
     * <p>Decided: the history is read in its own transaction through {@link CrewMemberHistory}
     * (the event store keeps the events table's SQL); no cap on the gap's size; a store that
     * can't supply every missing version means nothing is applied and the crew member is blocked.
     */
    private void fillGap(UUID crewMemberId, long lastApplied, long arrivingVersion) {
        List<RecordedEvent<CrewMemberEvent>> loadedHistory;
        try {
            loadedHistory = history.load(crewMemberId);
        } catch (CorruptedHistoryException corrupted) {
            throw new GapNotFillableException(crewMemberId, lastApplied, arrivingVersion, corrupted);
        }

        List<RecordedEvent<CrewMemberEvent>> missingVersions = loadedHistory.stream()
                .filter(recorded -> isMissingVersion(recorded, lastApplied, arrivingVersion))
                .toList();

        if (!allVersionsFound(missingVersions, lastApplied, arrivingVersion)) {
            throw new GapNotFillableException(crewMemberId, lastApplied, arrivingVersion,
                    missingVersions.size());
        }

        // A warning on every fill: gaps shouldn't happen, so each one is worth a look. Logged
        // before the commit, so it says "filling": if the transaction rolls back, the blocker
        // logs that too.
        log.warn("filling a gap for crew member {}: v{}-v{} read from the event store before v{}",
                crewMemberId, lastApplied + 1, arrivingVersion - 1, arrivingVersion);
        missingVersions.forEach(recorded ->
                apply(recorded.event(), crewMemberId, recorded.metadata().occurredAt()));
    }

    /**
     * Creates the progress row if missing, so there is always a row to lock, then locks it.
     */
    private Progress lockProgress(UUID crewMemberId) {
        jdbc.sql(ENSURE_PROGRESS)
                .param("crewMemberId", crewMemberId)
                .update();

        return jdbc.sql(LOCK_PROGRESS)
                .param("crewMemberId", crewMemberId)
                .query((rs, rowNum) -> new Progress(
                        rs.getLong("last_applied_version"),
                        rs.getObject("blocked_version", Long.class)))   // NULL stays null
                .single();
    }

    private void apply(CrewMemberEvent event, UUID crewMemberId, Instant occurredAt) {
        switch (event) {
            case DutyAssigned assigned -> addDuty(crewMemberId, assigned, occurredAt);
            case DutyUnassigned unassigned -> removeDuty(crewMemberId, unassigned.dutyId());
        }
    }

    private void addDuty(UUID crewMemberId, DutyAssigned assigned, Instant occurredAt) {
        jdbc.sql(ADD_DUTY)
                .param("crewMemberId", crewMemberId)
                .param("dutyId", assigned.dutyId())
                .param("kind", assigned.kind().name())
                .param("role", assigned.role().name())
                .param("startsAt", utc(assigned.start()))
                .param("endsAt", utc(assigned.end()))
                .param("assignedAt", utc(occurredAt))
                .update();
    }

    private void removeDuty(UUID crewMemberId, UUID dutyId) {
        jdbc.sql(REMOVE_DUTY)
                .param("crewMemberId", crewMemberId)
                .param("dutyId", dutyId)
                .update();
    }

    /**
     * Moves the bookmark in the same transaction, so a redelivery of this event is a duplicate.
     */
    private void saveProgress(UUID crewMemberId, long version, Instant createdAt) {
        jdbc.sql(SAVE_PROGRESS)
                .param("crewMemberId", crewMemberId)
                .param("version", version)
                .param("createdAt", utc(createdAt))
                .update();
    }

    /**
     * The Postgres driver accepts OffsetDateTime, not Instant.
     */
    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    /** Above the last applied version and below the arriving one: what the view is missing. */
    private static boolean isMissingVersion(RecordedEvent<CrewMemberEvent> recorded, long lastApplied,
            long arrivingVersion) {
        return recorded.version() > lastApplied && recorded.version() < arrivingVersion;
    }

    /**
     * Counting is enough: {@link CrewMemberHistory#load} rejects a history with holes, so the
     * versions found can only fall short at the end, never skip one in the middle.
     */
    private static boolean allVersionsFound(List<RecordedEvent<CrewMemberEvent>> versions, long lastApplied,
            long arrivingVersion) {
        long desiredCount = arrivingVersion - lastApplied - 1;
        return versions.size() == desiredCount;
    }
}
