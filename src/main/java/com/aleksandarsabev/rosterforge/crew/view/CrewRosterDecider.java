package com.aleksandarsabev.rosterforge.crew.view;

/**
 * Decides what to do with one crew event (ADR-0003 §5), checked in order: duplicate, blocked,
 * next version, gap. Pure: no Kafka, no database.
 */
public final class CrewRosterDecider {

    public enum Decision {
        APPLY,
        SKIP_DUPLICATE,
        FILL_GAP,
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

        return Decision.FILL_GAP;
    }
}
