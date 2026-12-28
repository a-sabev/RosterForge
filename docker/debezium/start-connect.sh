#!/bin/bash
# Starts Kafka Connect, registers or updates every connector in /connectors, and restarts any
# that fail (for example before migration V5 has created the publication). See README.md.
set -euo pipefail

REST=http://localhost:8083

/docker-entrypoint.sh start &
CONNECT_PID=$!
trap 'kill -TERM "$CONNECT_PID"; wait "$CONNECT_PID"; exit 143' TERM INT

until curl -fs "$REST/connectors" > /dev/null; do
  kill -0 "$CONNECT_PID" 2> /dev/null || exit 1
  sleep 2
done

names=()
for file in /connectors/*.json; do
  name=$(basename "$file" .json)
  # PUT creates the connector or replaces its config, so a restart never duplicates it.
  code=$(curl -s -o /tmp/register.out -w '%{http_code}' -X PUT \
    -H 'Content-Type: application/json' --data @"$file" "$REST/connectors/$name/config")
  if [ "$code" != 200 ] && [ "$code" != 201 ]; then
    echo "start-connect: registering $name failed ($code): $(cat /tmp/register.out)" >&2
    kill -TERM "$CONNECT_PID"
    wait "$CONNECT_PID" || true
    exit 1
  fi
  echo "start-connect: $name registered"
  names+=("$name")
done

while kill -0 "$CONNECT_PID" 2> /dev/null; do
  sleep 30 & wait $!  # backgrounded, so a stop signal is handled at once
  for name in "${names[@]}"; do
    if curl -fs "$REST/connectors/$name/status" | grep -q '"state":"FAILED"'; then
      echo "start-connect: $name failed, restarting it"
      curl -fs -X POST "$REST/connectors/$name/restart?includeTasks=true&onlyFailed=true" > /dev/null || true
    fi
  done
done

wait "$CONNECT_PID"
