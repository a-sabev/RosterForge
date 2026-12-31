package com.aleksandarsabev.rosterforge.crew.query;

import static com.aleksandarsabev.rosterforge.config.ReaderDatabaseConfiguration.READER;
import static com.aleksandarsabev.rosterforge.config.ReaderDatabaseConfiguration.READER_TRANSACTIONS;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.aleksandarsabev.rosterforge.crew.event.DutyCodes;
import com.aleksandarsabev.rosterforge.crew.query.CrewRoster.AsOf;
import com.aleksandarsabev.rosterforge.crew.query.CrewRoster.Blocked;
import com.aleksandarsabev.rosterforge.crew.query.CrewRoster.Duty;

/** Answers a crew member's roster from the crew roster view only (TICKET-025). */
@Component
public class CrewRosterQuery {

    private static final String FROM_AFTER_TO_ERROR_MESSAGE = "from must be before to: \" + from + \" / \" + to";

    // Overlap with [from, to): starts before the period ends and ends after it starts.
    // Uses ix_crew_roster_period (crew_member_id, starts_at, ends_at).
    private static final String DUTIES = """
            SELECT duty_id, kind, role, starts_at, ends_at, assigned_at
            FROM read_model.crew_roster
            WHERE crew_member_id = :crewMemberId
              AND starts_at < :to
              AND ends_at > :from
            ORDER BY starts_at, duty_id
            """;

    // At most one row; none when the view has recorded nothing for this crew member.
    private static final String PROGRESS = """
            SELECT last_applied_version, last_applied_created_at, blocked_version, blocked_at
            FROM read_model.crew_roster_progress
            WHERE crew_member_id = :crewMemberId
            """;

    private final JdbcClient jdbc;
    private final DutyCodes codes = new DutyCodes();

    public CrewRosterQuery(@Qualifier(READER) JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The duties overlapping [from, to): a duty that spills into the period counts.
     * One snapshot for both reads: at READ COMMITTED each statement would see a newer view.
     */
    @Transactional(transactionManager = READER_TRANSACTIONS, isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public CrewRoster roster(UUID crewMemberId, Instant from, Instant to) {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException(FROM_AFTER_TO_ERROR_MESSAGE);
        }

        List<Duty> duties = duties(crewMemberId, from, to);
        Optional<Progress> progressOpt = progress(crewMemberId);
        Optional<AsOf> asOf = progressOpt
                .filter(progress -> progress.lastApplied() > 0)          // a row at v0 means nothing applied yet
                .map(progress -> new AsOf(progress.lastApplied(), progress.lastAppliedCreatedAt()));
        Optional<Blocked> blocked = progressOpt
                .filter(progress -> progress.blockedVersion() != null)
                .map(progress -> new Blocked(progress.blockedVersion(), progress.blockedAt()));

        return new CrewRoster(
                crewMemberId,
                duties,
                asOf,
                blocked
        );
    }

    /** The duties overlapping [from, to), earliest first. */
    private List<Duty> duties(UUID crewMemberId, Instant from, Instant to) {
        return jdbc.sql(DUTIES)
                .param("crewMemberId", crewMemberId)
                .param("from", utc(from))
                .param("to", utc(to))
                .query((rs, row) -> new Duty(
                        rs.getObject("duty_id", UUID.class),
                        codes.kind(rs.getString("kind")),
                        codes.role(rs.getString("role")),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("ends_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("assigned_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** The crew member's progress row as stored; empty when there is none. */
    private Optional<Progress> progress(UUID crewMemberId) {
        return jdbc.sql(PROGRESS)
                .param("crewMemberId", crewMemberId)
                .query((rs, row) -> new Progress(
                        rs.getLong("last_applied_version"),
                        instantOrNull(rs.getObject("last_applied_created_at", OffsetDateTime.class)),
                        rs.getObject("blocked_version", Long.class),   // NULL stays null
                        instantOrNull(rs.getObject("blocked_at", OffsetDateTime.class))))
                .optional();
    }

    /** One progress row as stored: version 0 and null times when nothing is applied or blocked. */
    private record Progress(long lastApplied, Instant lastAppliedCreatedAt, Long blockedVersion, Instant blockedAt) {
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instantOrNull(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}
