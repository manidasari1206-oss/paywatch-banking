package com.paywatch.banking.dto;

/** What anyone who is signed in may see of someone else's account: enough to check a recipient, no balance. */
public record AccountPublicResponse(String accountNumber, String holderName, String currency) {
}
