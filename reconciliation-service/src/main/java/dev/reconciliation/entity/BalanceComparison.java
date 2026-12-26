package dev.reconciliation.entity;

import java.math.BigDecimal;

public record BalanceComparison(
        BalanceSnapshot.Key key,
        Status status,
        BigDecimal authoritativeAmount,
        BigDecimal reportedAmount,
        BigDecimal difference) {

    public enum Status {
        MATCHED,
        MISMATCH,
        MISSING_SOURCE_OF_TRUTH,
        MISSING_REPORTED
    }
}
