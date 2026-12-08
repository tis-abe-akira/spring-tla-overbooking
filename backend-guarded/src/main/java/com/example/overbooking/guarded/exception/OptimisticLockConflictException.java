package com.example.overbooking.guarded.exception;

import java.net.URI;
import org.springframework.http.HttpStatus;

public class OptimisticLockConflictException extends DomainException {

    public OptimisticLockConflictException(long eventId, long expectedVersion) {
        super(
                HttpStatus.CONFLICT,
                URI.create("urn:overbooking:optimistic-lock-conflict"),
                "Optimistic lock conflict",
                "OPTIMISTIC_LOCK_CONFLICT",
                "Concurrent update detected for event "
                        + eventId
                        + " at expected version "
                        + expectedVersion
                        + ". Retry the reservation.");
    }
}
