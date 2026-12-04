package com.aleksandarsabev.rosterforge.crew.persistence;

import java.util.Map;
import java.util.stream.Collectors;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;

/**
 * Translates crew events to the payload that gets saved, and back. The saved codes for duty
 * kinds and roles live here, not in the enums, so renaming a constant can't change saved data.
 * A saved code must never change.
 */
final class CrewMemberEventMapper {

    static final CrewMemberEventMapper INSTANCE = new CrewMemberEventMapper();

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
    private static final String NO_MAPPING = "No mapping for event type %s";

    private CrewMemberEventMapper() {
    }

    DutyPayload toPayload(CrewMemberEvent event) {
        return switch (event) {
            case DutyAssigned a -> new DutyPayload(
                    a.dutyId(), code(KIND_CODES, a.kind()), a.start(), a.end(), code(ROLE_CODES, a.role()));
            case DutyUnassigned u -> new DutyPayload(
                    u.dutyId(), code(KIND_CODES, u.kind()), u.start(), u.end(), code(ROLE_CODES, u.role()));
        };
    }

    CrewMemberEvent toEvent(Class<? extends CrewMemberEvent> type, DutyPayload p) {
        DutyKind kind = value(KINDS, p.kind(), "duty kind");
        DutyRole role = value(ROLES, p.role(), "duty role");
        if (type == DutyAssigned.class) {
            return new DutyAssigned(p.dutyId(), kind, p.start(), p.end(), role);
        }
        if (type == DutyUnassigned.class) {
            return new DutyUnassigned(p.dutyId(), kind, p.start(), p.end(), role);
        }
        throw new IllegalStateException(NO_MAPPING.formatted(type.getName()));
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
