-- V3__forbid_event_changes.sql
-- Makes event_store.events append-only in the database itself (spec EC-1): stored facts can
-- never be updated, deleted or truncated, whichever role or code path tries. This holds even
-- for the table owner, which the application currently connects as. Least-privilege roles
-- (spec INF-3) come later and add to this, they do not replace it.

CREATE FUNCTION event_store.forbid_event_changes() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'event_store.events is append-only: % is not allowed', TG_OP;
END;
$$;

CREATE TRIGGER trg_events_forbid_update_delete
    BEFORE UPDATE OR DELETE ON event_store.events
    FOR EACH ROW EXECUTE FUNCTION event_store.forbid_event_changes();

-- TRUNCATE skips row triggers, so it needs its own statement-level trigger.
CREATE TRIGGER trg_events_forbid_truncate
    BEFORE TRUNCATE ON event_store.events
    FOR EACH STATEMENT EXECUTE FUNCTION event_store.forbid_event_changes();
