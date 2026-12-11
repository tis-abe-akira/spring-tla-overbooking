package com.example.overbooking.guarded.service;

public record SimulationSpec(int totalRequests, int premiumRatioPercent, int duplicatePairs, boolean resetBeforeRun) {}
