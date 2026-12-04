package com.aleksandarsabev.rosterforge.eventstore;

import java.util.Map;
import java.util.stream.Collectors;

import com.aleksandarsabev.rosterforge.eventstore.envelope.ActorType;

/**
 * Translates {@link ActorType} to the code saved in the actor_type column, and back. The codes
 * must match the database check on that column, and a saved code must never change.
 */
final class ActorTypeMapper {

    static final ActorTypeMapper INSTANCE = new ActorTypeMapper();

    private static final Map<ActorType, String> CODES = Map.of(
            ActorType.USER, "USER",
            ActorType.SYSTEM, "SYSTEM");

    private static final Map<String, ActorType> TYPES = CODES.entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));

    private static final String NO_CODE = "No saved code for actor type %s";
    private static final String UNKNOWN_CODE = "Unknown actor type code '%s'";

    private ActorTypeMapper() {
    }

    String toCode(ActorType type) {
        String code = CODES.get(type);
        if (code == null) {
            throw new IllegalStateException(NO_CODE.formatted(type));
        }
        return code;
    }

    ActorType fromCode(String code) {
        ActorType type = TYPES.get(code);
        if (type == null) {
            throw new IllegalArgumentException(UNKNOWN_CODE.formatted(code));
        }
        return type;
    }
}
