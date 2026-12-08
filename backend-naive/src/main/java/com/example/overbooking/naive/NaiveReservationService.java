package com.example.overbooking.naive;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class NaiveReservationService {

    private final JdbcClient jdbcClient;
    private final long toctouDelayMs;

    public NaiveReservationService(
            JdbcClient jdbcClient,
            @Value("${lab.naive.toctou-delay-ms:50}") long toctouDelayMs) {
        this.jdbcClient = jdbcClient;
        this.toctouDelayMs = toctouDelayMs;
    }

    public List<EventDetailResponse> listEvents() {
        List<EventRecord> events = jdbcClient
                .sql("""
                        SELECT id, name, capacity, overbooking_limit, reserved_count, version
                        FROM events
                        ORDER BY id ASC
                        """)
                .query(NaiveReservationService::mapEvent)
                .list();

        return events.stream()
                .map(event -> EventDetailResponse.from(event, findReservations(event.id())))
                .toList();
    }

    public EventDetailResponse getEvent(long eventId) {
        EventRecord event = findEvent(eventId);
        return EventDetailResponse.from(event, findReservations(eventId));
    }

    public CreateReservationResponse createReservation(long eventId, String guestName) {
        if (guestName == null || guestName.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "guestName must not be blank");
        }
        String trimmedGuestName = guestName.trim();

        EventRecord event = findEvent(eventId);
        if (event.reservedCount() >= event.maxAllowed()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Event has reached maximum allowed reservations");
        }

        sleepToctouDelay();

        jdbcClient.sql("UPDATE events SET reserved_count = reserved_count + 1 WHERE id = :id")
                .param("id", eventId)
                .update();

        Instant createdAt = Instant.now();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcClient
                .sql("""
                        INSERT INTO reservations (event_id, guest_name, created_at)
                        VALUES (:eventId, :guestName, :createdAt)
                        """)
                .param("eventId", eventId)
                .param("guestName", trimmedGuestName)
                .param("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .update(keyHolder, "id");

        long reservationId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        EventRecord updated = findEvent(eventId);

        return new CreateReservationResponse(
                reservationId,
                eventId,
                trimmedGuestName,
                createdAt,
                updated.reservedCount(),
                updated.version());
    }

    @Transactional
    public EventDetailResponse resetEvent(long eventId) {
        findEvent(eventId);
        jdbcClient.sql("DELETE FROM reservations WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();
        jdbcClient.sql("UPDATE events SET reserved_count = 0, version = 0 WHERE id = :eventId")
                .param("eventId", eventId)
                .update();
        return getEvent(eventId);
    }

    private EventRecord findEvent(long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, name, capacity, overbooking_limit, reserved_count, version
                        FROM events
                        WHERE id = :id
                        """)
                .param("id", eventId)
                .query(NaiveReservationService::mapEvent)
                .optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found: " + eventId));
    }

    private List<ReservationResponse> findReservations(long eventId) {
        return jdbcClient
                .sql("""
                        SELECT id, event_id, guest_name, created_at
                        FROM reservations
                        WHERE event_id = :eventId
                        ORDER BY id ASC
                        """)
                .param("eventId", eventId)
                .query(NaiveReservationService::mapReservation)
                .list();
    }

    private void sleepToctouDelay() {
        if (toctouDelayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(toctouDelayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during TOCTOU delay", ex);
        }
    }

    private static EventRecord mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new EventRecord(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("capacity"),
                rs.getInt("overbooking_limit"),
                rs.getInt("reserved_count"),
                rs.getLong("version"));
    }

    private static ReservationResponse mapReservation(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new ReservationResponse(
                rs.getLong("id"),
                rs.getLong("event_id"),
                rs.getString("guest_name"),
                createdAt.toInstant());
    }
}
