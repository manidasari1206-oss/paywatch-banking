package com.paywatch.banking.exception;

import org.springframework.http.ProblemDetail;

import java.net.URI;

/** Builds the RFC 7807 body for a business rejection, used by the exception handler and by idempotent replays. */
public final class Problems {

    private static final String TYPE_BASE = "https://paywatch.local/problems/";

    private Problems() {
    }

    public static ProblemDetail rejection(RejectReason reason, String detail, Long transferId, String correlationId) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(reason.status(), detail);
        pd.setTitle(reason.title());
        pd.setType(type(reason.name().toLowerCase().replace('_', '-')));
        pd.setProperty("reason", reason.name());
        if (transferId != null) {
            pd.setProperty("transferId", transferId);
        }
        pd.setProperty("correlationId", correlationId);
        return pd;
    }

    public static URI type(String slug) {
        return URI.create(TYPE_BASE + slug);
    }
}
