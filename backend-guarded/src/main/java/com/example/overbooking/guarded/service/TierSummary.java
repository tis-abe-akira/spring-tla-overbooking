package com.example.overbooking.guarded.service;

public record TierSummary(
        int total,
        int confirmed,
        int duplicateRejected,
        int capacityRejected,
        int conflictRejected,
        double avgWaitMs) {}
