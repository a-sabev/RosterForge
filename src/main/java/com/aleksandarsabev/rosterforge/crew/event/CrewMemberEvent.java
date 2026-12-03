package com.aleksandarsabev.rosterforge.crew.event;

/**
 * A fact in a crew member's history (aggregate type {@code CrewMember}).
 *
 * <p>Implementations hold only the payload. The envelope (actor, occurred_at, correlation, ...)
 * is stored in its own columns and wrapped around the event, see ADR-0002 §4.
 *
 * <p>Sealed, so a {@code switch} over events must handle every type: adding an event type
 * breaks the compile of every projection that does not handle it yet.
 */
public sealed interface CrewMemberEvent permits DutyAssigned, DutyUnassigned {
}
