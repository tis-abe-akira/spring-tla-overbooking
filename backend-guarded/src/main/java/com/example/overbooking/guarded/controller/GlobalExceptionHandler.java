package com.example.overbooking.guarded.controller;

import com.example.overbooking.guarded.exception.DomainException;
import com.example.overbooking.guarded.exception.OverbookingErrorCode;
import com.example.overbooking.guarded.logging.OverbookingLogEvent;
import java.util.Locale;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final MessageSource messageSource;

    public GlobalExceptionHandler(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ProblemDetail> handleDomainException(DomainException ex) {
        return buildProblemResponse(ex.getErrorCode(), ex.getMessageArgs(), ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidationException(MethodArgumentNotValidException ex) {
        String fieldDetail = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        if (fieldDetail.isEmpty()) {
            fieldDetail = "Request validation failed.";
        }
        return buildProblemResponse(OverbookingErrorCode.VALIDATION_ERROR, new Object[] {fieldDetail}, fieldDetail);
    }

    private ResponseEntity<ProblemDetail> buildProblemResponse(
            OverbookingErrorCode errorCode, Object[] messageArgs, String fallbackDetail) {
        Locale locale = LocaleContextHolder.getLocale();
        String title = messageSource.getMessage(errorCode.titleKey(), null, errorCode.code(), locale);
        String detail = messageSource.getMessage(errorCode.detailKey(), messageArgs, fallbackDetail, locale);

        log.atLevel(errorCode.logLevel())
                .addKeyValue("event", OverbookingLogEvent.PROBLEM_DETAIL_RETURNED.eventName())
                .addKeyValue("httpStatus", errorCode.httpStatus().value())
                .addKeyValue("errorCode", errorCode.code())
                .addKeyValue("messageKey", errorCode.messageKey())
                .addKeyValue("problemType", errorCode.problemType().toString())
                .addKeyValue("locale", locale.toLanguageTag())
                .log("Returned RFC 9457 ProblemDetail");

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(errorCode.httpStatus(), detail);
        problem.setType(errorCode.problemType());
        problem.setTitle(title);
        problem.setProperty("errorCode", errorCode.code());
        problem.setProperty("messageKey", errorCode.messageKey());
        return ResponseEntity.status(errorCode.httpStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
