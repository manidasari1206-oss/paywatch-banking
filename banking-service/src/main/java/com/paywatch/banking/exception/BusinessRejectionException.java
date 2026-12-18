package com.paywatch.banking.exception;

/** A business rule refused the request. Expected, not a bug: logged at WARN, mapped to 4xx. */
public class BusinessRejectionException extends RuntimeException {

    private final RejectReason reason;
    private Long transferId;   // set when the rejected attempt was saved

    public BusinessRejectionException(RejectReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public RejectReason getReason() { return reason; }
    public Long getTransferId() { return transferId; }
    public void setTransferId(Long transferId) { this.transferId = transferId; }
}
