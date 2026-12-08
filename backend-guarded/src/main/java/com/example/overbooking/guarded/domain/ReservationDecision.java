package com.example.overbooking.guarded.domain;

public sealed interface ReservationDecision
        permits ReservationDecision.Confirmed, ReservationDecision.Full, ReservationDecision.Conflict {

    record Confirmed(EventState nextState, String guestName) implements ReservationDecision {}

    record Full(EventState currentState) implements ReservationDecision {}

    record Conflict(long expectedVersion, long actualVersion) implements ReservationDecision {}
}
