package com.example.overbooking.domain;

public class EventNotFoundException extends RuntimeException {
    private final long eventId;

    public EventNotFoundException(long eventId) {
        super("Event not found: " + eventId);
        this.eventId = eventId;
    }

    public long getEventId() {
        return eventId;
    }
}
