package com.example.overbooking.guarded.repository;

import com.example.overbooking.guarded.domain.EventState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class EventRepository {

    private final JdbcClient jdbcClient;

    public EventRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<EventState> findAll() {
        return jdbcClient.sql("""
                        SELECT id, name, capacity, overbooking_limit, reserved_count, version
                        FROM events
                        ORDER BY id ASC
                        """).query(EventRepository::mapRow).list();
    }

    public Optional<EventState> findById(long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, name, capacity, overbooking_limit, reserved_count, version
                        FROM events
                        WHERE id = :id
                        """)
                .param("id", eventId)
                .query(EventRepository::mapRow)
                .optional();
    }

    public int incrementReservedCountIfVersionMatches(long eventId, long expectedVersion, int tierLimit) {
        return jdbcClient
                .sql("""
                        UPDATE events
                        SET reserved_count = reserved_count + 1,
                            version = version + 1
                        WHERE id = :id
                          AND version = :expectedVersion
                          AND reserved_count < :tierLimit
                        """)
                .param("id", eventId)
                .param("expectedVersion", expectedVersion)
                .param("tierLimit", tierLimit)
                .update();
    }

    public int decrementReservedCountIfVersionMatches(long eventId, long expectedVersion) {
        return jdbcClient
                .sql("""
                        UPDATE events
                        SET reserved_count = reserved_count - 1,
                            version = version + 1
                        WHERE id = :id
                          AND version = :expectedVersion
                          AND reserved_count > 0
                        """)
                .param("id", eventId)
                .param("expectedVersion", expectedVersion)
                .update();
    }

    public int reset(long eventId) {
        return jdbcClient.sql("""
                        UPDATE events
                        SET reserved_count = 0,
                            version = 0
                        WHERE id = :id
                        """).param("id", eventId).update();
    }

    private static EventState mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new EventState(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("capacity"),
                rs.getInt("overbooking_limit"),
                rs.getInt("reserved_count"),
                rs.getLong("version"));
    }
}
