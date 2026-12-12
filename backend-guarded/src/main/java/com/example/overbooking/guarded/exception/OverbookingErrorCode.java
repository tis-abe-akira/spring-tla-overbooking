package com.example.overbooking.guarded.exception;

import java.net.URI;
import org.slf4j.event.Level;
import org.springframework.http.HttpStatus;

public enum OverbookingErrorCode {
    EVENT_NOT_FOUND(
            "EVENT_NOT_FOUND",
            HttpStatus.NOT_FOUND,
            URI.create("urn:overbooking:event-not-found"),
            "error.overbooking.event_not_found",
            Level.WARN),
    VALIDATION_ERROR(
            "VALIDATION_ERROR",
            HttpStatus.BAD_REQUEST,
            URI.create("urn:overbooking:validation-error"),
            "error.overbooking.validation_error",
            Level.WARN),
    EVENT_CAPACITY_EXCEEDED(
            "EVENT_CAPACITY_EXCEEDED",
            HttpStatus.CONFLICT,
            URI.create("urn:overbooking:capacity-exceeded"),
            "error.overbooking.capacity_exceeded",
            Level.INFO),
    DUPLICATE_RESERVATION(
            "DUPLICATE_RESERVATION",
            HttpStatus.CONFLICT,
            URI.create("urn:overbooking:duplicate-reservation"),
            "error.overbooking.duplicate_reservation",
            Level.WARN),
    OPTIMISTIC_LOCK_CONFLICT(
            "OPTIMISTIC_LOCK_CONFLICT",
            HttpStatus.CONFLICT,
            URI.create("urn:overbooking:optimistic-lock-conflict"),
            "error.overbooking.optimistic_lock_conflict",
            Level.WARN),
    RESERVATION_NOT_FOUND(
            "RESERVATION_NOT_FOUND",
            HttpStatus.NOT_FOUND,
            URI.create("urn:overbooking:reservation-not-found"),
            "error.overbooking.reservation_not_found",
            Level.WARN),
    RESERVATION_ALREADY_CANCELLED(
            "RESERVATION_ALREADY_CANCELLED",
            HttpStatus.CONFLICT,
            URI.create("urn:overbooking:reservation-already-cancelled"),
            "error.overbooking.reservation_already_cancelled",
            Level.WARN);

    private final String code;
    private final HttpStatus httpStatus;
    private final URI problemType;
    private final String messageKey;
    private final Level logLevel;

    OverbookingErrorCode(String code, HttpStatus httpStatus, URI problemType, String messageKey, Level logLevel) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.problemType = problemType;
        this.messageKey = messageKey;
        this.logLevel = logLevel;
    }

    public String code() {
        return code;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public URI problemType() {
        return problemType;
    }

    public String messageKey() {
        return messageKey;
    }

    public String titleKey() {
        return messageKey + ".title";
    }

    public String detailKey() {
        return messageKey + ".detail";
    }

    public Level logLevel() {
        return logLevel;
    }
}
