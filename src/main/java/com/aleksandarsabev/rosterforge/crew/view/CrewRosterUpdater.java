package com.aleksandarsabev.rosterforge.crew.view;

import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER;
import static com.aleksandarsabev.rosterforge.config.ViewUpdaterDatabaseConfiguration.VIEW_UPDATER_TRANSACTIONS;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision;

/**
 * Keeps {@code read_model.crew_roster} and its progress current, one event at a time
 * (ADR-0004 §2, TICKET-022). Runs on the view updater's pool and transactions.
 *
 * <p>TODO (you), all inside the one transaction of {@link #handle}:
 * <ol>
 *   <li>read the crew member's progress, locked, so a second instance handling the same crew
 *       member (during a rebalance) waits for this one to commit. Their first event has no row
 *       to lock yet: decide how to cover that;</li>
 *   <li>decide, with {@link CrewRosterDecider};</li>
 *   <li>on APPLY: DutyAssigned adds a roster row, DutyUnassigned removes it, and the progress
 *       moves to this version and its created_at;</li>
 *   <li>on anything else: change nothing, return the decision for the listener to report.</li>
 * </ol>
 * Worth deciding on purpose: what a DutyUnassigned for a duty with no roster row means, and
 * which values (enum names or payload codes) go into the kind and role columns.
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

    private final JdbcClient jdbc;
    private final CrewRosterDecider decider = new CrewRosterDecider();

    public CrewRosterUpdater(@Qualifier(VIEW_UPDATER) JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param crewMemberId the record's key
     * @param version      the event's version (header {@code version}, checked to be at least 1)
     * @param occurredAt   when it happened (header {@code occurredAt}); a DutyAssigned's assigned_at
     * @param createdAt    when it was recorded (header {@code createdAt}); saved with the progress
     * @param event        the decoded payload
     * @return what was done, so the listener can report gaps and blocked crew members
     */
    @Transactional(VIEW_UPDATER_TRANSACTIONS)
    public Decision handle(UUID crewMemberId, long version, Instant occurredAt, Instant createdAt,
            CrewMemberEvent event) {
        jdbc.sql(ENSURE_PROGRESS)
                .param("crewMemberId", crewMemberId)
                .update();

        record Progress(long lastApplied, Long blocked) {}

        Progress progress = jdbc.sql(LOCK_PROGRESS)
                .param("crewMemberId", crewMemberId)
                .query((rs, rowNum) -> new Progress(
                        rs.getLong("last_applied_version"),
                        rs.getObject("blocked_version", Long.class)))   // NULL stays null
                .single();

        Decision decisionResult = decider.decide(progress.lastApplied, progress.blocked, version);

        if(decisionResult.equals(Decision.APPLY)){
            switch (event){
                case DutyAssigned assigned -> {
                    jdbc.sql(ADD_DUTY)
                            .param("crewMemberId", crewMemberId)
                            .param("dutyId", assigned.dutyId())
                            .param("kind", assigned.kind().name())
                            .param("role", assigned.role().name())
                            .param("startsAt", assigned.start().atOffset(ZoneOffset.UTC))
                            .param("endsAt", assigned.end().atOffset(ZoneOffset.UTC))
                            .param("assignedAt", occurredAt.atOffset(ZoneOffset.UTC))
                            .update();
                }
                case DutyUnassigned unassigned -> {
                    jdbc.sql(REMOVE_DUTY)
                            .param("crewMemberId", crewMemberId)
                            .param("dutyId", unassigned.dutyId())
                            .update();
                }
            }

            // Moves the bookmark in the same transaction, so a redelivery of this event is
            // recognised as a duplicate.
            jdbc.sql(SAVE_PROGRESS)
                    .param("crewMemberId", crewMemberId)
                    .param("version", version)
                    .param("createdAt", createdAt.atOffset(ZoneOffset.UTC))
                    .update();
        }

        return decisionResult;
    }
}
