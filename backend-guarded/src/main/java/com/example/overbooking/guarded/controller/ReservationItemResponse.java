package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ReservationRecord;
import java.time.Instant;

public record ReservationItemResponse(long id, long eventId, String guestName, Instant createdAt) {

    public static ReservationItemResponse from(ReservationRecord record) {
        return new ReservationItemResponse(record.id(), record.eventId(), record.guestName(), record.createdAt());
    }
}
