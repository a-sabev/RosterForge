package com.aleksandarsabev.rosterforge.crew.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A crew member was put on a duty.
 *
 * <p>It keeps a copy of the duty as it was at that moment, so the event still means the same
 * thing if the duty is changed later.
 */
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
