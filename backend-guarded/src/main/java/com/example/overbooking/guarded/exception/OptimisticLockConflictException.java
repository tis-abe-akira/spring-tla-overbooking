package com.example.overbooking.guarded.exception;

public class OptimisticLockConflictException extends DomainException {

    public OptimisticLockConflictException(long eventId, long expectedVersion) {
        super(
                OverbookingErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                "Concurrent update detected for event "
                        + eventId
                        + " at expected version "
                        + expectedVersion
                        + ". Retry the reservation.",
                eventId,
                expectedVersion);
    }
}
