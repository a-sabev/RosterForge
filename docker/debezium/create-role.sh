#!/bin/sh
# Creates the Postgres role Debezium logs in with (ADR-0003). Runs on every `compose up`;
# every step is idempotent.
#
# Only the role lives here. What it may read (the publication and the SELECT grant on
# event_store.events) is migration V5's job, because Flyway creates that table. V5 needs this
# role to exist, so this runs before the app starts.
#
# The password is generated once per machine into the debezium-secrets volume, owned by
# the Connect image's user (uid 1001), which reads it through a config provider.
set -eu
umask 077

PW_FILE=/out/debezium_password
[ -s "$PW_FILE" ] || tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 40 > "$PW_FILE"
chown 1001:1001 "$PW_FILE"
chmod 0400 "$PW_FILE"

# Env, not argv, so the superuser password doesn't show up in the process list.
PGPASSWORD=$(cat /run/secrets/postgres/superuser_password)
export PGPASSWORD

# \set with backticks reads the password inside psql, so it never appears in argv either.
psql -v ON_ERROR_STOP=1 -h postgres -U postgres -d rosterforge <<'SQL'
\set debezium_password `cat /out/debezium_password`
SELECT NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'debezium') AS missing \gset
\if :missing
  CREATE ROLE debezium;
\endif
-- REPLICATION lets it open a replication connection; it is not a superuser and owns nothing.
ALTER ROLE debezium WITH LOGIN REPLICATION NOSUPERUSER NOCREATEDB NOCREATEROLE
  PASSWORD :'debezium_password';
GRANT CONNECT ON DATABASE rosterforge TO debezium;
SQL

echo "debezium-role: ready"
