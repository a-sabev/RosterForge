-- V7__least_privilege_roles.sql
-- Grants each role the running app uses only what ADR-0004 §5 lists (TICKET-028, spec INF-3).
-- The roles are created outside migrations, with per-machine passwords
-- (docker/postgres/create-app-roles.sh), as for debezium in V5. The owner role that runs
-- Flyway keeps ownership; nothing in the running app logs in as it, so the app cannot drop
-- or disable the V3 triggers.
--
--   rosterforge_event_writer   execute append_events; read event_store.events
--   rosterforge_view_updater   read event_store.events (gap fill); change rows in read_model
--   rosterforge_rebuilder      read event_store.events; empty and refill read_model
--   rosterforge_reader         read read_model only

-- --- append_events becomes the only write path -----------------------------------------
-- V4 created it with the caller's rights, so a caller would also need INSERT on the event
-- table and could then insert rows directly, skipping the version check. Running it with
-- the owner's rights means the event writer needs no write right on the table at all.
-- A fixed search_path stops a caller from making the function resolve names to objects of
-- their own; pg_temp last, so temporary objects are never picked first.
ALTER FUNCTION event_store.append_events(
    uuid, text, bigint, text[], text[], timestamptz, text, text, text, uuid, uuid)
    SECURITY DEFINER
    SET search_path = pg_catalog, event_store, pg_temp;

-- Postgres lets every role execute a new function by default.
REVOKE EXECUTE ON FUNCTION event_store.append_events(
    uuid, text, bigint, text[], text[], timestamptz, text, text, text, uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION event_store.append_events(
    uuid, text, bigint, text[], text[], timestamptz, text, text, text, uuid, uuid)
    TO rosterforge_event_writer;

-- --- Reading the event store ------------------------------------------------------------
GRANT USAGE ON SCHEMA event_store
    TO rosterforge_event_writer, rosterforge_view_updater, rosterforge_rebuilder;
GRANT SELECT ON event_store.events
    TO rosterforge_event_writer, rosterforge_view_updater, rosterforge_rebuilder;

-- --- Views (ADR-0004 §1: they live in read_model, created by V1) -------------------------
GRANT USAGE ON SCHEMA read_model
    TO rosterforge_view_updater, rosterforge_rebuilder, rosterforge_reader;

-- Default privileges apply to tables and sequences the role running this migration creates
-- later in read_model, so every view migration gets these grants without repeating them.
ALTER DEFAULT PRIVILEGES IN SCHEMA read_model
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO rosterforge_view_updater;
ALTER DEFAULT PRIVILEGES IN SCHEMA read_model
    GRANT SELECT, INSERT, UPDATE, DELETE, TRUNCATE ON TABLES TO rosterforge_rebuilder;
ALTER DEFAULT PRIVILEGES IN SCHEMA read_model
    GRANT SELECT ON TABLES TO rosterforge_reader;
ALTER DEFAULT PRIVILEGES IN SCHEMA read_model
    GRANT USAGE, SELECT ON SEQUENCES TO rosterforge_view_updater, rosterforge_rebuilder;
