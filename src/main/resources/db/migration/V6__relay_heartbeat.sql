-- Keeps the relay's replication slot moving when no events are written (TICKET-018).
--
-- Postgres only sends the relay changes to published tables. While other tables are written
-- (view rebuilds, maintenance) and no event is, the relay can't confirm any newer position, so
-- the slot holds all that WAL until max_slot_wal_keep_size marks it lost. On every heartbeat
-- the relay writes one row here; it reaches the relay like an event, so the slot can advance.
-- The connector drops these rows, so they never reach a topic.

CREATE TABLE event_store.relay_heartbeat (
    beat_at TIMESTAMPTZ NOT NULL
);

ALTER PUBLICATION rosterforge_events ADD TABLE event_store.relay_heartbeat;

-- The heartbeat replaces the previous row, so the table stays at one row. Only the insert is
-- published (the publication streams inserts only).
GRANT SELECT, INSERT, DELETE ON event_store.relay_heartbeat TO debezium;
