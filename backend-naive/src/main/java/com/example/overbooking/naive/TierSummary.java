package com.example.overbooking.naive;

public record TierSummary(
        int total,
        int confirmed,
        int duplicateRejected,
        int capacityRejected,
        int conflictRejected,
        double avgWaitMs) {}
