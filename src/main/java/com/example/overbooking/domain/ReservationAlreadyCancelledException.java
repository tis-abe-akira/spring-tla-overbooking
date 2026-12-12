package com.example.overbooking.domain;

public class ReservationAlreadyCancelledException extends RuntimeException {
    private final long eventId;
    private final long reservationId;

    public ReservationAlreadyCancelledException(long eventId, long reservationId) {
        super("Reservation " + reservationId + " for event " + eventId + " is already cancelled");
        this.eventId = eventId;
        this.reservationId = reservationId;
    }

    public long getEventId() {
        return eventId;
    }

    public long getReservationId() {
        return reservationId;
    }
}
