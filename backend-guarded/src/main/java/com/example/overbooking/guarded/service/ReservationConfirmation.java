package com.example.overbooking.guarded.service;

import java.time.Instant;

public record ReservationConfirmation(
        long id, long eventId, String guestName, Instant createdAt, int reservedCount, long version) {}
