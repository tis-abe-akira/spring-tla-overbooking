package com.example.overbooking.repository;

import com.example.overbooking.domain.Event;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

@Repository
public class EventRepository {

    private final JdbcClient jdbcClient;

    public EventRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<Event> findAll() {
        return jdbcClient.sql("""
                SELECT id, name, capacity, overbooking_limit, reserved_count, version
                FROM events
                ORDER BY id
                """)
                .query(EventRepository::mapEvent)
                .list();
    }

    public Optional<Event> findById(long eventId) {
        return jdbcClient.sql("""
                SELECT id, name, capacity, overbooking_limit, reserved_count, version
                FROM events
                WHERE id = :eventId
                """)
                .param("eventId", eventId)
                .query(EventRepository::mapEvent)
                .optional();
    }

    public int tryIncrementReservedCount(long eventId, long expectedVersion, int allowedLimit) {
        return jdbcClient.sql("""
                UPDATE events
                SET reserved_count = reserved_count + 1,
                    version = version + 1
                WHERE id = :eventId
                  AND version = :expectedVersion
                  AND reserved_count < :allowedLimit
                """)
                .param("eventId", eventId)
                .param("expectedVersion", expectedVersion)
                .param("allowedLimit", allowedLimit)
                .update();
    }

    public int tryDecrementReservedCount(long eventId, long expectedVersion) {
        return jdbcClient.sql("""
                UPDATE events
                SET reserved_count = reserved_count - 1,
                    version = version + 1
                WHERE id = :eventId
                  AND version = :expectedVersion
                  AND reserved_count > 0
                """)
                .param("eventId", eventId)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public int resetCounts(long eventId) {
        return jdbcClient.sql("""
                UPDATE events
                SET reserved_count = 0,
                    version = 0
                WHERE id = :eventId
                """)
                .param("eventId", eventId)
                .update();
    }

    private static Event mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new Event(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("capacity"),
                rs.getInt("overbooking_limit"),
                rs.getInt("reserved_count"),
                rs.getLong("version")
        );
    }
}
