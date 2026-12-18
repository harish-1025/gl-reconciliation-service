package dev.reconciliation;

import java.math.BigDecimal;

record BalanceComparison(
        BalanceSnapshot.Key key,
        Status status,
        BigDecimal authoritativeAmount,
        BigDecimal reportedAmount,
        BigDecimal difference) {

    enum Status {
        MATCHED,
        MISMATCH,
        MISSING_SOURCE_OF_TRUTH,
        MISSING_REPORTED
    }
}
