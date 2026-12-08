package com.example.overbooking.naive;

public record EventRecord(
        long id,
        String name,
        int capacity,
        int overbookingLimit,
        int reservedCount,
        long version) {

    public int maxAllowed() {
        return capacity + overbookingLimit;
    }
}
