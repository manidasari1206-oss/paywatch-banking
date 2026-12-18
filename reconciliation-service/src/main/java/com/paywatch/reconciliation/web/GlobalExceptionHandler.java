package com.paywatch.reconciliation.web;

import com.paywatch.reconciliation.exception.RunAlreadyInProgressException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;

/** Errors leave the API as RFC 7807 ProblemDetail with the correlationId attached. */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(RunAlreadyInProgressException.class)
    public ProblemDetail runInProgress(RunAlreadyInProgressException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        pd.setTitle("Run in progress");
        pd.setType(URI.create("urn:paywatch:problem:RECON_RUN_IN_PROGRESS"));
        pd.setProperty("code", "RECON_RUN_IN_PROGRESS");
        pd.setProperty("correlationId", MDC.get("correlationId"));
        return pd;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("event=UNHANDLED_ERROR exception={}", ex.getClass().getSimpleName(), ex);
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Unexpected error. Quote the correlationId when reporting.");
        pd.setTitle("Internal error");
        pd.setProperty("correlationId", MDC.get("correlationId"));
        return pd;
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail pd) {
            pd.setProperty("correlationId", MDC.get("correlationId"));
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }
}
