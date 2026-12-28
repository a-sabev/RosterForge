# ADR-0004: The first views, how views change, and who may write them

**Status:** Accepted

**Date:** 2026-12-28

## Context

Events reach `rosterforge.CrewMember.events` at least once and in order per crew member
(ADR-0003, TICKET-018, #30), but nothing reads them yet, so the read side of CQRS does not
exist. ADR-0003 already decided how views are fed and kept correct: every view updater keeps
`last_applied_version` per crew member, saved in the same transaction as the view change,
skips duplicates, fills gaps from the event store, and rebuilds from the event table.

What it left open:

- what a view contains, what question it answers and where it lives (EC-5);
- how a view's data follows when the code that builds it changes;
- which database roles write and rebuild views (INF-3: least privilege, a separate role for
  rebuilds). Today one role, `rosterforge`, owns the database and is used by both Flyway and
  the app;
- how view updaters identify themselves to Kafka;
- whether a per-flight or per-day view can be built from today's facts.

Today's duty events carry `dutyId`, `kind`, `start`, `end` and `role` plus the envelope; no
crew code and no flight number.

## Decision

### 1. Rules for every view

- **One question per view.** A view is shaped so its question needs no join at query time.
  Views may copy data from each other or from events freely.
- **No dependence on the current date.** A view holds no window relative to "now"; time
  ranges belong in queries. A rebuild then gives the same result as the live build (EC-6).
- **Progress per view, kept apart from the view's rows.** Each view has its own progress
  table, one row per crew member, holding `last_applied_version` and the `created_at` of
  that event. It is updated in the same transaction as the view.
- **Every view can be rebuilt** from the event table (ADR-0003 §6).
- Views live in the `read_model` schema; events stay in `event_store`.

### 2. The first two views (Phase 1)

**Crew roster** (`crew-roster`): "Which duties does this crew member hold between these
dates?" Asked by planners, duty controllers and later crew members.

- One row per duty a crew member currently holds: crew member id, duty id, kind, role,
  start, end, and when it was assigned.
- `DutyAssigned` adds a row; `DutyUnassigned` removes it.
- Every currently held duty, past and future; the period is a query condition.

**Crew roster history** (`crew-roster-history`): "What happened to this crew member's roster,
when, and who did it?" Asked by planners and compliance reviewers (UI-5).

- One row per duty event: crew member id, version, event type, the duty's copied values, the
  actor (type, id, role), `occurred_at` and `created_at`.
- Rows are only ever added.

The crew code is not in either view yet. Once crew data exists (CD-1, TICKET-012, #18),
view updaters copy it in when applying, so queries still need no join.

### 3. How a query tells how current it is

A query answers with the view's data plus, for that crew member, the progress row's
`last_applied_version` and its `created_at`: "this includes everything recorded for this crew
member up to version 7, recorded at 10:02:13".

### 4. When a view changes shape

A view change always ships a Flyway migration and the matching code together. The developer
decides whether the migration can bring existing rows up to date, or whether the view must be
rebuilt from the event table (TICKET-024, #41) after the deploy, and does it. A migration can
only use data already in the database, so changes that need values only found in event
payloads, or that fix values a view updater computed wrongly, require the rebuild.

### 5. Database roles

| Role | Used by | Rights |
|---|---|---|
| `rosterforge` (owner) | Flyway only, at startup | Owns the database: creates and alters schemas and tables |
| event writer | The write side | Execute `append_events`; read `event_store.events` |
| view updater | View updaters | Read `event_store.events` (gap fill); insert, update and delete rows in `read_model` views and progress tables |
| rebuilder | Rebuilds | Read `event_store.events`; empty and refill `read_model` views and progress tables |
| reader | Queries | Read `read_model` only |

`debezium` is unchanged. Each new role gets a password generated per machine and reaches the
app through Vault, like the existing ones.

### 6. Kafka consumer groups

- **One consumer group per view**, named `rosterforge.view.<view-name>`:
  `rosterforge.view.crew-roster` and `rosterforge.view.crew-roster-history`.
- Several instances of the app share each group's partitions. Up to six instances do useful
  work, one per partition; a crew member's events are handled by one instance at a time.
- Messages redelivered after a rebalance or restart are skipped by the version check.
- A rebuild moves only its own view's group.

### 7. Per-flight and per-day views

- **Per flight** is the one wanted. ADR-0005 makes flights an aggregate of the Schedule
  module, so the per-flight view is built from flight events and crew duty events, keyed by
  flight. Flights exist only from Phase 2, so TICKET-027 (#44) moves to Phase 2.
- **Per day** is not built: which day a duty belongs to depends on a time zone and on how
  duties crossing midnight count, both open Phase 2 decisions (spec §8).

## Alternatives considered

- **One row per crew member holding a list of duties.** Rejected: period queries would load
  and filter in Java, every change rewrites the whole roster, and "who holds duty X" needs a
  scan.
- **A rolling window (for example the next 28 days).** Rejected: the view would depend on the
  date it was built, so a rebuild could not reproduce the live build (EC-6).
- **`last_applied_version` on the view's rows.** Rejected: when a crew member's last duty is
  removed, the rows and the version disappear together, and a late duplicate of an old
  `DutyAssigned` would bring the duty back (ADR-0003 §5).
- **One view for current state and history.** Rejected: each question wants a different
  shape (removing a row versus adding one), against the one-question rule.
- **Every shape change as a full rebuild, or a new view built beside the old one before
  switching.** Rejected for now: most changes are simple migrations; building side by side
  needs routing queries between two versions. The rebuild stays available for changes a
  migration cannot make.
- **One role for Flyway and the running app.** Rejected: the owner can drop the V3 triggers,
  so a bug running as the owner could rewrite history, and INF-3's append/select-only rule
  for the history store would not hold.
- **One role for normal updates and rebuilds.** Rejected: emptying tables is a stronger right
  than changing rows, and INF-3 asks for them apart.
- **One consumer group for all views.** Rejected: a rebuild, a failing view or a slow view
  would hold every view back, and views already keep separate progress.
- **A per-duty view standing in for the per-flight view.** Rejected: under ADR-0005 a duty is
  one position, so grouping by duty gives one crew member per group.

## Consequences

- The app needs five database roles and five connection pools, each with credentials from
  Vault, instead of one. More configuration, in exchange for the V3 triggers being out of the
  running app's reach.
- Adding a view means a migration, a progress table, a consumer group and a view updater; the
  machinery from TICKET-022 to TICKET-026 is built once and reused.
- A forgotten rebuild after a view change leaves old rows in the old shape, with nothing to
  detect it. The PR checklist asks "view changed: is the migration enough, or is a rebuild
  needed?".
- The history view grows with every duty event, roughly as fast as the event table.
- Cross-crew views (per flight, coverage) can be briefly inconsistent between crew members,
  as ADR-0003 §3 accepts.
- Crew roster history needs its own implementation ticket in Phase 1.

## Related

- Ticket: #38 (TICKET-021: Decide the first views' shape, storage and database roles)
- Related ADRs: ADR-0002 (envelope), ADR-0003 (publishing, view rules), ADR-0005 (duties)
- Unblocks: TICKET-022 to TICKET-026 (#39–#43); moves TICKET-027 (#44) to Phase 2
- Spec: EC-5, EC-6, RS-2, RS-4, RS-5, INF-3, INF-7, AP-2, AP-3, UI-5, §8 (database role layout)
