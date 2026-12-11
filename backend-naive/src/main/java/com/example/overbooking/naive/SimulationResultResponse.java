package com.example.overbooking.naive;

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
        TierSummary premiumSummary,
        TierSummary standardSummary,
        EventDetailResponse event,
        List<SimulationAttemptResult> attempts) {}
