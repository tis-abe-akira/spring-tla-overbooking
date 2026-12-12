package com.example.overbooking.domain;

public class DuplicateReservationException extends RuntimeException {
    private final long eventId;
    private final String guestName;

    public DuplicateReservationException(long eventId, String guestName) {
        super("Guest '" + guestName + "' already holds a reservation for event " + eventId);
        this.eventId = eventId;
        this.guestName = guestName;
    }

    public long getEventId() {
        return eventId;
    }

    public String getGuestName() {
        return guestName;
    }
}
