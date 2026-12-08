package com.example.overbooking.guarded.domain;

public final class OverbookingPolicy {

    private OverbookingPolicy() {}

    public static boolean hasCapacity(EventState state) {
        return state.reservedCount() < state.maxAllowed();
    }

    public static ReservationDecision evaluate(EventState currentState, long expectedVersion, String guestName) {
        if (currentState.version() != expectedVersion) {
            return new ReservationDecision.Conflict(expectedVersion, currentState.version());
        }
        if (!hasCapacity(currentState)) {
            return new ReservationDecision.Full(currentState);
        }
        return new ReservationDecision.Confirmed(currentState.withIncrementedReservation(), guestName);
    }
}
