package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.domain.OverbookingPolicy;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class GuestNameValidator implements ConstraintValidator<GuestName, String> {

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return !OverbookingPolicy.isBlankGuestName(value);
    }
}
