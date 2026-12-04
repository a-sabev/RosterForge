package com.aleksandarsabev.rosterforge.crew.persistence;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.persistence.exception.UnknownEventTypeException;

import tools.jackson.databind.json.JsonMapper;

/**
 * Turns crew events into a type name plus JSON for saving, and back again.
 *
 * <p>The type names live in one table here, not in class names, so renaming a class doesn't
 * break saved events. When reading, that table picks the class, never the JSON itself. Turning
 * an event into its saved payload is {@link CrewMemberEventMapper}'s job. It has its own
 * {@link JsonMapper}, so changing Spring's JSON settings can't change saved events.
 */
public final class CrewMemberEventCodec {

    /** Every saved type name. You can add entries, but never change or remove one. */
    private static final Map<Class<? extends CrewMemberEvent>, String> TYPE_NAMES = Map.of(
            DutyAssigned.class, "DutyAssigned",
            DutyUnassigned.class, "DutyUnassigned");

    private static final Map<String, Class<? extends CrewMemberEvent>> TYPES = TYPE_NAMES.entrySet()
            .stream()
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));

    private static final String UNREGISTERED_TYPE = "No type name registered for %s";

    private final JsonMapper mapper = JsonMapper.builder().build();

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
        return mapper.writeValueAsString(CrewMemberEventMapper.INSTANCE.toPayload(event));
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
        return CrewMemberEventMapper.INSTANCE.toEvent(type, mapper.readValue(payload, DutyPayload.class));
    }
}
