package com.example.overbooking.api;

import com.example.overbooking.domain.CapacityExceededException;
import com.example.overbooking.domain.ConcurrencyRetryExhaustedException;
import com.example.overbooking.domain.DuplicateReservationException;
import com.example.overbooking.domain.EventNotFoundException;
import com.example.overbooking.domain.ReservationAlreadyCancelledException;
import com.example.overbooking.domain.ReservationNotFoundException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;
import java.util.stream.Collectors;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GlobalExceptionHandler {

    private static final String PROBLEM_BASE_URI = "https://example.com/problems/";

    @ExceptionHandler(EventNotFoundException.class)
    public ProblemDetail handleEventNotFound(EventNotFoundException ex) {
        return problem(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "event-not-found", "Event Not Found", ex.getMessage());
    }

    @ExceptionHandler(ReservationNotFoundException.class)
    public ProblemDetail handleReservationNotFound(ReservationNotFoundException ex) {
        return problem(
                HttpStatus.NOT_FOUND,
                "RESERVATION_NOT_FOUND",
                "reservation-not-found",
                "Reservation Not Found",
                ex.getMessage()
        );
    }

    @ExceptionHandler(ReservationAlreadyCancelledException.class)
    public ProblemDetail handleReservationAlreadyCancelled(ReservationAlreadyCancelledException ex) {
        return problem(
                HttpStatus.CONFLICT,
                "RESERVATION_ALREADY_CANCELLED",
                "reservation-already-cancelled",
                "Reservation Already Cancelled",
                ex.getMessage()
        );
    }

    @ExceptionHandler(DuplicateReservationException.class)
    public ProblemDetail handleDuplicateReservation(DuplicateReservationException ex) {
        return problem(
                HttpStatus.CONFLICT,
                "DUPLICATE_RESERVATION",
                "duplicate-reservation",
                "Duplicate Reservation",
                ex.getMessage()
        );
    }

    @ExceptionHandler(CapacityExceededException.class)
    public ProblemDetail handleCapacityExceeded(CapacityExceededException ex) {
        return problem(
                HttpStatus.CONFLICT,
                "EVENT_CAPACITY_EXCEEDED",
                "event-capacity-exceeded",
                "Event Capacity Exceeded",
                ex.getMessage()
        );
    }

    @ExceptionHandler(ConcurrencyRetryExhaustedException.class)
    public ProblemDetail handleConcurrencyExhausted(ConcurrencyRetryExhaustedException ex) {
        return problem(
                HttpStatus.CONFLICT,
                "CONCURRENCY_RETRY_EXHAUSTED",
                "concurrency-retry-exhausted",
                "Concurrency Retry Exhausted",
                ex.getMessage()
        );
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getAllErrors().stream()
                .map(ObjectError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "validation-error",
                "Validation Failed",
                detail.isEmpty() ? "Request validation failed" : detail
        );
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "validation-error",
                "Validation Failed",
                ex.getMessage()
        );
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableMessage(HttpMessageNotReadableException ex) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "validation-error",
                "Validation Failed",
                "Malformed JSON request or unsupported enum value"
        );
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "validation-error",
                "Validation Failed",
                "Invalid parameter value for '" + ex.getName() + "'"
        );
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "internal-error",
                "Internal Server Error",
                "An unexpected internal error occurred"
        );
    }

    private static ProblemDetail problem(
            HttpStatus status,
            String errorCode,
            String typeSlug,
            String title,
            String detail
    ) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(status, detail);
        problemDetail.setType(URI.create(PROBLEM_BASE_URI + typeSlug));
        problemDetail.setTitle(title);
        problemDetail.setProperty("errorCode", errorCode);
        return problemDetail;
    }
}
