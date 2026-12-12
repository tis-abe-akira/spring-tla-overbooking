package com.example.overbooking.guarded.domain;

import java.time.Instant;

public record ReservationRecord(
        long id,
        long eventId,
        String guestName,
        ApplicantTier tier,
        ReservationStatus status,
        Instant createdAt,
        Instant cancelledAt) {}
