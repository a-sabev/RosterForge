package com.aleksandarsabev.rosterforge.crew.event;

/**
 * Something that happened to a crew member's roster.
 *
 * <p>Sealed, so the compiler knows every event type. A {@code switch} that forgets one stops
 * compiling, instead of quietly ignoring it.
 */
public sealed interface CrewMemberEvent permits DutyAssigned, DutyUnassigned {
}
