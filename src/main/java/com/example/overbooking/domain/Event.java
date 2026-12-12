package com.example.overbooking.domain;

public record Event(
        long id,
        String name,
        int capacity,
        int overbookingLimit,
        int reservedCount,
        long version
) {
    public int maxAllowed() {
        return capacity + overbookingLimit;
    }

    public boolean isOverbooked() {
        return reservedCount > capacity;
    }
}
