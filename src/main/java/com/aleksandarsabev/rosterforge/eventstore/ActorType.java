package com.aleksandarsabev.rosterforge.eventstore;

/**
 * Whether a person or a system component caused a fact. Stored by {@code code}, never by the
 * constant's name; the codes must match {@code ck_events_actor_type} (V2 migration).
 */
public enum ActorType {

    USER("USER"),
    SYSTEM("SYSTEM");

    private final String code;

    ActorType(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
