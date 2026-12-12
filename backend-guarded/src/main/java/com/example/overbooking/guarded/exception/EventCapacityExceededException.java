package com.example.overbooking.guarded.exception;

import com.example.overbooking.guarded.domain.ApplicantTier;

public class EventCapacityExceededException extends DomainException {

    public EventCapacityExceededException(long eventId, ApplicantTier tier, int tierLimit) {
        super(
                OverbookingErrorCode.EVENT_CAPACITY_EXCEEDED,
                "Event " + eventId + " has reached the " + tier + " reservation limit (" + tierLimit + ").",
                eventId,
                tier.name(),
                tierLimit);
    }
}
