package com.aleksandarsabev.rosterforge.crew.query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;

/**
 * A crew member's duties as the crew roster view holds them, and how current that is (ADR-0004 §3).
 * No asOf: the view has recorded nothing for this crew member yet.
 * Blocked: the view is stuck before that version and will not catch up by itself.
 */
public record CrewRoster(UUID crewMemberId, List<Duty> duties, Optional<AsOf> asOf, Optional<Blocked> blocked) {

    public CrewRoster {
        duties = List.copyOf(duties);   // read-only: callers can't change the answer
    }

    /** One held duty: a row of read_model.crew_roster. */
    public record Duty(UUID dutyId, DutyKind kind, DutyRole role, Instant startsAt, Instant endsAt, Instant assignedAt) {
    }

    /** Everything recorded for this crew member up to this version, recorded at this time. */
    public record AsOf(long version, Instant recordedAt) {
    }

    /** The event that could not be applied, and when; the reason stays in the view for investigators. */
    public record Blocked(long version, Instant blockedAt) {
    }
}
