package com.aleksandarsabev.rosterforge.crew.event;

/** Something that happened to a crew member's roster. Sealed, so a switch must handle every type. */
public sealed interface CrewMemberEvent permits DutyAssigned, DutyUnassigned {
}
