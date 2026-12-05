# ADR-0003: Publishing stored events to Kafka

**Status:** Accepted

**Date:** 2026-12-05

## Context

The command side appends events to `event_store.events` (TICKET-008, #10), and view updaters
are to consume them from Kafka to build the roster views (EC-5). Postgres and Kafka are two
separate systems, and no transaction spans both. Spring's `@Transactional` covers one
database connection; a Kafka send inside it is not undone when the database rolls back.

Writing to both from application code (a dual write) fails in either order:

- **Committed, never published.** The append commits, then the process dies before the
  send. The event is stored, but no view ever hears of it.
- **Published, never committed.** The send succeeds, then the commit fails (for example a
  version conflict, RF409). Views show a change that never happened.

Either breaks EC-6: views would no longer match the history they are built from.

Constraints that shaped the decision:

- The event table is append-only (V3 triggers) and keeps every event forever (EC-1).
- Views may lag writes (spec target, assumed: p95 under 2 s), but must tolerate duplicate
  and replayed deliveries (RS-2) and resume after a crash without lost or duplicated
  effects (RS-4).
- Order matters per crew member: a crew member's events must be applied in version order.
- One-command local environment (INF-8) and least-privilege roles (INF-3).

A throwaway spike ran Debezium 3.4 on Kafka Connect 4.1 against the local stack: an appended event reached the topic within seconds, and events appended while
Connect was stopped were delivered, in order, after it restarted.

## Decision

Stored events are published to Kafka by **change data capture with Debezium**, reading
`event_store.events` from the Postgres write-ahead log. The event table itself serves as
the outbox; the application has no Kafka producer and no outbox table. Consumers get
**at-least-once** delivery, in order per crew member, and must be idempotent.

### 1. Relay

- Postgres runs with `wal_level=logical`. Debezium's Postgres connector (`pgoutput`) reads
  committed changes through a replication slot and a publication limited to
  `event_store.events`.
- Debezium connects with its own role: `REPLICATION`, plus `SELECT` on the event table
  and nothing else. Its password is generated per machine, like the others, and reaches
  the connector through a Kafka Connect config provider, never in the connector config.
- The Outbox Event Router shapes each message:
  - topic from `aggregate_type`: `rosterforge.CrewMember.events`;
  - key: `aggregate_id`;
  - value: `payload`, unchanged in meaning;
  - headers: the rest of the envelope (`id`, `event_type`, `version`, `occurred_at`,
    actor fields, `correlation_id`, `causation_id`).
- The connector is registered automatically when the stack starts, from a config file in
  the repository.

### 2. Delivery guarantee

At-least-once. No committed event is lost; an event may be delivered more than once (for
example when Connect restarts before saving its offset, it resends from the last saved
position).

- The idempotent producer stays enabled (the default). It removes duplicates caused by
  retries within one producer session, not by restarts.
- Kafka Connect's exactly-once source support is **not** used. It makes the topic
  duplicate-free for `read_committed` consumers, but a view updater writes to Postgres, which
  no Kafka transaction can include, so view updaters must handle duplicates anyway.

### 3. Order

- The message key is `aggregate_id`, so all of a crew member's events go to one
  partition. Debezium emits changes in commit order, so they arrive in version order.
- Order is guaranteed per crew member only. Views combining several crew members (such as
  "who is on FR123" during a swap) may be briefly inconsistent; this is accepted.
- Consumers process messages with the same key one at a time; parallelism is only across
  keys.

### 4. Topic

| Setting | Value | Why |
|---|---|---|
| Partitions | 6 | Up to 6 view updater instances share the work evenly. Roster publication in real crew systems is not instant, so about 10 s of view lag after a bulk publish is acceptable. Fixed at creation: the count can never be lowered, and raising it moves keys to other partitions, breaking per-key order. |
| `cleanup.policy` | `delete` | Never `compact`: compaction keeps only the latest message per key and would delete most of each crew member's history. |
| `retention.ms` | 7 days (the default) | Only needs to cover a consumer being down; rebuilds do not use the topic (see 6). |
| Replication factor / `min.insync.replicas` | 3 / 2 in production, 1 / 1 locally | A write counts once two copies have it. |

### 5. What consumers must do

Every view updater keeps `last_applied_version` per crew member and saves it **in the same
transaction** as the view update. For each message:

- `version <= last_applied_version`: a duplicate; skip it.
- `version = last_applied_version + 1`: apply it.
- `version > last_applied_version + 1`: a gap; never apply it as is. Load the crew
  member's history from the event store (`EventStore.load`) and apply the missing versions
  and the current one in one transaction.

Idempotent operations alone (upsert, delete) are not enough: a late duplicate of an older
event would bring back state that a newer event removed.

A gap should not happen in normal operation. Possible causes are a changed partition
count, retention expiring before a consumer caught up, reset offsets or a recreated topic.

### 6. Rebuilds

A view is rebuilt from **the event table**, which keeps every event forever, is
protected against deletion and can always be read in version order. The topic is a
delivery channel only. A rebuild records the topic's end offsets first, replays the table,
then consumes from the recorded offsets; the version check skips what the replay already
applied.

## Alternatives considered

- **Dual write from the application** (append, then send). Rejected: loses or invents
  events whenever the process fails between the two writes, as described in Context.
- **Kafka transactions around the send.** Rejected: they make writes atomic within Kafka
  only. Postgres cannot take part, so the dual-write gap stays open.
- **Transactional outbox with a polling relay.** A V5 migration adds an outbox table that
  `append_events` fills in the same transaction; a scheduled relay sends rows and deletes
  them. Valid and fully in application code, and it needs no extra infrastructure.
  Rejected because:
  - every event would be written twice;
  - the relay would have to solve ordering across app instances (a lock) itself;
  - it is the pattern already known from previous work, so it adds less to learn.
- **Polling `event_store.events` by a "last sent id" position.** Rejected: ids are assigned
  at insert but transactions commit in a different order, so an event that commits after a
  higher id was already sent is skipped for good.
- **Rebuilding views from the topic with unlimited retention.** Rejected: two full
  copies of every event, two possible sources of truth, order is lost if the partition
  count ever changed, and nothing protects a topic against deletion the way the V3 triggers
  protect the table.

## Consequences

- The application code stays free of Kafka on the write side. The relay can later be
  replaced (for example by a polling outbox) without changing the event store.
- New operational risks:
  - **WAL retained by the slot.** While the connector is down, the replication slot keeps
    every WAL file it has not confirmed, and an abandoned slot fills the disk. This needs
    `max_slot_wal_keep_size` and slot-lag monitoring.
  - **Slow confirmation on a quiet database.** The slot's confirmed position only advances
    when Connect saves its offsets, so it can lag. Debezium heartbeats address this.
  - **Teardown order.** A logical slot survives the connector being removed, and Postgres
    refuses to start with `wal_level` lowered while one exists. Removing the setup means
    deleting the connector and dropping the slot first.
- One more service locally: a Kafka Connect container (one JVM). Measured with heaps capped
  at 512 MB, the whole infra uses about 1 GB (TICKET-016, #28).
- End-to-end tests that cover publishing need a Connect container as well; tests of the
  event store and of view updaters do not.
- The publishing configuration lives in JSON, not Java, so mistakes show up at runtime, not
  at compile time.
- The payload on the topic is Postgres's `jsonb` text (keys reordered, spacing changed), not
  the exact string the application wrote. Consumers must read fields by name, as the codec
  does.
- Every view updater carries version tracking and gap filling. Phase 5 (RS-2 to RS-4) builds
  on this rather than adding it.
- View updaters read the event store when filling gaps and during rebuilds. The CQRS rule that
  query handlers read only views is unaffected.
- No schema registry. One codebase produces and reads the events, the format is JSON, and
  ADR-0002's additive-only rule plus the stored-shape tests already guard compatibility. Once
  anything outside RosterForge consumes the topic, a registry with compatibility checks
  becomes the way to protect it.

## Related

- Ticket: #11 (TICKET-009: Decide how stored events reach Kafka)
- Related ADRs: ADR-0001 (event table schema), ADR-0002 (event envelope)
- Builds on: TICKET-008 (#10, append), TICKET-010 (#12, load)
- Spec: EC-1, EC-5, EC-6, RS-2, RS-3, RS-4, RS-5, INF-3, INF-8
- [Debezium PostgreSQL connector](https://debezium.io/documentation/reference/stable/connectors/postgresql.html)
- [Debezium Outbox Event Router](https://debezium.io/documentation/reference/stable/transformations/outbox-event-router.html)
