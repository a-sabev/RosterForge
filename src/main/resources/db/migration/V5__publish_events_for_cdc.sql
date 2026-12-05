-- Lets the change-data-capture relay (ADR-0003) read the event table.
--
-- The debezium role itself is not created here: it needs a per-machine password, which a
-- migration must never contain. Locally docker/debezium/create-role.sh creates it before the
-- app starts; the test database creates it in its init script.

-- Which changes are streamed. The table only ever receives inserts (V3 forbids the rest).
CREATE PUBLICATION rosterforge_events FOR TABLE event_store.events WITH (publish = 'insert');

-- Read access for the initial snapshot. Nothing else: no writes, no other tables.
GRANT USAGE ON SCHEMA event_store TO debezium;
GRANT SELECT ON event_store.events TO debezium;
