package com.example.overbooking.guarded.exception;

import java.net.URI;
import org.springframework.http.HttpStatus;

public class EventCapacityExceededException extends DomainException {

    public EventCapacityExceededException(long eventId, int maxAllowed) {
        super(
                HttpStatus.CONFLICT,
                URI.create("urn:overbooking:capacity-exceeded"),
                "Event capacity exceeded",
                "EVENT_CAPACITY_EXCEEDED",
                "Event " + eventId + " has reached its maximum allowed reservations (" + maxAllowed + ").");
    }
}
