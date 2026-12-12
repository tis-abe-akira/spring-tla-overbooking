package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ApplicantTier;

public record CreateReservationRequest(@GuestName String guestName, ApplicantTier tier) {

    public CreateReservationRequest(String guestName) {
        this(guestName, ApplicantTier.STANDARD);
    }

    public ApplicantTier resolvedTier() {
        return tier == null ? ApplicantTier.STANDARD : tier;
    }
}
