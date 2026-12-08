package com.example.overbooking.guarded.exception;

import java.net.URI;
import org.springframework.http.HttpStatus;

public class EventNotFoundException extends DomainException {

    public EventNotFoundException(long eventId) {
        super(
                HttpStatus.NOT_FOUND,
                URI.create("urn:overbooking:event-not-found"),
                "Event not found",
                "EVENT_NOT_FOUND",
                "Event " + eventId + " was not found.");
    }
}
