package com.aleksandarsabev.rosterforge.crew.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A crew member was assigned to a duty.
 *
 * <p>Carries a copy of the duty as it was at that moment, not just a link to it, so the fact
 * means the same thing forever even if the duty changes later (ADR-0002 §4).
 *
 * <p>JSON field names are declared explicitly: they are stored forever, so renaming a record
 * component must not change them.
 */
public record DutyAssigned(
        @JsonProperty("dutyId") UUID dutyId,
        @JsonProperty("kind") DutyKind kind,
        @JsonProperty("start") Instant start,
        @JsonProperty("end") Instant end,
        @JsonProperty("role") DutyRole role) implements CrewMemberEvent {

    public DutyAssigned {
        Objects.requireNonNull(dutyId, "dutyId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(role, "role");
    }
}
