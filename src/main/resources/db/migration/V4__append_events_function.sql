-- V4__append_events_function.sql
-- Appends events to one history with optimistic concurrency (spec EC-1, EC-2), in the database.
-- EventStore calls this function; it is the only write path into event_store.events.
--
-- Conflicts are raised with the project's own SQLSTATE RF409, whatever their cause:
--   * the history is not at the expected version (stale, or ahead of the history), or
--   * two calls passed the version check at the same moment and the second one hit
--     uq_aggregate_version.
-- Any other error (a broken payload, a violated CHECK) is raised unchanged. Either way the
-- caller's transaction is aborted, so a call stores all of its events or none.
--
-- Changing this function later means a new migration with CREATE OR REPLACE; this file is
-- never edited once shipped.

CREATE FUNCTION event_store.append_events(
    p_aggregate_id     uuid,
    p_aggregate_type   text,
    p_expected_version bigint,
    p_event_types      text[],       -- one entry per event, in order
    p_payloads         text[],       -- the matching JSON payloads, same order and length
    p_occurred_at      timestamptz,
    p_actor_type       text,
    p_actor_id         text,
    p_actor_role       text,
    p_correlation_id   uuid,
    p_causation_id     uuid
) RETURNS bigint                     -- the history's new last version
    LANGUAGE plpgsql AS $$
DECLARE
    v_current    bigint;
    v_count      int := coalesce(array_length(p_event_types, 1), 0);
    v_constraint text;
BEGIN
    IF v_count = 0 THEN
        RAISE EXCEPTION 'Nothing to append to history %', p_aggregate_id
            USING ERRCODE = 'invalid_parameter_value';
    END IF;
    IF v_count <> coalesce(array_length(p_payloads, 1), 0) THEN
        RAISE EXCEPTION 'Got % event types but % payloads', v_count, array_length(p_payloads, 1)
            USING ERRCODE = 'invalid_parameter_value';
    END IF;

    SELECT coalesce(max(version), 0) INTO v_current
    FROM event_store.events
    WHERE aggregate_id = p_aggregate_id;

    IF v_current <> p_expected_version THEN
        RAISE EXCEPTION 'History % is at version %, not %', p_aggregate_id, v_current, p_expected_version
            USING ERRCODE = 'RF409';
    END IF;

    INSERT INTO event_store.events
        (aggregate_id, aggregate_type, version, event_type, payload, occurred_at,
         actor_type, actor_id, actor_role, correlation_id, causation_id)
    SELECT p_aggregate_id, p_aggregate_type, p_expected_version + e.position, e.event_type,
           e.payload::jsonb, p_occurred_at, p_actor_type, p_actor_id, p_actor_role,
           p_correlation_id, p_causation_id
    FROM unnest(p_event_types, p_payloads) WITH ORDINALITY AS e(event_type, payload, position)
    ORDER BY e.position;

    RETURN p_expected_version + v_count;

EXCEPTION
    WHEN unique_violation THEN
        GET STACKED DIAGNOSTICS v_constraint = CONSTRAINT_NAME;
        IF v_constraint = 'uq_aggregate_version' THEN
            RAISE EXCEPTION 'History % changed concurrently; it is no longer at version %',
                p_aggregate_id, p_expected_version
                USING ERRCODE = 'RF409';
        END IF;
        RAISE;   -- any other unique violation is not a version conflict
END;
$$;
