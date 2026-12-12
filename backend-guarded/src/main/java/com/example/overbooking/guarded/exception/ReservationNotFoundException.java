package com.example.overbooking.guarded.exception;

public class ReservationNotFoundException extends DomainException {

    public ReservationNotFoundException(long eventId, long reservationId) {
        super(
                OverbookingErrorCode.RESERVATION_NOT_FOUND,
                "Reservation " + reservationId + " was not found for event " + eventId + ".",
                reservationId,
                eventId);
    }
}
