package com.example.overbooking.guarded.exception;

public class ReservationAlreadyCancelledException extends DomainException {

    public ReservationAlreadyCancelledException(long eventId, long reservationId) {
        super(
                OverbookingErrorCode.RESERVATION_ALREADY_CANCELLED,
                "Reservation " + reservationId + " for event " + eventId + " is already cancelled.",
                reservationId,
                eventId);
    }
}
