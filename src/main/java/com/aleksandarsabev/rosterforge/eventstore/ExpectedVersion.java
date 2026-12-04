package com.aleksandarsabev.rosterforge.eventstore;

/** Named values for the expected version passed to {@link EventStore#append}. */
public final class ExpectedVersion {

    /** The history must not exist yet. Its first event becomes version 1. */
    public static final long NONE = 0;

    private ExpectedVersion() {
    }
}
