package com.example.overbooking.naive;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
        int standardConfirmedCount,
        int premiumConfirmedCount,
        int duplicateGuestCount,
        int bufferViolationsCount,
        List<ReservationResponse> reservations) {

    public static EventDetailResponse from(EventRecord event, List<ReservationResponse> reservations) {
        int maxAllowed = event.maxAllowed();
        int actualReservationCount = reservations.size();
        boolean overbooked = event.reservedCount() > maxAllowed || actualReservationCount > maxAllowed;
        boolean countConsistent = event.reservedCount() == actualReservationCount;

        int standardConfirmedCount = 0;
        int premiumConfirmedCount = 0;
        int bufferViolationsCount = 0;
        Map<String, Integer> countsByGuest = new HashMap<>();

        for (int i = 0; i < reservations.size(); i++) {
            ReservationResponse reservation = reservations.get(i);
            if (reservation.tier() == ApplicantTier.PREMIUM) {
                premiumConfirmedCount++;
            } else {
                standardConfirmedCount++;
                if (i >= event.capacity()) {
                    bufferViolationsCount++;
                }
            }
            countsByGuest.merge(reservation.guestName(), 1, Integer::sum);
        }

        int duplicateGuestCount = 0;
        for (int count : countsByGuest.values()) {
            if (count >= 2) {
                duplicateGuestCount++;
            }
        }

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
                standardConfirmedCount,
                premiumConfirmedCount,
                duplicateGuestCount,
                bufferViolationsCount,
                reservations);
    }
}
