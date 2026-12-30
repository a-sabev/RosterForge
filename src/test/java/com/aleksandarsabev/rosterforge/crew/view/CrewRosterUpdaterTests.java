package com.aleksandarsabev.rosterforge.crew.view;

import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.APPLY;
import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.REPORT_BLOCKED;
import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.SKIP_DUPLICATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.aleksandarsabev.rosterforge.TestcontainersConfiguration;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision;
import com.aleksandarsabev.rosterforge.crew.view.exception.GapNotFillableException;

/**
 * TICKET-022 against real Postgres, logged in as the view updater role. Each test checks the
 * view's contents (no duplicated effects), not only that nothing threw.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CrewRosterUpdaterTests {

    static final Instant START = Instant.parse("2026-12-10T06:00:00Z");
    static final Instant END = Instant.parse("2026-12-10T09:30:00Z");
    static final Instant OCCURRED_AT = Instant.parse("2026-12-01T05:00:00Z");
    static final Instant CREATED_AT = Instant.parse("2026-12-01T07:30:00Z");

    @Autowired
    CrewRosterUpdater updater;

    /** The main pool, for inspecting the view. */
    @Autowired
    JdbcClient jdbc;

    final UUID crew = UUID.randomUUID();
    final UUID duty = UUID.randomUUID();

    @Test
    void anAssignedDutyAppearsWithTheEventsValues() {
        assertThat(handle(1, assigned(duty))).isEqualTo(APPLY);

        assertThat(roster()).singleElement().satisfies(row -> {
            assertThat(row.get("duty_id")).isEqualTo(duty);
            assertThat(row.get("kind")).isEqualTo("FLIGHT");
            assertThat(row.get("role")).isEqualTo("CAPTAIN");
            assertThat(instant(row.get("starts_at"))).isEqualTo(START);
            assertThat(instant(row.get("ends_at"))).isEqualTo(END);
            assertThat(instant(row.get("assigned_at"))).isEqualTo(OCCURRED_AT);
        });
        assertThat(progress()).containsEntry("last_applied_version", 1L);
        assertThat(instant(progress().get("last_applied_created_at"))).isEqualTo(CREATED_AT);
    }

    @Test
    void anUnassignedDutyDisappears() {
        handle(1, assigned(duty));

        assertThat(handle(2, unassigned(duty))).isEqualTo(APPLY);

        assertThat(roster()).isEmpty();
        assertThat(progress()).containsEntry("last_applied_version", 2L);
    }

    @Test
    void aRedeliveredEventChangesNothing() {
        handle(1, assigned(duty));

        assertThat(handle(1, assigned(duty))).isEqualTo(SKIP_DUPLICATE);

        assertThat(roster()).hasSize(1);
        assertThat(progress()).containsEntry("last_applied_version", 1L);
    }

    /** The case "insert if missing" gets wrong. */
    @Test
    void aRedeliveredAssignmentDoesNotBringBackAnUnassignedDuty() {
        handle(1, assigned(duty));
        handle(2, unassigned(duty));

        assertThat(handle(1, assigned(duty))).isEqualTo(SKIP_DUPLICATE);

        assertThat(roster()).isEmpty();
        assertThat(progress()).containsEntry("last_applied_version", 2L);
    }

    /** Nothing in the event store for this crew member, so the gap can't be filled (more in CrewRosterGapFillTests). */
    @Test
    void aGapTheEventStoreCannotFillAppliesNothing() {
        handle(1, assigned(duty));

        assertThatThrownBy(() -> handle(3, assigned(UUID.randomUUID())))
                .isInstanceOf(GapNotFillableException.class);

        assertThat(roster()).extracting(row -> row.get("duty_id")).containsExactly(duty);
        assertThat(progress()).containsEntry("last_applied_version", 1L);
    }

    @Test
    void aBlockedCrewMembersEventsAreNotApplied() {
        handle(1, assigned(duty));
        jdbc.sql("""
                UPDATE read_model.crew_roster_progress
                SET blocked_version = 2, blocked_at = now(), blocked_reason = 'test'
                WHERE crew_member_id = :crew
                """).param("crew", crew).update();

        assertThat(handle(2, unassigned(duty))).isEqualTo(REPORT_BLOCKED);

        assertThat(roster()).hasSize(1);
        assertThat(progress()).containsEntry("last_applied_version", 1L);
    }

    @Test
    void otherCrewMembersAreNotAffected() {
        UUID other = UUID.randomUUID();
        handle(1, assigned(duty));

        assertThat(updater.handle(other, 1, OCCURRED_AT, CREATED_AT, assigned(UUID.randomUUID()))).isEqualTo(APPLY);

        assertThat(roster()).hasSize(1);
    }

    /**
     * Two instances handling the same first event at once (a rebalance): one applies it, the
     * other waits on the progress row, then sees it applied.
     */
    @Test
    void theSameEventHandledTwiceAtOnceIsAppliedOnce() throws Exception {
        DutyAssigned event = assigned(duty);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Decision> attempt = () -> {
            start.await();
            return handle(1, event);
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Decision> first = pool.submit(attempt);
            Future<Decision> second = pool.submit(attempt);
            start.countDown();

            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(APPLY, SKIP_DUPLICATE);
        } finally {
            pool.shutdown();
        }
        assertThat(roster()).hasSize(1);
        assertThat(progress()).containsEntry("last_applied_version", 1L);
    }

    /**
     * The duty row is written first, then saving the progress fails (no createdAt): the
     * duty row must go too, so the view never holds an effect its progress doesn't record.
     */
    @Test
    void aFailureAfterTheViewChangeRollsBackBoth() {
        assertThatThrownBy(() -> updater.handle(crew, 1, OCCURRED_AT, null, assigned(duty)))
                .isInstanceOf(NullPointerException.class);

        assertThat(roster()).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crew).query(Long.class).single())
                .as("even the new progress row is rolled back").isZero();

        // Delivered again with its real values, the event is applied normally.
        assertThat(handle(1, assigned(duty))).isEqualTo(APPLY);
        assertThat(roster()).hasSize(1);
    }

    // --- helpers ---------------------------------------------------------------------------

    private Decision handle(long version, com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent event) {
        return updater.handle(crew, version, OCCURRED_AT, CREATED_AT, event);
    }

    private static DutyAssigned assigned(UUID dutyId) {
        return new DutyAssigned(dutyId, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);
    }

    private static DutyUnassigned unassigned(UUID dutyId) {
        return new DutyUnassigned(dutyId, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);
    }

    private List<Map<String, Object>> roster() {
        return jdbc.sql("SELECT * FROM read_model.crew_roster WHERE crew_member_id = :crew")
                .param("crew", crew).query().listOfRows();
    }

    private Map<String, Object> progress() {
        return jdbc.sql("SELECT * FROM read_model.crew_roster_progress WHERE crew_member_id = :crew")
                .param("crew", crew).query().singleRow();
    }

    private static Instant instant(Object timestamp) {
        return timestamp instanceof OffsetDateTime odt ? odt.toInstant()
                : ((java.sql.Timestamp) timestamp).toInstant();
    }
}
