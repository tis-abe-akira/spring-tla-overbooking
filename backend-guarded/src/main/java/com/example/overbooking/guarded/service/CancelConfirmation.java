package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.ReservationStatus;
import java.time.Instant;

public record CancelConfirmation(
        long id,
        long eventId,
        String guestName,
        ApplicantTier tier,
        ReservationStatus status,
        Instant createdAt,
        Instant cancelledAt,
        int reservedCount,
        long version,
        int casRetries) {}
