package com.aleksandarsabev.rosterforge.crew.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.aleksandarsabev.rosterforge.crew.event.CrewMemberEvent;
import com.aleksandarsabev.rosterforge.crew.event.DutyAssigned;
import com.aleksandarsabev.rosterforge.crew.event.DutyKind;
import com.aleksandarsabev.rosterforge.crew.event.DutyRole;
import com.aleksandarsabev.rosterforge.crew.event.DutyUnassigned;
import com.aleksandarsabev.rosterforge.crew.persistence.exception.UnknownEventTypeException;

import tools.jackson.core.JacksonException;

class CrewMemberEventSerializerTests {

    static final UUID DUTY = UUID.fromString("7d1e4c2a-0000-4000-8000-000000000001");
    static final Instant START = Instant.parse("2026-12-10T04:00:00Z");
    static final Instant END = Instant.parse("2026-12-10T09:30:00Z");

    final CrewMemberEventSerializer serializer = new CrewMemberEventSerializer();

    @Test
    void dutyAssignedSurvivesARoundTrip() {
        CrewMemberEvent event = new DutyAssigned(DUTY, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN);

        assertThat(roundTrip(event)).isEqualTo(event);
    }

    @Test
    void dutyUnassignedSurvivesARoundTrip() {
        CrewMemberEvent event = new DutyUnassigned(DUTY, DutyKind.TRAINING, START, END, DutyRole.CABIN_CREW);

        assertThat(roundTrip(event)).isEqualTo(event);
    }

    @Test
    void storesTheDeclaredTypeNames() {
        assertThat(serializer.typeName(new DutyAssigned(DUTY, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN)))
                .isEqualTo("DutyAssigned");
        assertThat(serializer.typeName(new DutyUnassigned(DUTY, DutyKind.FLIGHT, START, END, DutyRole.CAPTAIN)))
                .isEqualTo("DutyUnassigned");
    }

    /** Pins the stored JSON shape: if this test fails, already stored events would no longer read. */
    @Test
    void readsTheStoredPayloadShape() {
        String stored = """
                {"dutyId":"7d1e4c2a-0000-4000-8000-000000000001","kind":"FLIGHT",
                 "start":"2026-12-10T04:00:00Z","end":"2026-12-10T09:30:00Z","role":"FIRST_OFFICER"}
                """;

        assertThat(serializer.fromStored(1, "DutyAssigned", stored))
                .isEqualTo(new DutyAssigned(DUTY, DutyKind.FLIGHT, START, END, DutyRole.FIRST_OFFICER));
    }

    /** Fails as soon as an event type is added to the sealed interface but not to the serializer. */
    @Test
    void everyEventTypeIsRegistered() {
        assertThat(CrewMemberEventSerializer.registeredTypes())
                .<Class<?>>map(type -> type)
                .containsExactlyInAnyOrder(CrewMemberEvent.class.getPermittedSubclasses());
    }

    @Test
    void anUnknownTypeFailsLoudly() {
        assertThatThrownBy(() -> serializer.fromStored(4182, "DutyMoved", "{}"))
                .isInstanceOf(UnknownEventTypeException.class)
                .hasMessageContaining("'DutyMoved'")
                .hasMessageContaining("event id 4182");
    }

    @Test
    void anEventCannotBeCreatedWithAMissingField() {
        assertThatThrownBy(() -> new DutyAssigned(DUTY, DutyKind.FLIGHT, START, END, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("role");
    }

    @Test
    void aStoredPayloadWithAMissingFieldDoesNotRead() {
        String withoutRole = """
                {"dutyId":"7d1e4c2a-0000-4000-8000-000000000001","kind":"FLIGHT",
                 "start":"2026-12-10T04:00:00Z","end":"2026-12-10T09:30:00Z"}
                """;

        assertThatThrownBy(() -> serializer.fromStored(1, "DutyAssigned", withoutRole))
                .isInstanceOf(JacksonException.class);
    }

    /** Fails as soon as a duty kind or role is added to its enum without a saved code. */
    @Test
    void everyDutyKindAndRoleHasOneUniqueCode() {
        assertThat(DutyCodes.kindCodes()).containsOnlyKeys(DutyKind.values());
        assertThat(DutyCodes.kindCodes().values()).doesNotHaveDuplicates();
        assertThat(DutyCodes.roleCodes()).containsOnlyKeys(DutyRole.values());
        assertThat(DutyCodes.roleCodes().values()).doesNotHaveDuplicates();
    }

    @Test
    void everyDutyKindAndRoleSurvivesARoundTrip() {
        for (DutyKind kind : DutyKind.values()) {
            for (DutyRole role : DutyRole.values()) {
                CrewMemberEvent event = new DutyAssigned(DUTY, kind, START, END, role);
                assertThat(roundTrip(event)).isEqualTo(event);
            }
        }
    }

    @Test
    void anUnknownStoredCodeFailsLoudly() {
        String unknownRole = """
                {"dutyId":"7d1e4c2a-0000-4000-8000-000000000001","kind":"FLIGHT",
                 "start":"2026-12-10T04:00:00Z","end":"2026-12-10T09:30:00Z","role":"PILOT"}
                """;

        assertThatThrownBy(() -> serializer.fromStored(1, "DutyAssigned", unknownRole))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown duty role code 'PILOT'");
    }

    private CrewMemberEvent roundTrip(CrewMemberEvent event) {
        return serializer.fromStored(1, serializer.typeName(event), serializer.toPayload(event));
    }
}
