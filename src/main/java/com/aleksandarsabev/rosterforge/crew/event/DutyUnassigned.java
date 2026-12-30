package com.aleksandarsabev.rosterforge.crew.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A crew member was taken off a duty; carries the same copy of the duty as {@link DutyAssigned}. */
public record DutyUnassigned(UUID dutyId, DutyKind kind, Instant start, Instant end, DutyRole role)
        implements CrewMemberEvent {

    public DutyUnassigned {
        Objects.requireNonNull(dutyId, "dutyId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(role, "role");
    }
}
