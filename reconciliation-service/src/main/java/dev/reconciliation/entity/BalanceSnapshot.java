package dev.reconciliation.entity;

import java.math.BigDecimal;
import java.util.Currency;

public record BalanceSnapshot(Key key, BigDecimal amount, BigDecimal debit, BigDecimal credit, BigDecimal openingBalance) {
    public BalanceSnapshot(Key key, BigDecimal amount) {
        this(key, amount, null, null, null);
    }

    public record Key(String loanId, String balanceType, Currency currency) {}
}
