package com.aleksandarsabev.rosterforge.crew.event;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * What kind of duty a crew member is assigned to.
 *
 * <p>Each value is stored by its {@code code}, never by the constant's name, so a constant can
 * be renamed without changing stored events. A stored code must never change or be reused.
 */
public enum DutyKind {

    FLIGHT("FLIGHT"),
    TRAINING("TRAINING");

    private static final String UNKNOWN_CODE = "Unknown duty kind code '%s'";

    private final String code;

    DutyKind(String code) {
        this.code = code;
    }

    @JsonValue
    public String code() {
        return code;
    }

    @JsonCreator
    public static DutyKind fromCode(String code) {
        for (DutyKind kind : values()) {
            if (kind.code.equals(code)) {
                return kind;
            }
        }
        throw new IllegalArgumentException(UNKNOWN_CODE.formatted(code));
    }
}
