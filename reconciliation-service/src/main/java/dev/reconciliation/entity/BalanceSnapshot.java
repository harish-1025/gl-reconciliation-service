package dev.reconciliation.entity;

import java.math.BigDecimal;
import java.util.Currency;

public record BalanceSnapshot(Key key, BigDecimal amount, BigDecimal debit, BigDecimal credit, BigDecimal openingBalance,
                              int sourceRow, String productCode, String costCenter, String branch) {
    public BalanceSnapshot(Key key, BigDecimal amount) {
        this(key, amount, null, null, null, 0, null, null, null);
    }

    public record Key(String loanId, String balanceType, Currency currency) {}
}
