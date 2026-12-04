package com.aleksandarsabev.rosterforge.crew.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A crew member was taken off a duty.
 *
 * <p>Carries the same copy of the duty as {@link DutyAssigned}, so a replay knows what was
 * removed without looking it up.
 */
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
