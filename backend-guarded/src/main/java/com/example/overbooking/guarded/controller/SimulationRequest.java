package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.service.SimulationSpec;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record SimulationRequest(
        @Min(value = 1, message = "totalRequests must be at least 1")
        @Max(value = 500, message = "totalRequests must be at most 500")
        Integer totalRequests,

        @Min(value = 0, message = "premiumRatioPercent must be between 0 and 100")
        @Max(value = 100, message = "premiumRatioPercent must be between 0 and 100")
        Integer premiumRatioPercent,

        @Min(value = 0, message = "duplicatePairs must be at least 0")
        @Max(value = 250, message = "duplicatePairs must be at most 250")
        Integer duplicatePairs,

        Boolean resetBeforeRun) {

    public static final int DEFAULT_TOTAL_REQUESTS = 200;
    public static final int DEFAULT_PREMIUM_RATIO_PERCENT = 5;
    public static final int DEFAULT_DUPLICATE_PAIRS = 10;
    public static final boolean DEFAULT_RESET_BEFORE_RUN = true;

    public SimulationSpec toSpec() {
        int resolvedTotal = totalRequests == null ? DEFAULT_TOTAL_REQUESTS : totalRequests;
        int resolvedPremium = premiumRatioPercent == null ? DEFAULT_PREMIUM_RATIO_PERCENT : premiumRatioPercent;
        int resolvedDuplicates = duplicatePairs == null ? DEFAULT_DUPLICATE_PAIRS : duplicatePairs;
        boolean resolvedReset = resetBeforeRun == null ? DEFAULT_RESET_BEFORE_RUN : resetBeforeRun;
        return new SimulationSpec(resolvedTotal, resolvedPremium, resolvedDuplicates, resolvedReset);
    }

    public static SimulationSpec defaultSpec() {
        return new SimulationSpec(
                DEFAULT_TOTAL_REQUESTS,
                DEFAULT_PREMIUM_RATIO_PERCENT,
                DEFAULT_DUPLICATE_PAIRS,
                DEFAULT_RESET_BEFORE_RUN);
    }
}
