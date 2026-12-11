package com.example.overbooking.guarded.service;

import java.util.List;

public record SimulationResult(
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
        EventDetail event,
        List<SimulationAttempt> attempts) {}
