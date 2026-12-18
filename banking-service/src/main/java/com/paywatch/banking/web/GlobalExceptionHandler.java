package com.paywatch.banking.web;

import com.paywatch.banking.common.CorrelationId;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.OperationFailedException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.exception.UnbalancedEntryException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/** Every error leaves the API as an RFC 7807 ProblemDetail, with the correlationId attached. */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String TYPE_BASE = "https://paywatch.local/problems/";

    @ExceptionHandler(BusinessRejectionException.class)
    public ProblemDetail handleRejection(BusinessRejectionException ex) {
        RejectReason reason = ex.getReason();
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(reason.status(), ex.getMessage());
        pd.setTitle(reason.title());
        pd.setType(URI.create(TYPE_BASE + reason.name().toLowerCase().replace('_', '-')));
        pd.setProperty("reason", reason.name());
        if (ex.getTransferId() != null) {
            pd.setProperty("transferId", ex.getTransferId());
        }
        return withCorrelation(pd);
    }

    /** Already logged with its stack trace where it happened (TRANSFER_FAILED / DEPOSIT_FAILED). */
    @ExceptionHandler(OperationFailedException.class)
    public ProblemDetail handleOperationFailed(OperationFailedException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "The operation failed and was rolled back. Nothing was changed. Quote the correlationId when reporting.");
        pd.setTitle("Operation failed");
        pd.setType(URI.create(TYPE_BASE + "operation-failed"));
        if (ex.getTransferId() != null) {
            pd.setProperty("transferId", ex.getTransferId());
        }
        return withCorrelation(pd);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ProblemDetail handleOptimisticLock(OptimisticLockingFailureException ex) {
        log.warn("event=CONCURRENT_UPDATE message={}", ex.getClass().getSimpleName());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The record was changed by someone else at the same time. Please retry.");
        pd.setTitle("Concurrent update");
        return withCorrelation(pd);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleIntegrity(DataIntegrityViolationException ex) {
        log.warn("event=DATA_CONFLICT message={}", ex.getClass().getSimpleName());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The request conflicts with existing data.");
        pd.setTitle("Data conflict");
        return withCorrelation(pd);
    }

    @ExceptionHandler({UnbalancedEntryException.class, Exception.class})
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("event=UNHANDLED_ERROR exception={}", ex.getClass().getSimpleName(), ex);
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Unexpected error. Quote the correlationId when reporting.");
        pd.setTitle("Internal error");
        return withCorrelation(pd);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(e -> errors.putIfAbsent(e.getField(), e.getDefaultMessage()));
        ProblemDetail pd = ex.getBody();
        pd.setTitle("Validation failed");
        pd.setDetail("One or more fields are invalid");
        pd.setProperty("errors", errors);
        return handleExceptionInternal(ex, pd, headers, status, request);
    }

    /** Spring's own errors (bad JSON, wrong method, ...) also get the correlationId. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail pd) {
            withCorrelation(pd);
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }

    private static ProblemDetail withCorrelation(ProblemDetail pd) {
        pd.setProperty("correlationId", CorrelationId.current());
        return pd;
    }
}
