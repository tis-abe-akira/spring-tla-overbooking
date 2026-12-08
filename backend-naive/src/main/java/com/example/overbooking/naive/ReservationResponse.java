package com.example.overbooking.naive;

import java.time.Instant;

public record ReservationResponse(
        long id,
        long eventId,
        String guestName,
        Instant createdAt) {}
