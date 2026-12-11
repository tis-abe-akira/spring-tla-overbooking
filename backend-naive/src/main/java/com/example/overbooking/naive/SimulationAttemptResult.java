package com.example.overbooking.naive;

public record SimulationAttemptResult(
        int requestIndex,
        String guestName,
        ApplicantTier tier,
        String outcome,
        int httpStatus,
        String errorCode,
        Long reservationId,
        int overtakenCount,
        int casRetries,
        double queueWaitMs,
        double durationMs,
        String detail) {}
