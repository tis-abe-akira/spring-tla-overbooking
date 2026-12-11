package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.service.ReservationConfirmation;
import java.time.Instant;

public record ReservationResponse(
        long id,
        long eventId,
        String guestName,
        ApplicantTier tier,
        Instant createdAt,
        int reservedCount,
        long version,
        int overtakenCount,
        int casRetries,
        long queueWaitMs) {

    public static ReservationResponse from(ReservationConfirmation confirmation) {
        return new ReservationResponse(
                confirmation.id(),
                confirmation.eventId(),
                confirmation.guestName(),
                confirmation.tier(),
                confirmation.createdAt(),
                confirmation.reservedCount(),
                confirmation.version(),
                confirmation.overtakenCount(),
                confirmation.casRetries(),
                confirmation.queueWaitMs());
    }
}
