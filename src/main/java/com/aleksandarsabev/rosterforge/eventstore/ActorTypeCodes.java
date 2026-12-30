package com.aleksandarsabev.rosterforge.eventstore;

import java.util.Map;
import java.util.stream.Collectors;

import com.aleksandarsabev.rosterforge.eventstore.envelope.ActorType;

/** The codes saved for {@link ActorType}. Saved data: never change a code. */
final class ActorTypeCodes {

    static final ActorTypeCodes INSTANCE = new ActorTypeCodes();

    private static final Map<ActorType, String> CODES = Map.of(
            ActorType.USER, "USER",
            ActorType.SYSTEM, "SYSTEM");

    private static final Map<String, ActorType> TYPES = inverse(CODES);

    private static final String NO_CODE = "No saved code for actor type %s";
    private static final String UNKNOWN_CODE = "Unknown actor type code '%s'";

    private ActorTypeCodes() {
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

    /** The same table read the other way: from the saved text back to what it stands for. */
    private static <K> Map<String, K> inverse(Map<K, String> table) {
        return table.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));
    }
}
