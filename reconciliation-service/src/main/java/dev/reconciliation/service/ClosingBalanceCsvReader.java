package dev.reconciliation.service;

import dev.reconciliation.entity.BalanceSnapshot;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;
import org.springframework.stereotype.Component;

@Component
public class ClosingBalanceCsvReader {
    private static final List<String> REQUIRED_COLUMNS = List.of("loan_id", "balance_type", "currency", "amount");
    private static final CSVFormat FORMAT = CSVFormat.DEFAULT.builder()
            .setHeader()
            .setSkipHeaderRecord(true)
            .setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW)
            .setTrim(true)
            .get();

    public List<BalanceSnapshot> read(Path input) throws IOException {
        try (var reader = Files.newBufferedReader(input); var parser = FORMAT.parse(reader)) {
            if (!parser.getHeaderNames().containsAll(REQUIRED_COLUMNS)) {
                throw new IllegalArgumentException(input.getFileName() + " must contain " + REQUIRED_COLUMNS);
            }

            List<BalanceSnapshot> snapshots = new ArrayList<>();
            for (CSVRecord record : parser) {
                try {
                    snapshots.add(toSnapshot(record));
                } catch (IllegalArgumentException invalidRecord) {
                    throw new IllegalArgumentException(
                            input.getFileName() + ", record " + record.getRecordNumber()
                                    + ": " + invalidRecord.getMessage(), invalidRecord);
                }
            }
            if (snapshots.isEmpty()) {
                throw new IllegalArgumentException(input.getFileName() + " contains no balance records");
            }
            return snapshots;
        }
    }

    private static BalanceSnapshot toSnapshot(CSVRecord record) {
        if (!record.isConsistent()) {
            throw new IllegalArgumentException("Column count does not match the header");
        }
        var key = new BalanceSnapshot.Key(
                required(record, "loan_id"),
                required(record, "balance_type"),
                Currency.getInstance(required(record, "currency")));
        return new BalanceSnapshot(key, new BigDecimal(required(record, "amount")));
    }

    private static String required(CSVRecord record, String column) {
        String value = record.get(column);
        if (value.isBlank()) {
            throw new IllegalArgumentException(column + " must have a value");
        }
        return value;
    }
}
