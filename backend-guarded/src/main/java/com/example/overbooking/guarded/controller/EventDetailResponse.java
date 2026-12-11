package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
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
        int standardConfirmedCount,
        int premiumConfirmedCount,
        int duplicateGuestCount,
        int bufferViolationsCount,
        List<ReservationItemResponse> reservations) {

    public static EventDetailResponse from(EventDetail detail) {
        EventState event = detail.event();
        List<ReservationRecord> records = detail.reservations();
        List<ReservationItemResponse> items =
                records.stream().map(ReservationItemResponse::from).toList();
        int actualCount = items.size();
        boolean overbooked = event.isOverbooked() || actualCount > event.maxAllowed();
        int standardConfirmedCount = (int)
                records.stream().filter(r -> r.tier() == ApplicantTier.STANDARD).count();
        int premiumConfirmedCount = (int)
                records.stream().filter(r -> r.tier() == ApplicantTier.PREMIUM).count();
        int duplicateGuestCount = OverbookingPolicy.countDuplicateGuests(records);
        int bufferViolationsCount = OverbookingPolicy.countBufferViolations(event.capacity(), records);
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
                standardConfirmedCount,
                premiumConfirmedCount,
                duplicateGuestCount,
                bufferViolationsCount,
                items);
    }
}
