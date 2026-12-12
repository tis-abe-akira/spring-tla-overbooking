package com.example.overbooking.api;

import com.example.overbooking.domain.ReservationTier;
import com.example.overbooking.service.SimulationService;

import java.util.List;

public record SimulationResponse(
        long eventId,
        int totalRequests,
        int premiumRequests,
        int standardRequests,
        int duplicatePairs,
        int confirmedCount,
        int rejectedCapacityCount,
        int rejectedDuplicateCount,
        int otherErrorCount,
        long durationMs,
        EventDetailResponse eventDetail,
        List<AttemptResponse> attempts
) {
    public static SimulationResponse from(SimulationService.SimulationResult result) {
        List<AttemptResponse> attemptResponses = result.attempts().stream()
                .map(AttemptResponse::from)
                .toList();
        return new SimulationResponse(
                result.eventId(),
                result.totalRequests(),
                result.premiumRequests(),
                result.standardRequests(),
                result.duplicatePairs(),
                result.confirmedCount(),
                result.rejectedCapacityCount(),
                result.rejectedDuplicateCount(),
                result.otherErrorCount(),
                result.durationMs(),
                EventDetailResponse.from(result.eventDetail()),
                attemptResponses
        );
    }

    public record AttemptResponse(
            int requestIndex,
            String guestName,
            ReservationTier tier,
            String outcome,
            int httpStatus,
            String errorCode,
            Integer slotNumber,
            long durationMs
    ) {
        public static AttemptResponse from(SimulationService.AttemptResult attempt) {
            return new AttemptResponse(
                    attempt.requestIndex(),
                    attempt.guestName(),
                    attempt.tier(),
                    attempt.outcome().name(),
                    attempt.httpStatus(),
                    attempt.errorCode(),
                    attempt.slotNumber(),
                    attempt.durationMs()
            );
        }
    }
}
