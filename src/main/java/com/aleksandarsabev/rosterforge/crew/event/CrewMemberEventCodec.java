package com.aleksandarsabev.rosterforge.crew.event;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import tools.jackson.databind.json.JsonMapper;

/**
 * Converts crew-member events to and from their stored form: an {@code event_type} name plus a
 * JSON payload.
 *
 * <p>The type names are declared here, in one table, and never derived from class names
 * (ADR-0002 §1). When reading, the class is chosen from the {@code event_type} column via this
 * table; the JSON itself never decides which class gets created.
 *
 * <p>It uses its own {@link JsonMapper} rather than Spring's, so changing the application's
 * JSON settings can never change how events are stored.
 */
public final class CrewMemberEventCodec {

    /** Every stored type name. Entries may be added, never changed or removed. */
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

    /** The name stored in {@code event_type} for this event. */
    public String typeName(CrewMemberEvent event) {
        String name = TYPE_NAMES.get(event.getClass());
        if (name == null) {
            throw new IllegalStateException(UNREGISTERED_TYPE.formatted(event.getClass().getName()));
        }
        return name;
    }

    /** The JSON stored in {@code payload} for this event. */
    public String toPayload(CrewMemberEvent event) {
        return mapper.writeValueAsString(event);
    }

    /**
     * Rebuilds a stored event.
     *
     * @param eventId   the row's {@code id}, used only to make errors traceable
     * @param eventType the row's {@code event_type}
     * @param payload   the row's {@code payload}
     * @throws UnknownEventTypeException if no Java type is registered for {@code eventType}
     */
    public CrewMemberEvent fromStored(long eventId, String eventType, String payload) {
        Class<? extends CrewMemberEvent> type = TYPES.get(eventType);
        if (type == null) {
            throw new UnknownEventTypeException(eventType, eventId);
        }
        return mapper.readValue(payload, type);
    }
}
