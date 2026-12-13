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

    /** The event row and whether the guest already holds a reservation for it. */
    public record CommitSnapshot(EventState event, boolean guestBooked) {}

    /**
     * Reads the event row and the guest's booking in one statement, so both come from the same committed state
     * (OverbookingSafe's Read step). Two separate queries could see a commit land between them.
     */
    public Optional<CommitSnapshot> findForCommit(long eventId, String guestName) {
        return jdbcClient
                .sql("""
                        SELECT e.id, e.name, e.capacity, e.overbooking_limit, e.reserved_count, e.version,
                               EXISTS (
                                   SELECT 1 FROM reservations r
                                   WHERE r.event_id = e.id AND r.guest_name = :guestName
                               ) AS guest_booked
                        FROM events e
                        WHERE e.id = :id
                        """)
                .param("id", eventId)
                .param("guestName", guestName)
                .query((rs, rowNum) -> new CommitSnapshot(mapRow(rs, rowNum), rs.getBoolean("guest_booked")))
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
