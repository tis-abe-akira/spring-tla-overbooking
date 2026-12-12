package com.example.overbooking.domain;

public class CapacityExceededException extends RuntimeException {
    private final long eventId;
    private final ReservationTier tier;
    private final int reservedCount;
    private final int allowedLimit;

    public CapacityExceededException(long eventId, ReservationTier tier, int reservedCount, int allowedLimit) {
        super("Event " + eventId + " has no remaining capacity for tier " + tier
                + " (reserved=" + reservedCount + ", allowedLimit=" + allowedLimit + ")");
        this.eventId = eventId;
        this.tier = tier;
        this.reservedCount = reservedCount;
        this.allowedLimit = allowedLimit;
    }

    public long getEventId() {
        return eventId;
    }

    public ReservationTier getTier() {
        return tier;
    }

    public int getReservedCount() {
        return reservedCount;
    }

    public int getAllowedLimit() {
        return allowedLimit;
    }
}
