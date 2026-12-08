package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.service.EventDetail;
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
        List<ReservationItemResponse> reservations) {

    public static EventDetailResponse from(EventDetail detail) {
        EventState event = detail.event();
        List<ReservationItemResponse> items = detail.reservations().stream()
                .map(ReservationItemResponse::from)
                .toList();
        int actualCount = items.size();
        boolean overbooked = event.isOverbooked() || actualCount > event.maxAllowed();
        return new EventDetailResponse(
                event.id(),
                event.name(),
                event.capacity(),
                event.overbookingLimit(),
                event.maxAllowed(),
                event.reservedCount(),
                actualCount,
                event.version(),
                overbooked,
                event.reservedCount() == actualCount,
                items);
    }
}
