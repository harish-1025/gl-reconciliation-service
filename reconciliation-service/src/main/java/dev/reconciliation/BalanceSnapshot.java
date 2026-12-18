package dev.reconciliation;

import java.math.BigDecimal;
import java.util.Currency;

record BalanceSnapshot(Key key, BigDecimal amount) {
    record Key(String loanId, String balanceType, Currency currency) {}
}
