package com.example.overbooking.guarded.repository;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.domain.ReservationStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class ReservationRepository {

    private final JdbcClient jdbcClient;

    public ReservationRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public List<ReservationRecord> findByEventId(long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, event_id, guest_name, tier, status, created_at, cancelled_at
                        FROM reservations
                        WHERE event_id = :eventId
                          AND status = 'CONFIRMED'
                        ORDER BY id ASC
                        """)
                .param("eventId", eventId)
                .query(ReservationRepository::mapRow)
                .list();
    }

    public Optional<ReservationRecord> findByIdAndEventId(long reservationId, long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, event_id, guest_name, tier, status, created_at, cancelled_at
                        FROM reservations
                        WHERE id = :id
                          AND event_id = :eventId
                        """)
                .param("id", reservationId)
                .param("eventId", eventId)
                .query(ReservationRepository::mapRow)
                .optional();
    }

    public boolean existsByEventIdAndGuestName(long eventId, String guestName) {
        Integer count = jdbcClient
                .sql("""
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

    public ReservationRecord insert(long eventId, String guestName, ApplicantTier tier, Instant createdAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcClient
                .sql("""
                        INSERT INTO reservations (event_id, guest_name, tier, status, active_guest_name, created_at)
                        VALUES (:eventId, :guestName, :tier, 'CONFIRMED', :activeGuestName, :createdAt)
                        """)
                .param("eventId", eventId)
                .param("guestName", guestName)
                .param("tier", tier.name())
                .param("activeGuestName", guestName)
                .param("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .update(keyHolder, "id");
        Number generatedId = Objects.requireNonNull(keyHolder.getKey(), "Generated reservation id must not be null");
        return new ReservationRecord(
                generatedId.longValue(), eventId, guestName, tier, ReservationStatus.CONFIRMED, createdAt, null);
    }

    public int markCancelledIfConfirmed(long eventId, long reservationId, Instant cancelledAt) {
        return jdbcClient
                .sql("""
                        UPDATE reservations
                        SET status = 'CANCELLED',
                            active_guest_name = NULL,
                            cancelled_at = :cancelledAt
                        WHERE id = :id
                          AND event_id = :eventId
                          AND status = 'CONFIRMED'
                        """)
                .param("id", reservationId)
                .param("eventId", eventId)
                .param("cancelledAt", OffsetDateTime.ofInstant(cancelledAt, ZoneOffset.UTC))
                .update();
    }

    public int deleteByEventId(long eventId) {
        return jdbcClient.sql("""
                        DELETE FROM reservations
                        WHERE event_id = :eventId
                        """).param("eventId", eventId).update();
    }

    private static ReservationRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime cancelledAt = rs.getObject("cancelled_at", OffsetDateTime.class);
        return new ReservationRecord(
                rs.getLong("id"),
                rs.getLong("event_id"),
                rs.getString("guest_name"),
                ApplicantTier.valueOf(rs.getString("tier")),
                ReservationStatus.valueOf(rs.getString("status")),
                createdAt.toInstant(),
                cancelledAt == null ? null : cancelledAt.toInstant());
    }
}
