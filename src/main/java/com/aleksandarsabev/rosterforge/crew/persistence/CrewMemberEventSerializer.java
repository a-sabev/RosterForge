package com.aleksandarsabev.rosterforge.crew.persistence;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.persistence.exception.UnknownEventTypeException;

import tools.jackson.databind.json.JsonMapper;

/**
 * Turns crew events into a type name plus JSON for saving, and back again.
 *
 * <p>The type names live in one table here, not in class names, so renaming a class doesn't
 * break saved events. When reading, that table picks the class, never the JSON itself. Turning
 * an event into its saved payload uses {@link DutyCodes} for kinds and roles. It has its own
 * {@link JsonMapper}, so changing Spring's JSON settings can't change saved events.
 */
public final class CrewMemberEventSerializer {

    /** Every saved type name. You can add entries, but never change or remove one. */
    private static final Map<Class<? extends CrewMemberEvent>, String> TYPE_NAMES = Map.of(
            DutyAssigned.class, "DutyAssigned",
            DutyUnassigned.class, "DutyUnassigned");

    private static final Map<String, Class<? extends CrewMemberEvent>> TYPES = inverse(TYPE_NAMES);

    private static final String UNREGISTERED_TYPE = "No type name registered for %s";
    private static final String NO_CONVERSION = "No conversion for event type %s";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final DutyCodes codes = new DutyCodes();

    static Set<Class<? extends CrewMemberEvent>> registeredTypes() {
        return TYPE_NAMES.keySet();
    }

    public String typeName(CrewMemberEvent event) {
        String name = TYPE_NAMES.get(event.getClass());
        if (name == null) {
            throw new IllegalStateException(UNREGISTERED_TYPE.formatted(event.getClass().getName()));
        }
        return name;
    }

    public String toPayload(CrewMemberEvent event) {
        return mapper.writeValueAsString(toDutyPayload(event));
    }

    /**
     * Rebuilds a saved event from its type name and JSON. The event id is only there to make
     * the error message point at the right row.
     *
     * @throws UnknownEventTypeException if the type name isn't in the table
     */
    public CrewMemberEvent fromStored(long eventId, String eventType, String payload) {
        Class<? extends CrewMemberEvent> type = TYPES.get(eventType);
        if (type == null) {
            throw new UnknownEventTypeException(eventType, eventId);
        }
        return fromDutyPayload(type, mapper.readValue(payload, DutyPayload.class));
    }

    private DutyPayload toDutyPayload(CrewMemberEvent event) {
        return switch (event) {
            case DutyAssigned a -> new DutyPayload(
                    a.dutyId(), codes.code(a.kind()), a.start(), a.end(), codes.code(a.role()));
            case DutyUnassigned u -> new DutyPayload(
                    u.dutyId(), codes.code(u.kind()), u.start(), u.end(), codes.code(u.role()));
        };
    }

    private CrewMemberEvent fromDutyPayload(Class<? extends CrewMemberEvent> type, DutyPayload p) {
        DutyKind kind = codes.kind(p.kind());
        DutyRole role = codes.role(p.role());
        if (type == DutyAssigned.class) {
            return new DutyAssigned(p.dutyId(), kind, p.start(), p.end(), role);
        }
        if (type == DutyUnassigned.class) {
            return new DutyUnassigned(p.dutyId(), kind, p.start(), p.end(), role);
        }
        throw new IllegalStateException(NO_CONVERSION.formatted(type.getName()));
    }

    /** The same table read the other way: from the saved text back to what it stands for. */
    private static <K> Map<String, K> inverse(Map<K, String> table) {
        return table.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));
    }
}
