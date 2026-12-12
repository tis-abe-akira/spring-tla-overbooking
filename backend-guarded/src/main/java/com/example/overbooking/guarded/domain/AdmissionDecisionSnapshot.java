package com.example.overbooking.guarded.domain;

public record AdmissionDecisionSnapshot(
        ApplicantTier tier,
        AdmissionReason reason,
        int selectedIndex,
        int queueDepthBefore,
        int waitingPremiumBefore,
        int waitingStandardBefore,
        boolean blockingStandardWaiting,
        int overtakenCount,
        int overtakenByThisAdmission,
        int maxOvertakes) {}
