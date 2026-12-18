package com.paywatch.banking.repository;

import java.math.BigDecimal;

public interface TrialBalanceTotals {

    BigDecimal getTotalDebits();

    BigDecimal getTotalCredits();
}
