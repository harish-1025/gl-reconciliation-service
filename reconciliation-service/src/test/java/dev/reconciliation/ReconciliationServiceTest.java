package dev.reconciliation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.reconciliation.entity.*;
import dev.reconciliation.service.*;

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
        var results = service.compare(reader.read(sample("Entries_Interest.csv")),
                reader.read(sample("GL_Balance.csv")));

        assertEquals(List.of(
                result("L101", "ACCPRINCIPALINT", "100.00", "95.00", "5.00", BalanceComparison.Status.MISMATCH),
                result("L101", "ACCPRINCIPALINTSP", "40.00", "40.00", "0.00", BalanceComparison.Status.MATCHED),
                result("L102", "DUEPRINCIPALINT", "80.00", "85.00", "-5.00", BalanceComparison.Status.MISMATCH),
                result("L102", "DUEPRINCIPALINTSP", "25.00", "25.00", "0.00", BalanceComparison.Status.MATCHED),
                result("L103", "PDLPRINCIPALINT", "60.00", "60.00", "0.00", BalanceComparison.Status.MATCHED),
                result("L103", "PDLPRINCIPALINTSP", "15.00", "15.00", "0.00", BalanceComparison.Status.MATCHED)),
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
