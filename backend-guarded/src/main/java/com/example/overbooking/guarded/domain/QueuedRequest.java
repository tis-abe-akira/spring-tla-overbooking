package com.example.overbooking.guarded.domain;

public record QueuedRequest<T>(T payload, ApplicantTier tier, int overtakenCount) {

    public QueuedRequest<T> withIncrementedOvertaken() {
        return new QueuedRequest<>(payload, tier, overtakenCount + 1);
    }
}
