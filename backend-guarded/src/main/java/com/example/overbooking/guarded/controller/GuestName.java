package com.example.overbooking.guarded.controller;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = GuestNameValidator.class)
public @interface GuestName {

    String message() default "guestName must not be blank";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
