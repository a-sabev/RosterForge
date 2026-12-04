package com.aleksandarsabev.rosterforge.eventstore;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.RowMapper;

import com.aleksandarsabev.rosterforge.eventstore.envelope.Actor;
import com.aleksandarsabev.rosterforge.eventstore.envelope.EventMetadata;

/**
 * Turns one row of the events table back into a {@link RecordedEvent}: the reverse of what
 * {@link EventStore#append} writes. Any query using it must select every column it reads.
 */
final class RecordedEventRowMapper implements RowMapper<RecordedEvent<String>> {

    static final RecordedEventRowMapper INSTANCE = new RecordedEventRowMapper();

    private RecordedEventRowMapper() {
    }

    @Override
    public RecordedEvent<String> mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new RecordedEvent<>(
                rs.getLong("id"),
                rs.getObject("aggregate_id", UUID.class),
                rs.getString("aggregate_type"),
                rs.getLong("version"),
                rs.getString("event_type"),
                rs.getString("payload"),
                metadata(rs),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static EventMetadata metadata(ResultSet rs) throws SQLException {
        Actor actor = new Actor(
                ActorTypeMapper.INSTANCE.fromCode(rs.getString("actor_type")),
                rs.getString("actor_id"),
                rs.getString("actor_role"));
        return new EventMetadata(
                actor,
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                rs.getObject("correlation_id", UUID.class),
                rs.getObject("causation_id", UUID.class));
    }
}
