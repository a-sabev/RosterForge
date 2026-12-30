package com.aleksandarsabev.rosterforge.crew.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

/** A duty event's saved JSON. Saved data: never rename a field. */
record DutyPayload(
        @JsonProperty("dutyId") UUID dutyId,
        @JsonProperty("kind") String kind,
        @JsonProperty("start") Instant start,
        @JsonProperty("end") Instant end,
        @JsonProperty("role") String role) {

    DutyPayload {
        Objects.requireNonNull(dutyId, "dutyId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        Objects.requireNonNull(role, "role");
    }
}
