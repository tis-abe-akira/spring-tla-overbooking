package com.example.overbooking.api;

import com.example.overbooking.domain.ReservationTier;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ReservationRequest(
        @NotBlank(message = "guestName must not be blank")
        @Size(max = 255, message = "guestName must not exceed 255 characters")
        String guestName,
        ReservationTier tier
) {
    public String normalizedGuestName() {
        return guestName.trim();
    }

    public ReservationTier resolvedTier() {
        return ReservationTier.orDefault(tier);
    }
}
