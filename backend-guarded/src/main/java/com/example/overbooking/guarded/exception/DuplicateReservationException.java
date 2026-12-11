package com.example.overbooking.guarded.exception;

import java.net.URI;
import org.springframework.http.HttpStatus;

public class DuplicateReservationException extends DomainException {

    public DuplicateReservationException(long eventId, String guestName) {
        super(
                HttpStatus.CONFLICT,
                URI.create("urn:overbooking:duplicate-reservation"),
                "Duplicate reservation",
                "DUPLICATE_RESERVATION",
                "Guest '" + guestName + "' already holds a reservation for event " + eventId + ".");
    }
}
