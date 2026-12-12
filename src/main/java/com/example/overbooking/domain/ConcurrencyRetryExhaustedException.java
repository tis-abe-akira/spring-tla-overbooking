package com.example.overbooking.domain;

public class ConcurrencyRetryExhaustedException extends RuntimeException {
    private final long eventId;
    private final int maxRetries;

    public ConcurrencyRetryExhaustedException(long eventId, int maxRetries) {
        super("Reservation for event " + eventId + " failed after " + maxRetries + " optimistic lock retries");
        this.eventId = eventId;
        this.maxRetries = maxRetries;
    }

    public long getEventId() {
        return eventId;
    }

    public int getMaxRetries() {
        return maxRetries;
    }
}
