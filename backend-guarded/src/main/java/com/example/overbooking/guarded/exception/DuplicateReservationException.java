package com.example.overbooking.guarded.exception;

public class DuplicateReservationException extends DomainException {

    public DuplicateReservationException(long eventId, String guestName) {
        super(
                OverbookingErrorCode.DUPLICATE_RESERVATION,
                "Guest '" + guestName + "' already holds a reservation for event " + eventId + ".",
                guestName,
                eventId);
    }
}
