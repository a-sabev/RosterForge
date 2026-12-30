package com.aleksandarsabev.rosterforge.crew.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A crew member was put on a duty; carries a copy of the duty as it was then. */
public record DutyAssigned(UUID dutyId, DutyKind kind, Instant start, Instant end, DutyRole role)
        implements CrewMemberEvent {

    public DutyAssigned {
        Objects.requireNonNull(dutyId, "dutyId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(role, "role");
    }
}
