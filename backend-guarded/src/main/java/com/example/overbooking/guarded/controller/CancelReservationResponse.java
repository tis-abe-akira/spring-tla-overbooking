package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.ReservationStatus;
import com.example.overbooking.guarded.service.CancelConfirmation;
import java.time.Instant;

public record CancelReservationResponse(
        long id,
        long eventId,
        String guestName,
        ApplicantTier tier,
        ReservationStatus status,
        Instant createdAt,
        Instant cancelledAt,
        int reservedCount,
        long version,
        int casRetries) {

    public static CancelReservationResponse from(CancelConfirmation confirmation) {
        return new CancelReservationResponse(
                confirmation.id(),
                confirmation.eventId(),
                confirmation.guestName(),
                confirmation.tier(),
                confirmation.status(),
                confirmation.createdAt(),
                confirmation.cancelledAt(),
                confirmation.reservedCount(),
                confirmation.version(),
                confirmation.casRetries());
    }
}
