package com.aleksandarsabev.rosterforge.crew.view;

/**
 * Decides what the crew roster view updater does with one event of a crew member, from that
 * crew member's progress (ADR-0003 §5, TICKET-022). No Kafka and no database here: it can be
 * unit-tested on its own.
 *
 * <p>The rules, as designed:
 * <ul>
 *   <li>the crew member is blocked: don't apply, report it;</li>
 *   <li>version at or below the last applied one: a duplicate, skip it;</li>
 *   <li>version exactly one above the last applied one: apply it;</li>
 *   <li>version further ahead: a gap, report it and don't apply it (filling it is TICKET-023).</li>
 * </ul>
 *
 * <p>TODO (you): decide the order of these checks, and whether the inputs below are the right
 * ones. Edge cases worth a test each: nothing applied yet (version 0), the very first event,
 * a duplicate of an event older than the last one, an event for a blocked crew member.
 */
public final class CrewRosterDecider {

    public enum Decision {
        APPLY,
        SKIP_DUPLICATE,
        REPORT_GAP,
        REPORT_BLOCKED
    }

    /**
     * @param lastAppliedVersion the crew member's last applied version, 0 if none
     * @param blockedVersion     the version the crew member is blocked at, or {@code null}
     * @param eventVersion       the incoming event's version (from the record's headers)
     */
    public Decision decide(long lastAppliedVersion, Long blockedVersion, long eventVersion) {
        if (eventVersion <= lastAppliedVersion) { return Decision.SKIP_DUPLICATE; }

        if (blockedVersion != null) { return Decision.REPORT_BLOCKED; }

        if (eventVersion == lastAppliedVersion + 1) { return Decision.APPLY; }

        return Decision.REPORT_GAP;
    }
}
