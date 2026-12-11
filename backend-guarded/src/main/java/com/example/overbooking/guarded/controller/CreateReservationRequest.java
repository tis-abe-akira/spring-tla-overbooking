package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.ApplicantTier;
import jakarta.validation.constraints.NotBlank;

public record CreateReservationRequest(
        @NotBlank(message = "guestName must not be blank") String guestName, ApplicantTier tier) {

    public CreateReservationRequest(String guestName) {
        this(guestName, ApplicantTier.STANDARD);
    }

    public ApplicantTier resolvedTier() {
        return tier == null ? ApplicantTier.STANDARD : tier;
    }
}
