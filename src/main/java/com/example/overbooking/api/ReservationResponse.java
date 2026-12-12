package com.example.overbooking.api;

import com.example.overbooking.domain.Reservation;
import com.example.overbooking.domain.ReservationTier;

import java.time.Instant;

public record ReservationResponse(
        long id,
        long eventId,
        String guestName,
        ReservationTier tier,
        int slotNumber,
        Instant createdAt
) {
    public static ReservationResponse from(Reservation reservation) {
        return new ReservationResponse(
                reservation.id(),
                reservation.eventId(),
                reservation.guestName(),
                reservation.tier(),
                reservation.slotNumber(),
                reservation.createdAt()
        );
    }
}
