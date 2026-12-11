package com.example.overbooking.naive;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class NaiveApiException extends ResponseStatusException {

    private final String errorCode;
    private final String outcome;

    public NaiveApiException(HttpStatus status, String errorCode, String outcome, String reason) {
        super(status, reason);
        this.errorCode = errorCode;
        this.outcome = outcome;
        getBody().setProperty("errorCode", errorCode);
    }

    public String errorCode() {
        return errorCode;
    }

    public String outcome() {
        return outcome;
    }
}
