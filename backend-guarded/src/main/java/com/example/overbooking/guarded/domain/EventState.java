package com.example.overbooking.guarded.domain;

public record EventState(long id, String name, int capacity, int overbookingLimit, int reservedCount, long version) {

    public int maxAllowed() {
        return capacity + overbookingLimit;
    }

    public int tierLimit(ApplicantTier tier) {
        return switch (tier) {
            case PREMIUM -> maxAllowed();
            case STANDARD -> capacity;
        };
    }

    public boolean isOverbooked() {
        return reservedCount > maxAllowed();
    }

    public EventState withIncrementedReservation() {
        return new EventState(id, name, capacity, overbookingLimit, reservedCount + 1, version + 1);
    }

    public EventState withDecrementedReservation() {
        return new EventState(id, name, capacity, overbookingLimit, reservedCount - 1, version + 1);
    }
}
