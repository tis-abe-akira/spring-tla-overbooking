package com.example.overbooking.guarded.domain;

public sealed interface ReservationDecision
        permits ReservationDecision.Confirmed,
                ReservationDecision.Duplicate,
                ReservationDecision.Full,
                ReservationDecision.Conflict {

    record Confirmed(EventState nextState, String guestName, ApplicantTier tier) implements ReservationDecision {}

    record Duplicate(String guestName) implements ReservationDecision {}

    record Full(EventState currentState, ApplicantTier tier) implements ReservationDecision {}

    record Conflict(long expectedVersion, long actualVersion) implements ReservationDecision {}
}
