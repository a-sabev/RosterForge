package com.aleksandarsabev.rosterforge.crew.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A crew member was removed from a duty.
 *
 * <p>Carries the same duty copy as {@link DutyAssigned}, so a replay knows exactly what was
 * removed without looking anything up.
 *
 * <p>JSON field names are declared explicitly: they are stored forever, so renaming a record
 * component must not change them.
 */
public record DutyUnassigned(
        @JsonProperty("dutyId") UUID dutyId,
        @JsonProperty("kind") DutyKind kind,
        @JsonProperty("start") Instant start,
        @JsonProperty("end") Instant end,
        @JsonProperty("role") DutyRole role) implements CrewMemberEvent {

    public DutyUnassigned {
        Objects.requireNonNull(dutyId, "dutyId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(role, "role");
    }
}
