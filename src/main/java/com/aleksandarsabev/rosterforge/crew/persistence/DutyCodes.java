package com.aleksandarsabev.rosterforge.crew.persistence;

import java.util.Map;
import java.util.stream.Collectors;

import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;

/**
 * The codes saved for duty kinds and roles, and back. They live here, not in the enums, so
 * renaming a constant can't change saved data. A saved code must never change.
 */
class DutyCodes {

    private static final Map<DutyKind, String> KIND_CODES = Map.of(
            DutyKind.FLIGHT, "FLIGHT",
            DutyKind.TRAINING, "TRAINING");

    private static final Map<DutyRole, String> ROLE_CODES = Map.of(
            DutyRole.CAPTAIN, "CAPTAIN",
            DutyRole.FIRST_OFFICER, "FIRST_OFFICER",
            DutyRole.SENIOR_CABIN_CREW, "SENIOR_CABIN_CREW",
            DutyRole.CABIN_CREW, "CABIN_CREW");

    private static final Map<String, DutyKind> KINDS = inverse(KIND_CODES);
    private static final Map<String, DutyRole> ROLES = inverse(ROLE_CODES);

    private static final String NO_CODE = "No saved code for %s";
    private static final String UNKNOWN_CODE = "Unknown %s code '%s'";

    String code(DutyKind kind) {
        return code(KIND_CODES, kind);
    }

    String code(DutyRole role) {
        return code(ROLE_CODES, role);
    }

    DutyKind kind(String code) {
        return value(KINDS, code, "duty kind");
    }

    DutyRole role(String code) {
        return value(ROLES, code, "duty role");
    }

    // Package-private so a test can check every constant has a unique code.
    static Map<DutyKind, String> kindCodes() {
        return KIND_CODES;
    }

    static Map<DutyRole, String> roleCodes() {
        return ROLE_CODES;
    }

    private static <E> String code(Map<E, String> codes, E value) {
        String code = codes.get(value);
        if (code == null) {
            throw new IllegalStateException(NO_CODE.formatted(value));
        }
        return code;
    }

    private static <E> E value(Map<String, E> values, String code, String what) {
        E value = values.get(code);
        if (value == null) {
            throw new IllegalArgumentException(UNKNOWN_CODE.formatted(what, code));
        }
        return value;
    }

    private static <E> Map<String, E> inverse(Map<E, String> codes) {
        return codes.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));
    }
}
