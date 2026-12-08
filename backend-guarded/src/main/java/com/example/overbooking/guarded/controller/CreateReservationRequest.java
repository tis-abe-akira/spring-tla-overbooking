package com.example.overbooking.guarded.controller;

import jakarta.validation.constraints.NotBlank;

public record CreateReservationRequest(
        @NotBlank(message = "guestName must not be blank") String guestName) {}
