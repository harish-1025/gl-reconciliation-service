package dev.reconciliation.service;

import dev.reconciliation.entity.BalanceComparison;
import dev.reconciliation.entity.BalanceSnapshot;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.UUID;

final class WorkingSheet {
    private WorkingSheet() {}

    static void write(Path path, UUID id, String cycle, Iterator<BalanceComparison> comparisons) throws IOException {
        try (var book = new SXSSFWorkbook(100)) {
            book.setCompressTempFiles(true);
            var properties = book.getXSSFWorkbook().getProperties().getCoreProperties();
            properties.setTitle("GL reconciliation " + cycle);
            properties.setIdentifier(id.toString());

            Font bold = book.createFont();
            bold.setBold(true);
            CellStyle header = book.createCellStyle();
            header.setFont(bold);
            CellStyle money = book.createCellStyle();
            money.setDataFormat(book.createDataFormat().getFormat("0.00######"));

            Sheet gl = sheet(book, "SOR", header, "PN_NUMBER", "BALANCE_TYPE", "CURRENCY", "GL_CLOSING");
            Sheet entries = sheet(book, "Entries", header, "PN_NUMBER", "BALANCE_TYPE", "CURRENCY", "ENTRIES_CLOSING");
            Sheet ws = sheet(book, "WS", header, "PN_NUMBER", "BALANCE_TYPE", "CURRENCY", "GL_CLOSING",
                    "ENTRIES_CLOSING", "WS_DIFF_GL_MINUS_ENTRIES", "REQUIRED_CHANGE_ENTRIES_MINUS_GL", "STATUS",
                    "FDR_DEBIT", "FDR_CREDIT");
            book.setActiveSheet(2);

            while (comparisons.hasNext()) {
                var result = comparisons.next();
                Row row = keyRow(ws, result.key());
                boolean numeric = safeForFormulas(result);
                linkSource(gl, row, 3, result.key(), result.reportedAmount(), numeric, money);
                linkSource(entries, row, 4, result.key(), result.authoritativeAmount(), numeric, money);
                if (result.difference() != null) {
                    int n = row.getRowNum() + 1;
                    int scale = decimalPlaces(result.reportedAmount(), result.authoritativeAmount());
                    writeValue(row, 5, "ROUND(D" + n + "-E" + n + "," + scale + ")", result.difference().negate(), numeric, money);
                    writeValue(row, 6, "ROUND(E" + n + "-D" + n + "," + scale + ")", result.difference(), numeric, money);
                }
                row.createCell(7).setCellValue(result.status().name());
                feederAmount(row, 8, result.feederDebit(), money);
                feederAmount(row, 9, result.feederCredit(), money);
            }
            try (var output = Files.newOutputStream(path)) {
                book.write(output);
            }
        }
    }

    private static void feederAmount(Row row, int column, BigDecimal amount, CellStyle money) {
        if (amount != null) {
            writeValue(row, column, null, amount, amount.stripTrailingZeros().precision() <= 14, money);
        }
    }

    private static Sheet sheet(Workbook book, String name, CellStyle style, String... headers) {
        Sheet sheet = book.createSheet(name);
        Row row = sheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            Cell cell = row.createCell(i);
            cell.setCellValue(headers[i]);
            cell.setCellStyle(style);
            sheet.setColumnWidth(i, 256 * Math.max(22, headers[i].length() + 3));
        }
        sheet.createFreezePane(0, 1);
        return sheet;
    }

    private static Row keyRow(Sheet sheet, BalanceSnapshot.Key key) {
        Row row = sheet.createRow(sheet.getLastRowNum() + 1);
        row.createCell(0).setCellValue(key.loanId());
        row.createCell(1).setCellValue(key.balanceType());
        row.createCell(2).setCellValue(key.currency().getCurrencyCode());
        return row;
    }

    private static void linkSource(Sheet source, Row ws, int column, BalanceSnapshot.Key key, BigDecimal amount,
                                   boolean numeric, CellStyle money) {
        if (amount == null) return;
        Row row = keyRow(source, key);
        writeValue(row, 3, null, amount, numeric, money);
        writeValue(ws, column, source.getSheetName() + "!D" + (row.getRowNum() + 1), amount, numeric, money);
    }

    private static void writeValue(Row row, int column, String formula, BigDecimal amount,
                                   boolean numeric, CellStyle money) {
        Cell cell = row.createCell(column);
        if (!numeric) {
            cell.setCellValue(amount.toPlainString());
            return;
        }
        if (formula != null) cell.setCellFormula(formula);
        cell.setCellValue(amount.doubleValue());
        cell.setCellStyle(money);
    }

    // Leave a guard digit for subtraction in Excel. Large values retain their exact decimals as text.
    private static boolean safeForFormulas(BalanceComparison result) {
        BigDecimal left = result.authoritativeAmount() == null ? BigDecimal.ZERO : result.authoritativeAmount();
        BigDecimal right = result.reportedAmount() == null ? BigDecimal.ZERO : result.reportedAmount();
        int scale = decimalPlaces(left, right);
        return left.abs().add(right.abs()).setScale(scale).precision() <= 14;
    }

    private static int decimalPlaces(BigDecimal left, BigDecimal right) {
        return Math.max(0, Math.max(left.stripTrailingZeros().scale(), right.stripTrailingZeros().scale()));
    }
}
