package dev.reconciliation.service;

import dev.reconciliation.entity.BalanceComparison;
import dev.reconciliation.entity.BalanceSnapshot;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkingSheetTest {
    @Test
    void smallDifferenceSurvivesExcelPrecisionLimits(@TempDir Path folder) throws Exception {
        var key = new BalanceSnapshot.Key("L-1", "ACCPRINCIPALINT", Currency.getInstance("INR"));
        BalanceComparison ordinary = ReconciliationService.compareAmounts(key,
                new BigDecimal("1000000000.1"), new BigDecimal("1000000000"));
        BalanceComparison large = ReconciliationService.compareAmounts(
                new BalanceSnapshot.Key("L-2", key.balanceType(), key.currency()),
                new BigDecimal("1000000000000000.00000001"), new BigDecimal("1000000000000000"));
        Path file = folder.resolve("sheet.xlsx");
        WorkingSheet.write(file, UUID.randomUUID(), "test", List.of(ordinary, large).iterator());
        try (var book = new XSSFWorkbook(file.toFile())) {
            var ws = book.getSheet("WS");
            var formula = ws.getRow(1).getCell(6);
            assertEquals(CellType.FORMULA, formula.getCellType());
            assertEquals(0.1, book.getCreationHelper().createFormulaEvaluator().evaluate(formula).getNumberValue());
            assertEquals("1000000000000000.00000001", ws.getRow(2).getCell(4).getStringCellValue());
            assertEquals("0.00000001", ws.getRow(2).getCell(6).getStringCellValue());
        }
    }
}
