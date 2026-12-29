package com.aleksandarsabev.rosterforge.crew.view;

import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.APPLY;
import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.REPORT_BLOCKED;
import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.REPORT_GAP;
import static com.aleksandarsabev.rosterforge.crew.view.CrewRosterDecider.Decision.SKIP_DUPLICATE;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** ADR-0003 §5 and TICKET-022: what the crew roster view updater does with one event. */
class CrewRosterDeciderTests {

    private static final Long NOT_BLOCKED = null;

    private final CrewRosterDecider decider = new CrewRosterDecider();

    @Nested
    class ACrewMemberNeverSeenBefore {

        @Test
        void appliesTheirFirstEvent() {
            assertThat(decider.decide(0, NOT_BLOCKED, 1)).isEqualTo(APPLY);
        }

        /** Their v1 was lost or is still in flight: applying v2 would build on a missing duty. */
        @Test
        void reportsAGapWhenTheFirstEventSeenIsNotVersionOne() {
            assertThat(decider.decide(0, NOT_BLOCKED, 2)).isEqualTo(REPORT_GAP);
        }
    }

    @Nested
    class ACrewMemberWithAppliedEvents {

        @Test
        void appliesTheNextVersion() {
            assertThat(decider.decide(4, NOT_BLOCKED, 5)).isEqualTo(APPLY);
        }

        /** Redelivered after a crash between the database commit and the offset commit. */
        @Test
        void skipsTheLastAppliedVersionDeliveredAgain() {
            assertThat(decider.decide(4, NOT_BLOCKED, 4)).isEqualTo(SKIP_DUPLICATE);
        }

        /**
         * The case "insert if missing" gets wrong: v1 assigned a duty, v2 removed it, and a
         * redelivered v1 must not bring it back.
         */
        @Test
        void skipsAnOlderVersionDeliveredAgain() {
            assertThat(decider.decide(4, NOT_BLOCKED, 1)).isEqualTo(SKIP_DUPLICATE);
        }

        @Test
        void reportsAGapWhenAVersionIsMissing() {
            assertThat(decider.decide(4, NOT_BLOCKED, 6)).isEqualTo(REPORT_GAP);
        }

        @Test
        void reportsAGapHoweverFarAheadTheVersionIs() {
            assertThat(decider.decide(4, NOT_BLOCKED, 1_000)).isEqualTo(REPORT_GAP);
        }
    }

    @Nested
    class ABlockedCrewMember {

        /** The event that blocked them, redelivered: still not applied. */
        @Test
        void doesNotApplyTheVersionTheyAreBlockedAt() {
            assertThat(decider.decide(4, 5L, 5)).isEqualTo(REPORT_BLOCKED);
        }

        /** Would be APPLY if they weren't blocked: the block must win. */
        @Test
        void doesNotApplyTheirLaterEvents() {
            assertThat(decider.decide(4, 5L, 6)).isEqualTo(REPORT_BLOCKED);
        }

        @Test
        void doesNotApplyAnythingWhenTheirFirstEventFailed() {
            assertThat(decider.decide(0, 1L, 1)).isEqualTo(REPORT_BLOCKED);
            assertThat(decider.decide(0, 1L, 2)).isEqualTo(REPORT_BLOCKED);
        }

        /**
         * Events applied before the block are duplicates, not blocked events: they are skipped
         * quietly, so a redelivery doesn't log "blocked" for events that were applied long ago.
         */
        @Test
        void skipsAnOldDuplicateQuietly() {
            assertThat(decider.decide(4, 5L, 3)).isEqualTo(SKIP_DUPLICATE);
            assertThat(decider.decide(4, 5L, 4)).isEqualTo(SKIP_DUPLICATE);
        }
    }
}
