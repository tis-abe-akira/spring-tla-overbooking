package com.example.overbooking.api;

import com.example.overbooking.domain.Event;
import com.example.overbooking.service.EventService;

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
        int standardConfirmedCount,
        int premiumConfirmedCount,
        int duplicateGuestCount,
        int bufferViolationsCount,
        List<ReservationResponse> reservations
) {
    public static EventDetailResponse from(EventService.EventDetailSnapshot snapshot) {
        Event event = snapshot.event();
        List<ReservationResponse> reservationResponses = snapshot.reservations().stream()
                .map(ReservationResponse::from)
                .toList();
        return new EventDetailResponse(
                event.id(),
                event.name(),
                event.capacity(),
                event.overbookingLimit(),
                event.maxAllowed(),
                event.reservedCount(),
                snapshot.actualReservationCount(),
                event.version(),
                event.isOverbooked(),
                snapshot.countConsistent(),
                snapshot.standardConfirmedCount(),
                snapshot.premiumConfirmedCount(),
                snapshot.duplicateGuestCount(),
                snapshot.bufferViolationsCount(),
                reservationResponses
        );
    }
}
