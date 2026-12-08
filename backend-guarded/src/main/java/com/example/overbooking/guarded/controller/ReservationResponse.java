package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.service.ReservationConfirmation;
import java.time.Instant;

public record ReservationResponse(
        long id, long eventId, String guestName, Instant createdAt, int reservedCount, long version) {

    public static ReservationResponse from(ReservationConfirmation confirmation) {
        return new ReservationResponse(
                confirmation.id(),
                confirmation.eventId(),
                confirmation.guestName(),
                confirmation.createdAt(),
                confirmation.reservedCount(),
                confirmation.version());
    }
}
