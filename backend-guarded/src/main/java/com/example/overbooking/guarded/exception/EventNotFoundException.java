package com.example.overbooking.guarded.exception;

public class EventNotFoundException extends DomainException {

    public EventNotFoundException(long eventId) {
        super(OverbookingErrorCode.EVENT_NOT_FOUND, "Event " + eventId + " was not found.", eventId);
    }
}
