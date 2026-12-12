package com.example.overbooking.api;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record SimulateRequest(
        @Min(value = 1, message = "totalRequests must be at least 1")
        @Max(value = 5000, message = "totalRequests must not exceed 5000")
        Integer totalRequests,

        @Min(value = 0, message = "premiumRatioPercent must be between 0 and 100")
        @Max(value = 100, message = "premiumRatioPercent must be between 0 and 100")
        Integer premiumRatioPercent,

        @Min(value = 0, message = "duplicatePairs must be >= 0")
        Integer duplicatePairs,

        Boolean resetBeforeRun
) {
    public static SimulateRequest defaults() {
        return new SimulateRequest(200, 5, 10, true);
    }

    public int resolvedTotalRequests() {
        return totalRequests == null ? 200 : totalRequests;
    }

    public int resolvedPremiumRatioPercent() {
        return premiumRatioPercent == null ? 5 : premiumRatioPercent;
    }

    public int resolvedDuplicatePairs() {
        return duplicatePairs == null ? 10 : duplicatePairs;
    }

    public boolean resolvedResetBeforeRun() {
        return resetBeforeRun == null || resetBeforeRun;
    }

    @AssertTrue(message = "duplicatePairs * 2 must not exceed totalRequests")
    public boolean isDuplicatePairsWithinTotal() {
        return (long) resolvedDuplicatePairs() * 2L <= resolvedTotalRequests();
    }
}
