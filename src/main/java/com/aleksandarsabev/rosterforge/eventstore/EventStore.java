package com.aleksandarsabev.rosterforge.eventstore;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;
import com.aleksandarsabev.rosterforge.eventstore.exception.ConcurrencyConflictException;
import com.aleksandarsabev.rosterforge.eventstore.exception.CorruptedHistoryException;

/**
 * Saves events to a history and reads a history back. The only code that touches the events
 * table, and it doesn't know what any event means: each aggregate converts its own events.
 */
@Component
public class EventStore {

    private static final String NEGATIVE_EXPECTED_VERSION = "expectedVersion must not be negative: %d";
    private static final String NOTHING_TO_APPEND = "Nothing to append to history %s";
    private static final String NULL_AGGREGATE_ID = "aggregateId must not be null";

    /** The error code append_events (V4) uses for every version conflict. */
    private static final String VERSION_CONFLICT_SQLSTATE = "RF409";

    // The casts tell Postgres each value's type, so it can find the function even for nulls.
    private static final String APPEND_EVENTS = """
            SELECT event_store.append_events(
                CAST(:aggregateId     AS uuid),
                CAST(:aggregateType   AS text),
                CAST(:expectedVersion AS bigint),
                CAST(:eventTypes      AS text[]),
                CAST(:payloads        AS text[]),
                CAST(:occurredAt      AS timestamptz),
                CAST(:actorType       AS text),
                CAST(:actorId         AS text),
                CAST(:actorRole       AS text),
                CAST(:correlationId   AS uuid),
                CAST(:causationId     AS uuid))
            """;

    // Postgres only guarantees an order when asked for one, hence ORDER BY.
    private static final String LOAD_HISTORY = """
            SELECT id, aggregate_id, aggregate_type, version, event_type, payload::text AS payload,
                   occurred_at, created_at, actor_type, actor_id, actor_role,
                   correlation_id, causation_id
            FROM event_store.events
            WHERE aggregate_id = :aggregateId
            ORDER BY version
            """;

    private final JdbcClient jdbc;

    public EventStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Adds events to the end of a history. Either all of them are saved or none.
     *
     * @param expectedVersion the last version the caller saw, or {@link ExpectedVersion#NONE}
     *                        for a new history
     * @return the history's new last version
     * @throws ConcurrencyConflictException if the history isn't at {@code expectedVersion}
     */
    @Transactional
    public long append(UUID aggregateId, String aggregateType, long expectedVersion,
                       List<NewEvent> events, EventMetadata metadata) {
        Objects.requireNonNull(aggregateId, NULL_AGGREGATE_ID);
        Objects.requireNonNull(aggregateType, "aggregateType");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(metadata, "metadata");
        if (expectedVersion < 0) {
            throw new IllegalArgumentException(NEGATIVE_EXPECTED_VERSION.formatted(expectedVersion));
        }
        if (events.isEmpty()) {
            throw new IllegalArgumentException(NOTHING_TO_APPEND.formatted(aggregateId));
        }

        String[] eventTypes = events.stream().map(NewEvent::eventType).toArray(String[]::new);
        String[] payloads   = events.stream().map(NewEvent::payload).toArray(String[]::new);

        try {
            return jdbc.sql(APPEND_EVENTS)
                    .param("aggregateId", aggregateId)
                    .param("aggregateType", aggregateType)
                    .param("expectedVersion", expectedVersion)
                    .param("eventTypes", eventTypes)
                    .param("payloads", payloads)
                    .param("occurredAt", OffsetDateTime.ofInstant(metadata.occurredAt(), ZoneOffset.UTC))
                    .param("actorType", ActorTypeMapper.INSTANCE.toCode(metadata.actor().type()))
                    .param("actorId", metadata.actor().id())
                    .param("actorRole", metadata.actor().role())
                    .param("correlationId", metadata.correlationId())
                    .param("causationId", metadata.causationId())
                    .query(Long.class).single();
        } catch (DataAccessException e) {
            if (isVersionConflict(e)) {
                throw new ConcurrencyConflictException(aggregateId, expectedVersion, e);
            }
            throw e;
        }
    }

    /**
     * Reads a whole history, oldest event first. Empty if the history doesn't exist.
     *
     * @throws CorruptedHistoryException if the versions have a gap
     */
    public List<RecordedEvent<String>> load(UUID aggregateId) {
        Objects.requireNonNull(aggregateId, NULL_AGGREGATE_ID);

        List<RecordedEvent<String>> rows = jdbc.sql(LOAD_HISTORY)
                .param("aggregateId", aggregateId)
                .query(RecordedEventRowMapper.INSTANCE)
                .list();

        // Replaying a history with a gap would quietly build the wrong state, so refuse it.
        for (int i = 0; i < rows.size(); i++) {
            long expectedVersion = i + 1;
            long actualVersion = rows.get(i).version();
            if (actualVersion != expectedVersion) {
                throw new CorruptedHistoryException(aggregateId, expectedVersion, actualVersion);
            }
        }
        return rows;
    }

    // Only RF409 means "someone else wrote first". Anything else must not be retried as one.
    private static boolean isVersionConflict(DataAccessException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return VERSION_CONFLICT_SQLSTATE.equals(sql.getSQLState());
            }
        }
        return false;
    }
}
