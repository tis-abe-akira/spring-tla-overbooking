package com.example.overbooking.repository;

import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationStatus;
import com.example.overbooking.domain.ReservationTier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Repository
public class ReservationRepository {

    private final JdbcClient jdbcClient;

    public ReservationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public boolean existsByEventIdAndGuestName(long eventId, String guestName) {
        Integer count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM reservations
                WHERE event_id = :eventId
                  AND active_guest_name = :guestName
                """)
                .param("eventId", eventId)
                .param("guestName", guestName)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    public Reservation insert(long eventId, String guestName, ReservationTier tier, int slotNumber, Instant createdAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcClient.sql("""
                INSERT INTO reservations (event_id, guest_name, active_guest_name, tier, slot_number, status, created_at, cancelled_at)
                VALUES (:eventId, :guestName, :guestName, :tier, :slotNumber, 'CONFIRMED', :createdAt, NULL)
                """)
                .param("eventId", eventId)
                .param("guestName", guestName)
                .param("tier", tier.name())
                .param("slotNumber", slotNumber)
                .param("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .update(keyHolder, "id");

        Number generatedId = Objects.requireNonNull(keyHolder.getKey(), "Generated reservation id must not be null");
        return new Reservation(
                generatedId.longValue(),
                eventId,
                guestName,
                tier,
                slotNumber,
                ReservationStatus.CONFIRMED,
                createdAt,
                null
        );
    }

    public Optional<Reservation> findByIdAndEventId(long reservationId, long eventId) {
        return jdbcClient.sql("""
                SELECT id, event_id, guest_name, tier, slot_number, status, created_at, cancelled_at
                FROM reservations
                WHERE id = :reservationId
                  AND event_id = :eventId
                """)
                .param("reservationId", reservationId)
                .param("eventId", eventId)
                .query(ReservationRepository::mapReservation)
                .optional();
    }

    public int markCancelled(long reservationId, long eventId, Instant cancelledAt) {
        return jdbcClient.sql("""
                UPDATE reservations
                SET status = 'CANCELLED',
                    active_guest_name = NULL,
                    cancelled_at = :cancelledAt
                WHERE id = :reservationId
                  AND event_id = :eventId
                  AND status = 'CONFIRMED'
                """)
                .param("reservationId", reservationId)
                .param("eventId", eventId)
                .param("cancelledAt", OffsetDateTime.ofInstant(cancelledAt, ZoneOffset.UTC))
                .update();
    }

    public List<Reservation> findByEventId(long eventId) {
        return jdbcClient.sql("""
                SELECT id, event_id, guest_name, tier, slot_number, status, created_at, cancelled_at
                FROM reservations
                WHERE event_id = :eventId
                  AND status = 'CONFIRMED'
                ORDER BY slot_number ASC, id ASC
                """)
                .param("eventId", eventId)
                .query(ReservationRepository::mapReservation)
                .list();
    }

    public int countDuplicateGuests(long eventId) {
        Integer count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM (
                    SELECT guest_name
                    FROM reservations
                    WHERE event_id = :eventId
                      AND status = 'CONFIRMED'
                    GROUP BY guest_name
                    HAVING COUNT(*) > 1
                )
                """)
                .param("eventId", eventId)
                .query(Integer.class)
                .single();
        return count == null ? 0 : count;
    }

    public int countBufferViolations(long eventId, int capacity) {
        Integer count = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM reservations
                WHERE event_id = :eventId
                  AND status = 'CONFIRMED'
                  AND tier = 'STANDARD'
                  AND slot_number > :capacity
                """)
                .param("eventId", eventId)
                .param("capacity", capacity)
                .query(Integer.class)
                .single();
        return count == null ? 0 : count;
    }

    public void deleteByEventId(long eventId) {
        jdbcClient.sql("""
                DELETE FROM reservations
                WHERE event_id = :eventId
                """)
                .param("eventId", eventId)
                .update();
    }

    private static Reservation mapReservation(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime cancelledAt = rs.getObject("cancelled_at", OffsetDateTime.class);
        return new Reservation(
                rs.getLong("id"),
                rs.getLong("event_id"),
                rs.getString("guest_name"),
                ReservationTier.valueOf(rs.getString("tier")),
                rs.getInt("slot_number"),
                ReservationStatus.valueOf(rs.getString("status")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                cancelledAt == null ? null : cancelledAt.toInstant()
        );
    }
}
