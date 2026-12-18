package com.paywatch.banking.dto;

import com.paywatch.banking.domain.Direction;
import com.paywatch.banking.domain.EntryType;

import java.math.BigDecimal;
import java.time.Instant;

/** CREDIT = money in, DEBIT = money out (from the customer's point of view). */
public record StatementLineDto(Long lineId, Long journalEntryId, EntryType entryType, Direction direction,
                               BigDecimal amount, String description, Instant createdAt) {
}
