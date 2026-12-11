package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;

public record SimulationAttempt(
        int requestIndex,
        String guestName,
        ApplicantTier tier,
        SimulationAttemptOutcome outcome,
        int httpStatus,
        String errorCode,
        String detail,
        Long reservationId,
        Integer reservedCountAfter,
        Long versionAfter,
        int overtakenCount,
        int casRetries,
        long queueWaitMs,
        long durationMs) {}
