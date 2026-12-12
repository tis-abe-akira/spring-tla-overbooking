package com.example.overbooking.domain;

import java.time.Instant;

public record Reservation(
        long id,
        long eventId,
        String guestName,
        ReservationTier tier,
        int slotNumber,
        Instant createdAt
) {
}
