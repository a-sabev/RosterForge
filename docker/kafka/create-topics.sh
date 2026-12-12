#!/bin/sh
# Creates the topics in $TOPICS_DIR/*.env and checks existing ones. See docker/README.md.
set -eu

BIN=/opt/kafka/bin
BOOTSTRAP_SERVERS=${BOOTSTRAP_SERVERS:?BOOTSTRAP_SERVERS is required}
TOPICS_DIR=${TOPICS_DIR:-/topics}

fail() { echo "kafka-topics: $*" >&2; exit 1; }

config() {
  "$BIN/kafka-configs.sh" --bootstrap-server "$BOOTSTRAP_SERVERS" --describe --all \
    --entity-type topics --entity-name "$1" \
    | sed -n "s/^ *$2=\([^ ]*\) .*/\1/p"
}

for file in "$TOPICS_DIR"/*.env; do
  (
    . "$file"
    : "${TOPIC:?} ${PARTITIONS:?} ${CLEANUP_POLICY:?} ${RETENTION_MS:?}"
    : "${REPLICATION_FACTOR:?} ${MIN_INSYNC_REPLICAS:?}"

    "$BIN/kafka-topics.sh" --bootstrap-server "$BOOTSTRAP_SERVERS" --create --if-not-exists \
      --topic "$TOPIC" --partitions "$PARTITIONS" --replication-factor "$REPLICATION_FACTOR" \
      --config cleanup.policy="$CLEANUP_POLICY" \
      --config retention.ms="$RETENTION_MS" \
      --config min.insync.replicas="$MIN_INSYNC_REPLICAS" > /dev/null

    summary=$("$BIN/kafka-topics.sh" --bootstrap-server "$BOOTSTRAP_SERVERS" --describe --topic "$TOPIC" | head -n 1)
    partitions=$(printf '%s' "$summary" | sed -n 's/.*PartitionCount: *\([0-9]*\).*/\1/p')
    replication=$(printf '%s' "$summary" | sed -n 's/.*ReplicationFactor: *\([0-9]*\).*/\1/p')
    policy=$(config "$TOPIC" cleanup.policy)

    [ "$partitions" = "$PARTITIONS" ] \
      || fail "$TOPIC has $partitions partitions, expected $PARTITIONS. Changing the count breaks per-key order; see ADR-0003."
    [ "$replication" = "$REPLICATION_FACTOR" ] \
      || fail "$TOPIC has replication factor $replication, expected $REPLICATION_FACTOR."
    [ "$policy" = "$CLEANUP_POLICY" ] \
      || fail "$TOPIC has cleanup.policy=$policy, expected $CLEANUP_POLICY. A compacted event topic loses history; see ADR-0003."

    "$BIN/kafka-configs.sh" --bootstrap-server "$BOOTSTRAP_SERVERS" --alter \
      --entity-type topics --entity-name "$TOPIC" \
      --add-config retention.ms="$RETENTION_MS",min.insync.replicas="$MIN_INSYNC_REPLICAS" > /dev/null

    echo "kafka-topics: $TOPIC ok ($partitions partitions, $policy, retention.ms=$RETENTION_MS)"
  )
done

echo "kafka-topics: ready"
