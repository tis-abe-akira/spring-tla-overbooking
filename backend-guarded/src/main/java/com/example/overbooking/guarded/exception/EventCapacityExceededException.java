package com.example.overbooking.guarded.exception;

import com.example.overbooking.guarded.domain.ApplicantTier;
import java.net.URI;
import org.springframework.http.HttpStatus;

public class EventCapacityExceededException extends DomainException {

    public EventCapacityExceededException(long eventId, int maxAllowed) {
        super(
                HttpStatus.CONFLICT,
                URI.create("urn:overbooking:capacity-exceeded"),
                "Event capacity exceeded",
                "EVENT_CAPACITY_EXCEEDED",
                "Event " + eventId + " has reached its maximum allowed reservations (" + maxAllowed + ").");
    }

    public EventCapacityExceededException(long eventId, ApplicantTier tier, int tierLimit) {
        super(
                HttpStatus.CONFLICT,
                URI.create("urn:overbooking:capacity-exceeded"),
                "Event capacity exceeded",
                "EVENT_CAPACITY_EXCEEDED",
                "Event " + eventId + " has reached the " + tier + " reservation limit (" + tierLimit + ").");
    }
}
