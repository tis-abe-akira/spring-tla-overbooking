package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;
import java.time.Instant;

public record ReservationConfirmation(
        long id,
        long eventId,
        String guestName,
        ApplicantTier tier,
        Instant createdAt,
        int reservedCount,
        long version,
        int overtakenCount,
        int casRetries,
        long queueWaitMs) {}
