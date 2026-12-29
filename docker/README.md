# Local infra

`compose.yaml` runs the local stack. Ports are non-default (to avoid clashing with other
projects on this machine) and bound to `127.0.0.1` only:

| Service  | Port | Notes                                                 |
|----------|------|-------------------------------------------------------|
| Postgres | 5434 | Event store + views                                   |
| Kafka    | 9094 | Event backbone                                        |
| Connect  | 8083 | Kafka Connect + Debezium, REST API (see CDC below)    |
| Vault    | 8200 | Server mode, persistent Raft storage                  |
| App      | 8080 | Only with `--profile app` (override with `APP_PORT`)  |

## Configuration

`compose.yaml` only says what runs and how services connect: images, ports, volumes, start
order. Each service's configuration is in its own file, `env/<service>.env`, passed to the
container as environment variables. In a deployed setup, this is the part each environment
supplies (for example from a GitOps repository).

These files hold no secrets. Passwords are generated per machine into volumes, and the app
reads its credentials from Vault (see below).

## New machine

Needs Git and a container runtime: Docker, or Podman with `docker-compose` (use
`podman compose` wherever this says `docker compose`). Nothing else: no Java, no
`.env`, no secrets to copy over.

```
git clone <repo-url> && cd RosterForge

# infra only, run the app from the IDE (working directory = repo root)
docker compose -f docker/compose.yaml up -d

# or the full stack, app included
docker compose -f docker/compose.yaml --profile app up -d --build
```

Run the same command again after a reboot. Vault always restarts sealed, and `up` re-runs
`vault-bootstrap`, which unseals it.

## What happens on start

1. `secrets-init` generates the Postgres passwords (superuser, owner, and one per app role).
   Each is generated once, into the `postgres-secrets` volume; missing ones are added on the
   next start.
2. Postgres initializes, and `postgres/initdb/` creates the `rosterforge` role. It is not
   a superuser: it owns the `rosterforge` database and has no rights anywhere else. Only
   Flyway logs in as it.
3. `app-roles` creates (or updates) the roles the running app logs in with: event writer,
   view updater, rebuilder and reader (see Database roles below). It runs before the app,
   because migration V7 grants them their rights.
4. `vault-bootstrap` initializes Vault on the first start, unseals it on every start, and
   (re)applies the `rosterforge-app` policy, the AppRole, and `secret/rosterforge`
   (the database credentials).
5. It then writes the app's AppRole `role-id`/`secret-id` to the `app-secrets` volume (for
   the container) and to `docker/.secrets/` (for IDE runs, gitignored). The app loads them
   through `configtree`, logs in to Vault, and reads its database credentials from there.
6. `debezium-role` creates (or updates) the `debezium` Postgres role, with a password
   generated on the first start into the `debezium-secrets` volume. It runs before the app,
   because migration V5 grants this role read access to the event table.
7. `kafka-topics` creates the topics described in `kafka/topics/` and checks existing ones
   (see Kafka topics below).
8. `connect` starts Kafka Connect once Kafka is healthy and the topics exist, then registers
   the connectors in `debezium/connectors/`. It reports healthy once the connector's task runs.

## How Vault unseals and the app gets its secrets

### What `vault-bootstrap` is

A one-shot container that does the job a human Vault operator would do: initialize Vault,
unseal it after every restart, and set up the policy and login the app needs. It uses the
same `hashicorp/vault` image, but only for the `vault` command-line tool. It runs
`vault/bootstrap.sh` against the real Vault server at `http://vault:8200`, then exits.
The app waits for it to finish (`service_completed_successfully`).

It's the only service that mounts the `vault-keys` volume, so it's the only one that can
read the unseal key and root token.

### Three keys, each locking the next

```
unseal key       ← in vault-keys/init.txt. Vault never stores it.
   locks ▼
root key         ← stored encrypted in vault-data
   locks ▼
encryption key   ← stored encrypted in vault-data
   locks ▼
your secrets     ← stored encrypted in vault-data
```

The layers let each key change without touching the others. The encryption key can be
rotated without re-encrypting everything, and the unseal key can be replaced
(`vault operator rekey`), split into shares, or handed to a cloud KMS without touching the
data.

### The flow

Vault always starts **sealed**: it has its data but can't decrypt it. `vault-bootstrap`
asks Vault whether it is initialized.

- **First start only (init):** Vault isn't initialized, so the bootstrap runs
  `vault operator init`. Vault generates the three keys and stores the encrypted root key
  and encryption key in `vault-data`. It returns the unseal key and root token **once**,
  and the bootstrap saves them right away to `init.txt` on the `vault-keys` volume. Init
  doesn't unseal Vault; that's the next step.
- **Every start (unseal):** the bootstrap reads the unseal key from `init.txt` and sends it
  to Vault (`PUT /v1/sys/unseal`). Vault uses it to decrypt the root key, which decrypts
  the encryption key. It keeps those in memory and forgets the unseal key. The bootstrap
  then (re)applies the policy, AppRole and `secret/rosterforge`, and exits.

**Only then does the app start:**

```
1. app ── POST /v1/auth/approle/login {role_id, secret_id} ──► vault
   app ◄── token (policy rosterforge-app, 1h, renewable up to 24h) ──

2. app ── GET /v1/secret/data/rosterforge   X-Vault-Token: <token> ──► vault
         vault checks the token's policy allows this path,
         decrypts the secret with the encryption key in memory
   app ◄── spring.flyway.user/password        (owner)
           spring.datasource.username/password (event writer)
           rosterforge.datasource.*            (view updater, rebuilder, reader) ──

3. app ── Flyway, at startup ──► postgres (role rosterforge, runs the migrations)
   app ── everything else    ──► postgres (role rosterforge_event_writer)
```

The token is permission, not a key. Vault does the decrypting, and only if the policy
allows the path; any other path, or no token, gets `403 Forbidden`. The app never sees any
key, and the unseal key plays no part after unsealing.

When Vault restarts, its memory is wiped and it's sealed again. The next `compose up`
repeats the unseal step.

### Where the unseal key lives

```
Windows
 └─ Podman VM (podman-machine-default)
     └─ /var/lib/containers/storage/volumes/rosterforge_vault-keys/_data/init.txt
```

It's not on the Windows drive or in the repo. Only `vault-bootstrap` mounts it, at
`/vault-keys`. It survives restarts, reboots and `down` without `-v`. It's deleted by
`down -v`, `podman volume rm`, or `podman machine rm`/`reset`. Vault shows the key only
once, at init, so if `init.txt` is lost while `vault-data` still exists, Vault can never be
unsealed again.

## Kafka topics

Kafka doesn't create topics on its own here (`auto.create.topics.enable=false`): writing to a
topic that doesn't exist fails, instead of silently creating it with one partition.
`kafka-topics` runs `kafka/create-topics.sh` on every start, for each file in `kafka/topics/`:

- A missing topic is created with the file's settings.
- An existing topic is **checked**: if its partition count, replication factor or
  `cleanup.policy` differ from the file, the script stops with an error, and Connect and the
  app don't start. These are never changed automatically: raising the partition count breaks
  per-crew-member order, and a topic that was ever compacted has already lost history
  (ADR-0003).
- `retention.ms` and `min.insync.replicas` are safe to change, so they are reapplied every
  time.

| Topic | Partitions | Cleanup | Retention | Replication / min in-sync |
|---|---|---|---|---|
| `rosterforge.CrewMember.events` | 6 | `delete` | 7 days | 1 / 1 here, **3 / 2 in production** |

Each topic's settings live only in its file, `kafka/topics/<name>.env`. Replication is the
one difference from production: a single local broker can hold only one copy.

Kafka keeps its data, including Connect's internal topics, in the `kafka-data` volume, so
topics survive the container being recreated. Only `down -v` removes them.

A new topic is a new file in `kafka/topics/`. To change a checked setting on purpose, the
topic has to be migrated (a planned change, not a config edit); locally, `down -v` and start
again is enough.

## Change data capture (Debezium)

`connect` runs Kafka Connect with the Debezium connectors. It reads committed inserts into
`event_store.events` from the Postgres write-ahead log and publishes them to Kafka, so the
app itself never sends events (ADR-0003).

What makes it work:

| Piece | Where |
|---|---|
| `wal_level=logical`, so the WAL can be decoded into row changes | `postgres` command in `compose.yaml` |
| The `debezium` role: login + replication, no superuser, owns nothing | `debezium/create-role.sh` |
| The publication `rosterforge_events` (inserts into the event table only) and `SELECT` on it | migration `V5__publish_events_for_cdc.sql` |
| The role's password, generated per machine, read by Connect through a config provider | `debezium-secrets` volume |
| The heartbeat table the relay writes, also in the publication | migration `V6__relay_heartbeat.sql` |
| The connector config | `debezium/connectors/rosterforge-events.json` |
| Registering the connectors on start | `debezium/start-connect.sh` |

### The connector

- **Registration.** `start-connect.sh` starts Connect, then sends every file in
  `debezium/connectors/` with `PUT /connectors/<file name>/config`. PUT creates the connector
  or replaces its config, so restarts never duplicate it, and editing the file plus a restart
  of `connect` applies the change. Removing a file does not remove the connector: delete it
  through the REST API too. Every 30 s the script restarts a failed connector, for example
  when Connect came up before the app had run migration V5.
- **Snapshot.** `snapshot.mode=initial`: on its very first start (no saved offsets) the
  connector publishes every stored event, then streams new commits. The snapshot reads the
  table without a guaranteed order; view updaters handle that through their version check
  and gap fill (ADR-0003). It runs again only if Connect's offsets are lost, for example
  after `down -v`, and then republishes everything, which view updaters skip.
- **Routing.** The outbox router sends each event to `rosterforge.<aggregate_type>.events`,
  key = aggregate id, value = payload. The envelope goes into headers, as text: `id`,
  `eventType`, `version`, `occurredAt`, `createdAt`, `actorType`, `actorId`, `actorRole`,
  `correlationId`, `causationId` (empty when absent).
- **Delay (RS-5).** The record's timestamp minus its `createdAt` header is the time from
  storing to publishing. `createdAt` is when the storing transaction started, so a long
  transaction shows up as delay, and the two clocks are Postgres's and Connect's.

### Heartbeats

Postgres sends the relay only changes to published tables. While other tables are written
(view rebuilds, maintenance) and no event is, the relay has no newer position to confirm,
so the slot holds all of that WAL, up to the cap below. Every 10 s (`heartbeat.interval.ms`)
the connector therefore replaces the single row in `event_store.relay_heartbeat`. That insert
reaches the relay like an event, so it can confirm past everything before it. The connector
drops these records, so they never reach a topic. Connect saves its offsets every 10 s
(`OFFSET_FLUSH_INTERVAL_MS` in `env/connect.env`) and the slot follows the saved offsets, so
with no events the slot catches up within about 20 s. Debezium also writes a heartbeat record
to `__debezium-heartbeat.rosterforge` (1 hour retention).

### Replication slot lag

Debezium reads through a replication slot: Postgres's bookmark of how far Debezium has
confirmed. Postgres keeps every WAL file after that bookmark, even while Connect is down.
To see how far behind the slot is (connect as `postgres`, or as `rosterforge` in pgAdmin):

```sql
SELECT slot_name, active, wal_status,
       pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)) AS behind,
       pg_size_pretty(safe_wal_size) AS until_lost
FROM pg_replication_slots;
```

`max_slot_wal_keep_size=1GB` caps what a stalled slot can hold back. Past it, Postgres marks
the slot `lost` and frees the WAL rather than filling the disk. Postgres stays healthy, but
Connect fails on its next start: drop the slot, re-register the connector, and let it send
every event again. View updaters skip what they already applied (ADR-0003). At about 1 KB of
WAL per event, 1 GB is days of a stopped Connect locally.

### Removing CDC safely

A logical slot lives inside Postgres and survives Connect being removed. Postgres refuses to
start with `wal_level` below `logical` while one exists, and an orphaned slot keeps WAL until
the cap. In this order:

1. `curl -X DELETE http://127.0.0.1:8083/connectors/<name>`
2. `SELECT pg_drop_replication_slot('<slot name>');` as `postgres`
3. Only then remove `connect`, or lower `wal_level`.

`down -v` (see Resetting) removes everything at once, slot included.

### Memory

Measured with the whole infra running (`podman stats --no-stream`):

| Container | Memory |
|---|---|
| Kafka (heap capped at 512 MB) | ~340 MB |
| Connect (heap capped at 512 MB) | ~610 MB |
| Vault | ~55 MB |
| Postgres | ~30 MB |
| **Total** | **~1 GB**, plus ~300–500 MB for the app container |

On Windows, Podman's machine runs on WSL, which does not enforce the machine's memory
setting: containers share the host's memory. To cap WSL as a whole, set `memory=` in
`%UserProfile%\.wslconfig`.

## Database roles

Each part of the app logs in to Postgres as its own role, with only the rights it needs
(ADR-0004 §5, spec INF-3). Every password is generated per machine by `secrets-init` and
reaches the app through Vault.

| Role | Used by | May | Created by | Rights from |
|---|---|---|---|---|
| `rosterforge` (owner) | Flyway, at startup | Own and change the schema | `postgres/initdb/` | ownership |
| `rosterforge_event_writer` | The write side (the app's datasource) | Execute `append_events`; read `event_store.events` | `postgres/create-app-roles.sh` | V7 |
| `rosterforge_view_updater` | View updaters | Read `event_store.events`; insert, update and delete rows in `read_model` | same | V7 |
| `rosterforge_rebuilder` | Rebuilds | The view updater's rights, plus emptying `read_model` tables | same | V7 |
| `rosterforge_reader` | Queries | Read `read_model` only | same | V7 |
| `debezium` | Kafka Connect | Stream changes; read the event table; write its heartbeat table | `debezium/create-role.sh` | V5, V6 |

- **`append_events` is the only write path.** It runs with the owner's rights
  (`SECURITY DEFINER`, fixed `search_path`), so the event writer needs no write right on
  the event table, and only the event writer may execute it.
- **New view tables get their rights automatically.** V7 sets default privileges in
  `read_model`, so a table a later migration creates there is granted to the view updater,
  rebuilder and reader without repeating the grants.
- **One connection pool per role.** The app has the event writer's pool today; the view
  updater, rebuilder and reader pools come with the first code that uses them. Their
  credentials are already in Vault.
- `DatabaseRolesTests` checks what each role can and cannot do.

## Security model

What this setup guarantees:
- No secret is in git, in this compose file, or in any image. Each machine generates its
  own secrets.
- The app authenticates with a least-privilege AppRole that can read only
  `secret/rosterforge/*`.
- Postgres roles follow least privilege (see Database roles). Only Flyway logs in as the
  owner; the running app writes events only through `append_events`, and no role it uses
  can change the schema, disable the V3 triggers, or touch the event table directly.
- Debezium connects as its own role, which can stream changes and read the event table, and
  write only its own heartbeat table. Its password reaches Connect through a file, never in a connector config.
- Secrets never pass through command-line arguments, so they don't show up in
  `docker inspect` or `ps`.
- Nothing is reachable from the local network.
- The app container runs as a non-root user with a read-only filesystem, no Linux
  capabilities, and `no-new-privileges`.

Known gaps, and what production would use instead:

| Here | Production |
|------|------------|
| The unseal key and root token sit in the `vault-keys` volume, next to Vault itself | Auto-unseal through a cloud KMS or HSM; root token revoked after setup |
| A single unseal key share | Shamir shares split between operators |
| No TLS (traffic stays on localhost and the compose network) | TLS on the Vault listener and on Postgres |
| The AppRole `secret-id` never expires, so IDE runs survive restarts | Short-lived, response-wrapped secret-ids delivered by the platform |
| A static Postgres password, generated per machine | Dynamic per-lease credentials from Vault's database secrets engine |
| Kafka uses PLAINTEXT with no authentication | SASL/SCRAM or mTLS, plus ACLs |
| Kafka Connect's REST API has no authentication (reachable on localhost only) | Authenticated REST API, or no external access at all |
| Debezium's Postgres password is a static file, generated per machine | Read from Vault through a Vault config provider |

## Resetting

```
docker compose -f docker/compose.yaml --profile app down -v
```

This wipes all data and all secrets together. Never delete only some of the volumes: the
Postgres passwords must match the existing database, and Vault can't be unsealed without
the `vault-keys` volume. `vault-bootstrap` stops with an error if it detects that state.

Inspecting Vault as root from the host (the token is local to this machine):

```
docker run --rm -v rosterforge_vault-keys:/k:ro alpine cat /k/init.txt
```
