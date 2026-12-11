package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.service.SimulationAttempt;
import com.example.overbooking.guarded.service.SimulationAttemptOutcome;
import com.example.overbooking.guarded.service.SimulationResult;
import com.example.overbooking.guarded.service.TierSummary;
import java.util.List;

public record SimulationResultResponse(
        long eventId,
        int totalRequests,
        int premiumRequests,
        int standardRequests,
        int duplicatePairs,
        double totalDurationMs,
        int maxOvertakesObserved,
        int totalCasRetries,
        TierSummaryResponse premiumSummary,
        TierSummaryResponse standardSummary,
        EventDetailResponse event,
        List<SimulationAttemptResponse> attempts) {

    public record TierSummaryResponse(
            int total,
            int confirmed,
            int duplicateRejected,
            int capacityRejected,
            int conflictRejected,
            double avgWaitMs) {

        public static TierSummaryResponse from(TierSummary summary) {
            return new TierSummaryResponse(
                    summary.total(),
                    summary.confirmed(),
                    summary.duplicateRejected(),
                    summary.capacityRejected(),
                    summary.conflictRejected(),
                    summary.avgWaitMs());
        }
    }

    public record SimulationAttemptResponse(
            int requestIndex,
            String guestName,
            ApplicantTier tier,
            SimulationAttemptOutcome outcome,
            int httpStatus,
            String errorCode,
            Long reservationId,
            int overtakenCount,
            int casRetries,
            double queueWaitMs,
            double durationMs,
            String detail) {

        public static SimulationAttemptResponse from(SimulationAttempt attempt) {
            return new SimulationAttemptResponse(
                    attempt.requestIndex(),
                    attempt.guestName(),
                    attempt.tier(),
                    attempt.outcome(),
                    attempt.httpStatus(),
                    attempt.errorCode(),
                    attempt.reservationId(),
                    attempt.overtakenCount(),
                    attempt.casRetries(),
                    attempt.queueWaitMs(),
                    attempt.durationMs(),
                    attempt.detail());
        }
    }

    public static SimulationResultResponse from(SimulationResult result) {
        return new SimulationResultResponse(
                result.eventId(),
                result.totalRequests(),
                result.premiumRequests(),
                result.standardRequests(),
                result.duplicatePairs(),
                result.totalDurationMs(),
                result.maxOvertakesObserved(),
                result.totalCasRetries(),
                TierSummaryResponse.from(result.premiumSummary()),
                TierSummaryResponse.from(result.standardSummary()),
                EventDetailResponse.from(result.event()),
                result.attempts().stream().map(SimulationAttemptResponse::from).toList());
    }
}
