package com.example.overbooking.domain;

import java.time.Instant;

public record Reservation(
        long id,
        long eventId,
        String guestName,
        ReservationTier tier,
        int slotNumber,
        ReservationStatus status,
        Instant createdAt,
        Instant cancelledAt
) {
    /** Returns a cancelled copy of this reservation with the given cancellation timestamp. */
    public Reservation cancel(Instant cancelledAt) {
        return new Reservation(
                id,
                eventId,
                guestName,
                tier,
                slotNumber,
                ReservationStatus.CANCELLED,
                createdAt,
                cancelledAt
        );
    }
}
