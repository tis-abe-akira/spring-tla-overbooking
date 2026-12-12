package com.example.overbooking.domain;

public enum ReservationTier {
    STANDARD,
    PREMIUM;

    public int allowedLimit(int capacity, int overbookingLimit) {
        return switch (this) {
            case STANDARD -> capacity;
            case PREMIUM -> capacity + overbookingLimit;
        };
    }

    public boolean canReserve(int reservedCount, int capacity, int overbookingLimit) {
        return reservedCount < allowedLimit(capacity, overbookingLimit);
    }

    public static ReservationTier orDefault(ReservationTier tier) {
        return tier == null ? STANDARD : tier;
    }
}
