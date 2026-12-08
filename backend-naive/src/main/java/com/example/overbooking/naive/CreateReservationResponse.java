package com.example.overbooking.naive;

import java.time.Instant;

public record CreateReservationResponse(
        long id,
        long eventId,
        String guestName,
        Instant createdAt,
        int reservedCount,
        long version) {}
