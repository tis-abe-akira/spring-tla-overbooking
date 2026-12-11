package com.example.overbooking.naive;

import java.time.Instant;

public record CreateReservationResponse(
        long id,
        long eventId,
        String guestName,
        ApplicantTier tier,
        Instant createdAt,
        int reservedCount,
        long version,
        int overtakenCount,
        int casRetries,
        double queueWaitMs) {}
