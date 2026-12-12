package com.example.overbooking.guarded.exception;

import java.util.Objects;

public abstract class DomainException extends RuntimeException {

    private final OverbookingErrorCode errorCode;
    private final Object[] messageArgs;

    protected DomainException(OverbookingErrorCode errorCode, String fallbackMessage, Object... messageArgs) {
        super(fallbackMessage);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.messageArgs = messageArgs == null ? new Object[0] : messageArgs.clone();
    }

    public OverbookingErrorCode getErrorCode() {
        return errorCode;
    }

    public Object[] getMessageArgs() {
        return messageArgs.clone();
    }
}
