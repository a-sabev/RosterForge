package com.aleksandarsabev.rosterforge.crew.event;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * The role a crew member is assigned to on a duty.
 *
 * <p>Each value is stored by its {@code code}, never by the constant's name, so a constant can
 * be renamed without changing stored events. A stored code must never change or be reused.
 */
public enum DutyRole {

    CAPTAIN("CAPTAIN"),
    FIRST_OFFICER("FIRST_OFFICER"),
    SENIOR_CABIN_CREW("SENIOR_CABIN_CREW"),
    CABIN_CREW("CABIN_CREW");

    private static final String UNKNOWN_CODE = "Unknown duty role code '%s'";

    private final String code;

    DutyRole(String code) {
        this.code = code;
    }

    @JsonValue
    public String code() {
        return code;
    }

    @JsonCreator
    public static DutyRole fromCode(String code) {
        for (DutyRole role : values()) {
            if (role.code.equals(code)) {
                return role;
            }
        }
        throw new IllegalArgumentException(UNKNOWN_CODE.formatted(code));
    }
}
