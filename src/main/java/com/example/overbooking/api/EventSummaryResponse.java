package com.example.overbooking.api;

import com.example.overbooking.domain.Event;

public record EventSummaryResponse(
        long id,
        String name,
        int capacity,
        int overbookingLimit,
        int maxAllowed,
        int reservedCount,
        long version,
        boolean overbooked
) {
    public static EventSummaryResponse from(Event event) {
        return new EventSummaryResponse(
                event.id(),
                event.name(),
                event.capacity(),
                event.overbookingLimit(),
                event.maxAllowed(),
                event.reservedCount(),
                event.version(),
                event.isOverbooked()
        );
    }
}
