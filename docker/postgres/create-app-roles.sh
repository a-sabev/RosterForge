#!/bin/sh
# Creates the Postgres roles the running app logs in with (ADR-0004 §5, TICKET-028). Runs on
# every `compose up`; every step is idempotent.
#
#   rosterforge_event_writer   the write side: appends events through append_events
#   rosterforge_view_updater   view updaters: change view rows and their progress
#   rosterforge_rebuilder      rebuilds: empty and refill views
#   rosterforge_reader         queries: read views only
#
# Only the roles live here. What each may do is granted by migration V7, because Flyway
# creates the tables. V7 needs these roles to exist, so this runs before the app starts.
# The owner role `rosterforge` (postgres/initdb/) is used by Flyway only.
#
# The passwords are generated once per machine by secrets-init into postgres-secrets, and
# vault-bootstrap stores them in Vault for the app.
set -eu

# Env, not argv, so the superuser password doesn't show up in the process list.
PGPASSWORD=$(cat /run/secrets/postgres/superuser_password)
export PGPASSWORD

for name in event_writer view_updater rebuilder reader; do
  # \set with backticks reads the password inside psql, so it never appears in argv either.
  psql -v ON_ERROR_STOP=1 -v role="rosterforge_$name" -v pw_file="/run/secrets/postgres/${name}_password" \
    -h postgres -U postgres -d rosterforge <<'SQL'
\set password `cat :'pw_file'`
SELECT NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'role') AS missing \gset
\if :missing
  CREATE ROLE :"role";
\endif
-- It can log in and nothing else: it owns nothing and has no rights until V7 grants them.
ALTER ROLE :"role" WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION
  PASSWORD :'password';
GRANT CONNECT ON DATABASE rosterforge TO :"role";
SQL
done

echo "app-roles: ready"
