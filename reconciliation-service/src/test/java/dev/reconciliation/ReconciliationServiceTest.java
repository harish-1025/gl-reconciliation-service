package dev.reconciliation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.Test;

class ReconciliationServiceTest {
    private final ReconciliationService service = new ReconciliationService();

    @Test
    void reconcilesTheDemoExtractsByKeyDespiteDifferentRowOrder() throws Exception {
        var reader = new ClosingBalanceCsvReader();
        var results = service.compare(reader.read(sample("source-of-truth.csv")),
                reader.read(sample("reported.csv")));

        assertEquals(List.of(
                result("L101", "PRINCIPAL", "1000.00", "1000.00", "0.00", BalanceComparison.Status.MATCHED),
                result("L101", "ACCRUED_INTEREST", "100.00", "95.00", "5.00", BalanceComparison.Status.MISMATCH),
                result("L102", "ACCRUED_INTEREST", "80.00", "85.00", "-5.00", BalanceComparison.Status.MISMATCH)),
                results);
    }

    @Test
    void keepsBalancesInDifferentCurrenciesSeparateAndLeavesMissingAmountsUndefined() {
        var inr = new BalanceSnapshot(key("L101", "PRINCIPAL", "INR"), BigDecimal.TEN);
        var usd = new BalanceSnapshot(key("L101", "PRINCIPAL", "USD"), BigDecimal.TEN);

        var results = service.compare(List.of(inr), List.of(usd));

        assertEquals(List.of(BalanceComparison.Status.MISSING_REPORTED, BalanceComparison.Status.MISSING_SOURCE_OF_TRUTH),
                results.stream().map(BalanceComparison::status).toList());
        results.forEach(result -> assertNull(result.difference()));
    }

    @Test
    void rejectsDuplicateKeysWithinEitherExtract() {
        var row = new BalanceSnapshot(key("L101", "PRINCIPAL", "INR"), BigDecimal.TEN);

        assertThrows(IllegalArgumentException.class, () -> service.compare(List.of(row, row), List.of(row)));
        assertThrows(IllegalArgumentException.class, () -> service.compare(List.of(row), List.of(row, row)));
    }

    private static Path sample(String name) throws Exception {
        var resource = Objects.requireNonNull(ReconciliationServiceTest.class.getResource("/samples/" + name));
        return Path.of(resource.toURI());
    }

    private static BalanceComparison result(
            String loan, String type, String source, String reported, String difference, BalanceComparison.Status status) {
        return new BalanceComparison(key(loan, type, "INR"), status,
                new BigDecimal(source), new BigDecimal(reported), new BigDecimal(difference));
    }

    private static BalanceSnapshot.Key key(String loan, String type, String currency) {
        return new BalanceSnapshot.Key(loan, type, Currency.getInstance(currency));
    }
}
