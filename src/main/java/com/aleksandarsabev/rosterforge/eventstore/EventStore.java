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

/**
 * Appends events to one aggregate's history in {@code event_store.events}, with optimistic
 * concurrency (ADR-0001, spec EC-1, EC-2). The only code that writes to that table.
 */
@Component
public class EventStore {

    private static final String NEGATIVE_EXPECTED_VERSION = "expectedVersion must not be negative: %d";
    private static final String NOTHING_TO_APPEND = "Nothing to append to history %s";

    /** The SQLSTATE event_store.append_events raises for every version conflict (V4 migration). */
    private static final String VERSION_CONFLICT_SQLSTATE = "RF409";

    /**
     * Calls the append function (V4 migration), which checks the version and inserts all events.
     * Every value is cast so Postgres picks the right function signature, nulls included.
     */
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

    private final JdbcClient jdbc;

    public EventStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Appends events to the end of one history, all of them or none.
     *
     * @param aggregateId     which history
     * @param aggregateType   which kind of history, e.g. {@code CrewMember}
     * @param expectedVersion the version the caller last saw; {@link ExpectedVersion#NONE} if the
     *                        history must not exist yet
     * @param events          the events, in order; they get versions expectedVersion + 1, + 2, ...
     * @param metadata        the envelope shared by all of them
     * @return the history's new last version
     * @throws ConcurrencyConflictException if the history is not at {@code expectedVersion};
     *                                      nothing is stored
     * @throws IllegalArgumentException     if {@code events} is empty or {@code expectedVersion}
     *                                      is negative
     */
    @Transactional
    public long append(UUID aggregateId, String aggregateType, long expectedVersion,
                       List<NewEvent> events, EventMetadata metadata) {
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(aggregateType, "aggregateType");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(metadata, "metadata");
        if(expectedVersion < 0) throw new IllegalArgumentException(NEGATIVE_EXPECTED_VERSION.formatted(expectedVersion));
        if(events.isEmpty()) throw new IllegalArgumentException(NOTHING_TO_APPEND.formatted(aggregateId));

        String[] eventTypes = events.stream().map(NewEvent::eventType).toArray(String[]::new);
        String[] payloads   = events.stream().map(NewEvent::payload).toArray(String[]::new);

        try{
            return jdbc.sql(APPEND_EVENTS)
                    .param("aggregateId", aggregateId)
                    .param("aggregateType", aggregateType)
                    .param("expectedVersion", expectedVersion)
                    .param("eventTypes", eventTypes)
                    .param("payloads", payloads)
                    .param("occurredAt", OffsetDateTime.ofInstant(metadata.occurredAt(), ZoneOffset.UTC))
                    .param("actorType", metadata.actor().type().code())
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
     * Whether the database reported a version conflict: append_events raises RF409 for a wrong
     * expected version and for a lost race. Any other error is not a conflict and must not be
     * retried as one.
     */
    private static boolean isVersionConflict(DataAccessException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return VERSION_CONFLICT_SQLSTATE.equals(sql.getSQLState());
            }
        }
        return false;
    }
}
