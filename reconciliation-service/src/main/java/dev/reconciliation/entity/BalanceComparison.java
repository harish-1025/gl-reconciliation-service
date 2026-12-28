package dev.reconciliation.entity;

import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonIgnore;

public record BalanceComparison(
        BalanceSnapshot.Key key,
        Status status,
        BigDecimal authoritativeAmount,
        BigDecimal reportedAmount,
        BigDecimal difference,
        @JsonIgnore BigDecimal feederDebit,
        @JsonIgnore BigDecimal feederCredit) {

    public BalanceComparison(BalanceSnapshot.Key key, Status status, BigDecimal authoritativeAmount,
                             BigDecimal reportedAmount, BigDecimal difference) {
        this(key, status, authoritativeAmount, reportedAmount, difference, null, null);
    }

    public BalanceComparison withFeederAmounts(BigDecimal debit, BigDecimal credit) {
        return new BalanceComparison(key, status, authoritativeAmount, reportedAmount, difference, debit, credit);
    }

    public enum Status {
        MATCHED,
        MISMATCH,
        MISSING_SOURCE_OF_TRUTH,
        MISSING_REPORTED
    }
}
