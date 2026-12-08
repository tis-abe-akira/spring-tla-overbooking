package com.example.overbooking.guarded.exception;

import java.net.URI;
import org.springframework.http.HttpStatus;

public abstract class DomainException extends RuntimeException {

    private final HttpStatus status;
    private final URI type;
    private final String title;
    private final String errorCode;

    protected DomainException(HttpStatus status, URI type, String title, String errorCode, String detail) {
        super(detail);
        this.status = status;
        this.type = type;
        this.title = title;
        this.errorCode = errorCode;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public URI getType() {
        return type;
    }

    public String getTitle() {
        return title;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
