package com.aleksandarsabev.rosterforge.crew.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.query.CrewRoster.AsOf;
import com.aleksandarsabev.rosterforge.crew.query.CrewRoster.Blocked;
import com.aleksandarsabev.rosterforge.crew.query.CrewRoster.Duty;

/**
 * TICKET-025 against real Postgres. The view is filled directly, as the superuser, so each
 * state can be set up exactly; the query runs on the reader pool, which cannot read events.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CrewRosterQueryTests {

    // Tuesday 2026-12-15, as a [from, to) period.
    static final Instant TUESDAY = Instant.parse("2026-12-15T00:00:00Z");
    static final Instant WEDNESDAY = Instant.parse("2026-12-16T00:00:00Z");
    static final Instant ASSIGNED_AT = Instant.parse("2026-12-01T05:00:00Z");
    static final Instant RECORDED_AT = Instant.parse("2026-12-01T05:00:02Z");
    static final Instant BLOCKED_AT = Instant.parse("2026-12-02T08:00:00Z");

    @Autowired
    CrewRosterQuery query;

    /** The main pool (superuser), for filling the view. */
    @Autowired
    JdbcClient jdbc;

    final UUID crew = UUID.randomUUID();

    @Nested
    class Duties {

        @Test
        void theDutiesInThePeriodComeBackEarliestFirstWithTheirValues() {
            UUID late = duty(crew, "2026-12-15T14:00:00Z", "2026-12-15T18:00:00Z", "TRAINING", "FIRST_OFFICER");
            UUID early = duty(crew, "2026-12-15T06:00:00Z", "2026-12-15T09:30:00Z", "FLIGHT", "CAPTAIN");
            progress(crew, 2);

            CrewRoster roster = query.roster(crew, TUESDAY, WEDNESDAY);

            assertThat(roster.crewMemberId()).isEqualTo(crew);
            assertThat(roster.duties()).containsExactly(
                    new Duty(early, DutyKind.FLIGHT, DutyRole.CAPTAIN,
                            Instant.parse("2026-12-15T06:00:00Z"), Instant.parse("2026-12-15T09:30:00Z"), ASSIGNED_AT),
                    new Duty(late, DutyKind.TRAINING, DutyRole.FIRST_OFFICER,
                            Instant.parse("2026-12-15T14:00:00Z"), Instant.parse("2026-12-15T18:00:00Z"), ASSIGNED_AT));
            assertThat(roster.asOf()).contains(new AsOf(2, RECORDED_AT));
            assertThat(roster.blocked()).isEmpty();
        }

        @Test
        void aDutySpillingIntoThePeriodCounts() {
            UUID overnight = duty(crew, "2026-12-14T23:00:00Z", "2026-12-15T03:00:00Z", "FLIGHT", "CAPTAIN");
            progress(crew, 1);

            assertThat(query.roster(crew, TUESDAY, WEDNESDAY).duties())
                    .extracting(Duty::dutyId).containsExactly(overnight);
        }

        /** [from, to): back-to-back periods never both hold the same duty. */
        @Test
        void aDutyOnlyTouchingAnEdgeDoesNotCount() {
            duty(crew, "2026-12-14T20:00:00Z", "2026-12-15T00:00:00Z", "FLIGHT", "CAPTAIN");   // ends at from
            duty(crew, "2026-12-16T00:00:00Z", "2026-12-16T04:00:00Z", "FLIGHT", "CAPTAIN");   // starts at to
            progress(crew, 2);

            assertThat(query.roster(crew, TUESDAY, WEDNESDAY).duties()).isEmpty();
        }

        @Test
        void anotherCrewMembersDutiesAreNotIncluded() {
            UUID other = UUID.randomUUID();
            duty(other, "2026-12-15T06:00:00Z", "2026-12-15T09:30:00Z", "FLIGHT", "CAPTAIN");
            progress(other, 1);

            assertThat(query.roster(crew, TUESDAY, WEDNESDAY).duties()).isEmpty();
        }

        @Test
        void theDutiesCannotBeChangedByTheCaller() {
            duty(crew, "2026-12-15T06:00:00Z", "2026-12-15T09:30:00Z", "FLIGHT", "CAPTAIN");
            progress(crew, 1);

            CrewRoster roster = query.roster(crew, TUESDAY, WEDNESDAY);

            assertThatThrownBy(() -> roster.duties().clear()).isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Nested
    class HowCurrent {

        @Test
        void nothingRecordedGivesAnEmptyRosterWithoutAsOf() {
            CrewRoster roster = query.roster(crew, TUESDAY, WEDNESDAY);

            assertThat(roster.duties()).isEmpty();
            assertThat(roster.asOf()).isEmpty();
            assertThat(roster.blocked()).isEmpty();
        }

        @Test
        void allDutiesRemovedGivesAnEmptyRosterWithAsOf() {
            progress(crew, 2);

            CrewRoster roster = query.roster(crew, TUESDAY, WEDNESDAY);

            assertThat(roster.duties()).isEmpty();
            assertThat(roster.asOf()).contains(new AsOf(2, RECORDED_AT));
        }

        @Test
        void aBlockedCrewMemberShowsTheBlockNextToTheirDuties() {
            duty(crew, "2026-12-15T06:00:00Z", "2026-12-15T09:30:00Z", "FLIGHT", "CAPTAIN");
            blockedProgress(crew, 7, 8);

            CrewRoster roster = query.roster(crew, TUESDAY, WEDNESDAY);

            assertThat(roster.duties()).hasSize(1);
            assertThat(roster.asOf()).contains(new AsOf(7, RECORDED_AT));
            assertThat(roster.blocked()).contains(new Blocked(8, BLOCKED_AT));
        }

        /** The progress row exists at version 0, which is not an answer "as of" anything. */
        @Test
        void aCrewMemberBlockedOnTheirFirstEventHasABlockButNoAsOf() {
            blockedProgress(crew, 0, 1);

            CrewRoster roster = query.roster(crew, TUESDAY, WEDNESDAY);

            assertThat(roster.asOf()).isEmpty();
            assertThat(roster.blocked()).contains(new Blocked(1, BLOCKED_AT));
        }
    }

    @Nested
    class Period {

        @Test
        void aPeriodEndingBeforeItStartsIsRefused() {
            assertThatThrownBy(() -> query.roster(crew, WEDNESDAY, TUESDAY))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void anEmptyPeriodIsRefused() {
            assertThatThrownBy(() -> query.roster(crew, TUESDAY, TUESDAY))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    private UUID duty(UUID crewMemberId, String startsAt, String endsAt, String kind, String role) {
        UUID dutyId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO read_model.crew_roster
                    (crew_member_id, duty_id, kind, role, starts_at, ends_at, assigned_at)
                VALUES (:crew, :duty, :kind, :role, :startsAt, :endsAt, :assignedAt)
                """)
                .param("crew", crewMemberId)
                .param("duty", dutyId)
                .param("kind", kind)
                .param("role", role)
                .param("startsAt", Instant.parse(startsAt).atOffset(ZoneOffset.UTC))
                .param("endsAt", Instant.parse(endsAt).atOffset(ZoneOffset.UTC))
                .param("assignedAt", ASSIGNED_AT.atOffset(ZoneOffset.UTC))
                .update();
        return dutyId;
    }

    private void progress(UUID crewMemberId, long version) {
        jdbc.sql("""
                INSERT INTO read_model.crew_roster_progress (crew_member_id, last_applied_version, last_applied_created_at)
                VALUES (:crew, :version, :recordedAt)
                """)
                .param("crew", crewMemberId)
                .param("version", version)
                .param("recordedAt", RECORDED_AT.atOffset(ZoneOffset.UTC))
                .update();
    }

    /** Version 0 means nothing applied, so no recorded time either (V8's check). */
    private void blockedProgress(UUID crewMemberId, long lastApplied, long blockedVersion) {
        jdbc.sql("""
                INSERT INTO read_model.crew_roster_progress
                    (crew_member_id, last_applied_version, last_applied_created_at,
                     blocked_version, blocked_at, blocked_reason)
                VALUES (:crew, :version, :recordedAt, :blockedVersion, :blockedAt, 'test block')
                """)
                .param("crew", crewMemberId)
                .param("version", lastApplied)
                .param("recordedAt", lastApplied == 0 ? null : RECORDED_AT.atOffset(ZoneOffset.UTC))
                .param("blockedVersion", blockedVersion)
                .param("blockedAt", BLOCKED_AT.atOffset(ZoneOffset.UTC))
                .update();
    }
}
