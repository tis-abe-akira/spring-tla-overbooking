package com.example.overbooking.domain;

public class ReservationNotFoundException extends RuntimeException {
    private final long eventId;
    private final long reservationId;

    public ReservationNotFoundException(long eventId, long reservationId) {
        super("Reservation " + reservationId + " not found for event " + eventId);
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
