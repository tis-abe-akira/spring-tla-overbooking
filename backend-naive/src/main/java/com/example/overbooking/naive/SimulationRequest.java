package com.example.overbooking.naive;

public record SimulationRequest(
        Integer totalRequests,
        Integer premiumRatioPercent,
        Integer duplicatePairs,
        Boolean resetBeforeRun) {}
