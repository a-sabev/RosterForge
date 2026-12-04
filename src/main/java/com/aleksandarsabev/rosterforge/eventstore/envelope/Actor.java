package com.aleksandarsabev.rosterforge.eventstore.envelope;

import java.util.Objects;

/**
 * Who caused an event: a user acting in a role, or a system component.
 *
 * @param id   the user's id, or the component's name such as {@code roster-generator}
 * @param role the user's role at that moment; empty for a system actor
 */
public record Actor(ActorType type, String id, String role) {

    private static final String USER_WITHOUT_ROLE = "A user actor needs the role they acted in";

    public Actor {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        // The database checks this too; failing here gives a clearer error, earlier.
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
