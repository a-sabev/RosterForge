package com.aleksandarsabev.rosterforge.eventstore;

import java.util.Objects;

/**
 * Who caused a fact (spec SEC-2, ADR-0002 §4).
 *
 * @param type whether a person or a system component
 * @param id   the user's permanent UUID, or the component's name, e.g. {@code roster-generator}
 * @param role the role a user acted in at that moment; {@code null} for system actors
 */
public record Actor(ActorType type, String id, String role) {

    private static final String USER_WITHOUT_ROLE = "A user actor needs the role they acted in";

    public Actor {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        // Mirrors ck_events_user_has_role, so the mistake surfaces here with a clear message
        // instead of as a database error at append time.
        if (type == ActorType.USER && role == null) {
            throw new IllegalArgumentException(USER_WITHOUT_ROLE);
        }
    }

    public static Actor user(String userId, String role) {
        return new Actor(ActorType.USER, userId, role);
    }

    public static Actor system(String component) {
        return new Actor(ActorType.SYSTEM, component, null);
    }
}
