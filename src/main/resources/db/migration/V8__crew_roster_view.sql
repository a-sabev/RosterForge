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
CREATE TABLE read_model.crew_roster_progress (
    crew_member_id          UUID        NOT NULL,
    last_applied_version    BIGINT      NOT NULL,
    last_applied_created_at TIMESTAMPTZ NOT NULL,  -- created_at of that event (ADR-0004 §3)
    CONSTRAINT pk_crew_roster_progress PRIMARY KEY (crew_member_id),
    CONSTRAINT ck_crew_roster_progress_version CHECK (last_applied_version > 0)
);
