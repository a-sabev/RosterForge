# ADR-0005: What a duty is, and which part of the system owns it

**Status:** Accepted

**Date:** 2026-12-28

## Context

Crew-member facts (`DutyAssigned`, `DutyUnassigned`, TICKET-007, #9) carry a copy of a duty's
id, kind, start, end and role (ADR-0002), but nothing defines what a duty is or where those
values come from. Several parts of the system depend on duties:

- the roster generator takes "the open duties of a planning period" as input (SV-1, SV-10);
- the per-flight roster view (EC-5, TICKET-027, #44) must know which flight a duty belongs to;
- a retimed or cancelled duty has to reach the crew assigned to it (TICKET-014, #20);
- the demo data generator creates flights (DATA-1).

The spec's glossary defines a duty as "a role on a flight", while ADR-0002 counts trainings as
duties too. Spec §5 makes the crew member the unit of history, with flight-level views
derived.

In airlines, crew rostering never creates or changes flights. Network planning publishes the
timetable, operations control changes it on the day, and the training department schedules
trainings. Each flight leg needs a crew complement (for example captain, first officer,
purser and cabin crew), and rostering fills each seat with a named crew member. Standby and
reserve are created by crew planning itself. Real systems usually build pairings (chains of
legs from home base back to home base) before rostering; pairing optimization is out of scope
for v1 (spec §3).

## Decision

### 1. A duty is one position for one crew member

A duty is exactly one of:

- **a role on a flight leg** (FR123 SOF→LHR, captain);
- **a seat in a training session** (A320 simulator check on 12 January);
- **a standby slot** (home standby 05:00–13:00).

An **open duty** is a position that no crew member holds. Pairings and days off are not
modelled in v1.

### 2. Who owns each kind of duty

| Duty kind | Owner | Plays the role of |
|---|---|---|
| Flight positions | The **Schedule** module. Each flight leg is an aggregate (`aggregate_type` `Flight`) with its own history: `FlightScheduled`, `FlightRetimed`, `FlightCancelled` | Network planning and operations control |
| Training seats | The Schedule module. Each training session is an aggregate (`aggregate_type` `Training`) | The training department |
| Standby slots | Rostering. A standby duty comes into existence with its assignment and has no separate owner | Crew planning |

- `FlightScheduled` and `TrainingScheduled` define the positions to fill, each with its own
  `duty_id`. Retiming keeps the positions and their ids.
- Rostering never changes a flight or a training; it only fills and frees positions.
- Flights and trainings enter through the Schedule module. In v1 the demo data generator
  (DATA-1) feeds it; a timetable import can replace that later without changing anything
  downstream.

### 3. Past values

Two kinds of history are kept, and they answer different questions:

- **The flight's or training's own history:** what its schedule was at any time, and who
  changed it.
- **The copy in the crew fact** (ADR-0002, unchanged): what exactly the crew member was
  assigned, at that moment.

The duty copy in `DutyAssigned` and `DutyUnassigned` gains two optional fields, empty for
standby: `flightId` or `trainingId`, and the version of that flight or training at assignment
time. A crew fact stays self-contained; the version only links it to the schedule it was
based on.

When the two disagree (FR123 was retimed after Ana was assigned), the schedule's history is
the truth about the flight and the crew copy is the truth about the assignment. The
difference is a pending change, which TICKET-014 (#20) decides how to handle.

### 4. How the roster generator gets open duties

From a **coverage view** (open positions per planning period), built from schedule events and
crew duty events like any other view (ADR-0004). It never reads the event store directly
(EC-5). The same view answers coverage questions for planners (AP-3, UI-2).

### 5. How a changed duty reaches the rest of the system

As schedule events. The relay routes by `aggregate_type` (ADR-0003), so they arrive on
`rosterforge.Flight.events` and `rosterforge.Training.events` with the same ordering and
delivery guarantees as crew events. What consumers do with them is TICKET-014 (#20).

### 6. Glossary

- **Duty:** one position for one crew member: a role on a flight leg, a seat in a training
  session, or a standby slot.
- **Open duty:** a flight or training position that no crew member holds.

## Alternatives considered

- **A duty is a whole flight leg, with the role on the assignment.** All crew on a flight
  would share one `duty_id`, which makes grouping by flight trivial. Rejected: an open duty
  could then not say which seat is missing, the generator would fill legs instead of
  positions, and qualification rules (LR-3) match a crew member to a role, not to a leg.
- **A duty is a duty period or a pairing.** Closest to how large airlines roster after
  pairing. Rejected: it requires building pairings, which is out of scope for v1, and the
  legality rules can derive duty periods from a crew member's assigned legs.
- **Flights and trainings as plain tables, updated in place, with change messages sent
  after each update.** Rejected: it brings back the dual-write problem ADR-0003 solved, and
  a flight's past schedule could not be reconstructed for compliance questions.
- **Rostering owns flights and can edit them.** Rejected: no real crew system does this, and
  it would let a roster change silently alter the facts other crew members' assignments rely
  on.
- **Crew facts hold only `duty_id` and read current values from the schedule.** Rejected
  for the reasons in ADR-0002: replaying old facts would give them new meaning.
- **Not modelling trainings or standby in v1.** Rejected: ADR-0002 already counts trainings
  as duties, and LR-3 includes simplified standby and reserve rules.

## Consequences

- ADR-0002's copy rule stays as it is. Its deferred alternative (a versioned duty) is taken
  up only as a link: crew facts still carry the values they depended on.
- Flight and training histories come with no new infrastructure: the relay, the topic rules
  and the version checks all apply. Each new `aggregate_type` needs its topic declared in
  `docker/kafka/topics/`, because topic auto-creation is off.
- Two more aggregates to build and test (Phase 2), plus the coverage view.
- The per-flight roster view (TICKET-027, #44) is built from flight events and crew duty
  events, keyed by flight. Flights exist only once the Schedule module does, so that view
  moves to Phase 2.
- Changing a flight's crew complement (for example an aircraft swap that adds or removes a
  seat) is a schedule change with consequences for assigned crew, so it falls under
  TICKET-014 (#20).
- Standby requirements per day (how many crew must be on standby) are not modelled, so
  coverage covers flights and trainings only.
- Duty periods for the legality rules are derived from a crew member's assigned legs, not
  stored.

## Related

- Ticket: #24 (TICKET-015: Decide which part of the system owns duties)
- Related ADRs: ADR-0002 (event envelope, duty copy), ADR-0003 (publishing events), ADR-0004 (views)
- Affects: TICKET-013 (#19, planned vs actual times), TICKET-014 (#20, changed duties), TICKET-027 (#44, per-flight view)
- Spec: §3, §5, EC-5, LR-3, SV-1, SV-10, CD-2, AP-3, UI-2, DATA-1
