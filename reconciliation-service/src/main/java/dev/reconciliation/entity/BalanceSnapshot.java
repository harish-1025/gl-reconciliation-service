package dev.reconciliation.entity;

import java.math.BigDecimal;
import java.util.Currency;

public record BalanceSnapshot(Key key, BigDecimal amount) {
    public record Key(String loanId, String balanceType, Currency currency) {}
}
