package com.aleksandarsabev.rosterforge.crew.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The saved JSON of a duty event, exactly as it sits in the payload column. Saved events keep
 * these field names and codes forever, so changing them breaks every event already stored.
 */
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
