package dev.reconciliation.batch;

import dev.reconciliation.entity.BalanceSnapshot;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.batch.infrastructure.item.support.AbstractItemCountingItemStreamItemReader;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;

public class WorkbookBalanceReader extends AbstractItemCountingItemStreamItemReader<BalanceSnapshot> {
    private static final List<String> REQUIRED = List.of("loan_id", "balance_type", "currency", "amount");
    private final Path input;
    private final boolean gl;
    private final DataFormatter formatter = new DataFormatter(Locale.ROOT);
    private Workbook workbook;
    private Iterator<Row> rows;
    private final Map<String, Integer> columns = new HashMap<>();
    private boolean foundBalance;

    public WorkbookBalanceReader(Path input, boolean gl) {
        this.input = input;
        this.gl = gl;
        setName("closingBalanceWorkbook");
    }

    @Override
    protected void doOpen() throws Exception {
        workbook = WorkbookFactory.create(input.toFile(), null, true);
        try {
            if (!(workbook instanceof XSSFWorkbook) || workbook.getNumberOfSheets() != 1) {
                throw new IllegalArgumentException("Expected one worksheet in an XLSX workbook");
            }
            rows = workbook.getSheetAt(0).iterator();
            if (!rows.hasNext()) {
                throw new IllegalArgumentException("Missing header row");
            }
            Row header = rows.next();
            for (Cell cell : header) {
                if (cell.getCellType() == CellType.STRING) {
                    String value = cell.getStringCellValue().strip();
                    if (columns.putIfAbsent(value, cell.getColumnIndex()) != null) {
                        throw new IllegalArgumentException("Duplicate column in header");
                    }
                }
            }
            if (gl) {
                alias("loan_id", "PN_NUMBER");
                alias("balance_type", "ASSET_TYPE");
                alias("currency", "GL_CCY");
                alias("amount", "OSBAL");
                alias("debit", "DEBIT_AMOUNT");
                alias("credit", "CREDIT_AMOUNT");
                alias("product_code", "BDO_PROD");
                alias("cost_center", "GL_COST_CENTER");
                alias("branch", "GL_BRANCH");
            }
            if (!columns.keySet().containsAll(REQUIRED)) {
                throw new IllegalArgumentException("Required columns: " + REQUIRED);
            }
        } catch (Exception e) {
            doClose();
            throw e;
        }
    }

    @Override
    protected BalanceSnapshot doRead() {
        while (rows.hasNext()) {
            Row row = rows.next();
            if (row.cellIterator().hasNext() && !isBlank(row)) {
                try {
                    var key = new BalanceSnapshot.Key(text(row,"loan_id"), text(row,"balance_type"),
                            Currency.getInstance(text(row,"currency")));
                    BigDecimal amount = decimal(row, "amount");
                    if (amount == null) throw new IllegalArgumentException("Missing amount");
                    foundBalance = true;
                    return new BalanceSnapshot(key, amount, decimal(row, "debit"), decimal(row, "credit"),
                            decimal(row, "opening_balance"), row.getRowNum() + 1,
                            code(row, "product_code"), code(row, "cost_center"), code(row, "branch"));
                } catch (IllegalArgumentException invalid) {
                    throw new IllegalArgumentException("Invalid worksheet row " + (row.getRowNum()+1)
                            + ": " + invalid.getMessage(), invalid);
                }
            }
        }
        if (!foundBalance) {
            throw new IllegalArgumentException("Workbook contains no balance rows");
        }
        return null;
    }

    private void alias(String canonical, String extractHeader) {
        if (columns.containsKey(extractHeader)) columns.putIfAbsent(canonical, columns.get(extractHeader));
    }

    private String code(Row row, String name) {
        Integer index = columns.get(name);
        if (!gl || index == null) return null;
        Cell cell = row.getCell(index, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        if (cell.getCellType() != CellType.STRING && cell.getCellType() != CellType.NUMERIC) {
            throw new IllegalArgumentException("Expected a code in " + name);
        }
        String value = formatter.formatCellValue(cell).strip();
        if (value.length() > 100) throw new IllegalArgumentException("Invalid length for " + name);
        return value.isEmpty() ? null : value;
    }

    private BigDecimal decimal(Row row, String name) {
        Integer index = columns.get(name);
        Cell cell = index == null ? null : row.getCell(index, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null || (cell.getCellType() == CellType.STRING && cell.getStringCellValue().isBlank())) return null;
        BigDecimal value = cell.getCellType() == CellType.NUMERIC
                ? new BigDecimal(((XSSFCell) cell).getRawValue())
                : new BigDecimal(text(row, name));
        BigDecimal significant = value.stripTrailingZeros();
        if (significant.scale() > 8 || significant.precision() - significant.scale() > 16) {
            throw new IllegalArgumentException(name + " exceeds database precision");
        }
        return value;
    }

    private boolean isBlank(Row row) {
        for (Cell cell : row) {
            if (cell.getCellType() != CellType.BLANK
                    && !(cell.getCellType() == CellType.STRING && cell.getStringCellValue().isBlank())) {
                return false;
            }
        }
        return true;
    }

    private String text(Row row, String name) {
        Cell cell = row.getCell(columns.get(name));
        if (cell == null || cell.getCellType() != CellType.STRING) {
            throw new IllegalArgumentException("Expected text in " + name);
        }
        String value = cell.getStringCellValue().strip();
        if (value.isEmpty() || value.length() > 100) {
            throw new IllegalArgumentException("Invalid length for " + name);
        }
        return value;
    }

    @Override
    protected void doClose() throws Exception {
        if (workbook != null) {
            workbook.close();
            workbook = null;
        }
    }
}
