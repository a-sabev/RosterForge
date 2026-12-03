package com.aleksandarsabev.rosterforge.eventstore;

/** Named values for the {@code expectedVersion} of {@link EventStore#append}. */
public final class ExpectedVersion {

    /** The history must not exist yet: the first stored event becomes version 1. */
    public static final long NONE = 0;

    private ExpectedVersion() {
    }
}
