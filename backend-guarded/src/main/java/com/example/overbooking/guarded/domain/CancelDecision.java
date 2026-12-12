package com.example.overbooking.guarded.domain;

public sealed interface CancelDecision
        permits CancelDecision.Cancelled, CancelDecision.AlreadyCancelled, CancelDecision.Conflict {

    record Cancelled(EventState nextState, ReservationRecord reservation) implements CancelDecision {}

    record AlreadyCancelled(long reservationId) implements CancelDecision {}

    record Conflict(long expectedVersion, long actualVersion) implements CancelDecision {}
}
