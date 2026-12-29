-- V8__crew_roster_view.sql
-- The crew roster view (ADR-0004 §2, TICKET-022): "which duties does this crew member hold
-- between these dates?". One row per duty a crew member currently holds; DutyAssigned adds a
-- row, DutyUnassigned removes it. Every held duty, past and future: the period is a query
-- condition, never a window in the view (ADR-0004 §1).
--
-- V7's default privileges grant both tables to the view updater, rebuilder and reader.

CREATE TABLE read_model.crew_roster (
    crew_member_id UUID        NOT NULL,
    duty_id        UUID        NOT NULL,
    kind           TEXT        NOT NULL,  -- the codes stored in the event payload
    role           TEXT        NOT NULL,
    starts_at      TIMESTAMPTZ NOT NULL,
    ends_at        TIMESTAMPTZ NOT NULL,
    assigned_at    TIMESTAMPTZ NOT NULL,  -- occurred_at of the DutyAssigned
    CONSTRAINT pk_crew_roster PRIMARY KEY (crew_member_id, duty_id)
);

-- The view's question: one crew member's duties overlapping a period.
CREATE INDEX ix_crew_roster_period ON read_model.crew_roster (crew_member_id, starts_at, ends_at);

-- Progress, kept apart from the rows (ADR-0004 §1): a crew member whose last duty was removed
-- still has a progress row, so a late duplicate of an old DutyAssigned is recognised as one.
-- Saved in the same transaction as the view change.
--
-- Blocking (TICKET-022): when an event of a crew member can't be applied after its retries,
-- the crew member is blocked at that version, in a transaction of its own (the failed one was
-- rolled back). Their later events are reported and not applied; other crew members carry on.
-- The event stays in the event table, so the crew member can be caught up from there once the
-- cause is fixed.
CREATE TABLE read_model.crew_roster_progress (
    crew_member_id          UUID        NOT NULL,
    -- 0 when nothing is applied yet: a crew member whose first event fails still gets a row.
    last_applied_version    BIGINT      NOT NULL DEFAULT 0,
    last_applied_created_at TIMESTAMPTZ,           -- created_at of that event (ADR-0004 §3)
    blocked_version         BIGINT,                -- the event that could not be applied
    blocked_at              TIMESTAMPTZ,           -- when the crew member was blocked
    blocked_reason          TEXT,                  -- the cause, for whoever investigates
    CONSTRAINT pk_crew_roster_progress PRIMARY KEY (crew_member_id),
    CONSTRAINT ck_crew_roster_progress_version CHECK (last_applied_version >= 0),
    CONSTRAINT ck_crew_roster_progress_applied
        CHECK ((last_applied_version = 0) = (last_applied_created_at IS NULL)),
    -- Blocked means all three are set; not blocked means none is.
    CONSTRAINT ck_crew_roster_progress_blocked
        CHECK (num_nulls(blocked_version, blocked_at, blocked_reason) IN (0, 3)),
    CONSTRAINT ck_crew_roster_progress_blocked_after_applied
        CHECK (blocked_version > last_applied_version)
);
