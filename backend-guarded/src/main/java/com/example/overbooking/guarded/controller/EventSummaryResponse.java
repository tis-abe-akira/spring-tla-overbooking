package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.EventState;

public record EventSummaryResponse(
        long id,
        String name,
        int capacity,
        int overbookingLimit,
        int maxAllowed,
        int reservedCount,
        long version,
        boolean overbooked) {

    public static EventSummaryResponse from(EventState event) {
        return new EventSummaryResponse(
                event.id(),
                event.name(),
                event.capacity(),
                event.overbookingLimit(),
                event.maxAllowed(),
                event.reservedCount(),
                event.version(),
                event.isOverbooked());
    }
}
