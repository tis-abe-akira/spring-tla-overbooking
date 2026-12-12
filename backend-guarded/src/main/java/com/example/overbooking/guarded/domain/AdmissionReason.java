package com.example.overbooking.guarded.domain;

public enum AdmissionReason {
    PREMIUM_AT_HEAD,
    PREMIUM_OVERTAKE,
    STANDARD_NO_PREMIUM_WAITING,
    STANDARD_OVERTAKE_LIMIT_REACHED,
    STANDARD_AHEAD_OF_BLOCKING_STANDARD
}
