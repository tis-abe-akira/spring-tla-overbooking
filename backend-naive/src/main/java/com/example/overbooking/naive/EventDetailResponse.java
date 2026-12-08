package com.example.overbooking.naive;

import java.util.List;

public record EventDetailResponse(
        long id,
        String name,
        int capacity,
        int overbookingLimit,
        int maxAllowed,
        int reservedCount,
        int actualReservationCount,
        long version,
        boolean overbooked,
        boolean countConsistent,
        List<ReservationResponse> reservations) {

    public static EventDetailResponse from(EventRecord event, List<ReservationResponse> reservations) {
        int maxAllowed = event.maxAllowed();
        int actualReservationCount = reservations.size();
        boolean overbooked = event.reservedCount() > maxAllowed || actualReservationCount > maxAllowed;
        boolean countConsistent = event.reservedCount() == actualReservationCount;
        return new EventDetailResponse(
                event.id(),
                event.name(),
                event.capacity(),
                event.overbookingLimit(),
                maxAllowed,
                event.reservedCount(),
                actualReservationCount,
                event.version(),
                overbooked,
                countConsistent,
                reservations);
    }
}
