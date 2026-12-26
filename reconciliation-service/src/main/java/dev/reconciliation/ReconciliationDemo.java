package dev.reconciliation;

import dev.reconciliation.entity.*;
import dev.reconciliation.service.*;

import java.math.BigDecimal;
import java.nio.file.Path;

import org.springframework.boot.CommandLineRunner;


class ReconciliationDemo implements CommandLineRunner {
    private final ClosingBalanceCsvReader reader;
    private final ReconciliationService reconciliation;

    ReconciliationDemo(ClosingBalanceCsvReader reader, ReconciliationService reconciliation) {
        this.reader = reader;
        this.reconciliation = reconciliation;
    }

    @Override
    public void run(String... args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("Usage: java -jar <jar> <cycle> <source-of-truth.csv> <reported.csv>");
        }

        var source = reader.read(Path.of(args[1]));
        var reported = reader.read(Path.of(args[2]));
        var results = reconciliation.compare(source, reported);

        System.out.printf("Cycle %s | Source: %d rows | Reported: %d rows%n", args[0], source.size(), reported.size());
        System.out.println("Loan | Balance type | Currency | Source | Reported | Difference | Status");
        for (BalanceComparison row : results) {
            System.out.printf("%s | %s | %s | %s | %s | %s | %s%n",
                    row.key().loanId(), row.key().balanceType(), row.key().currency(),
                    display(row.authoritativeAmount()), display(row.reportedAmount()),
                    display(row.difference()), row.status());
        }
    }

    private static String display(BigDecimal amount) {
        return amount == null ? "-" : amount.toPlainString();
    }
}
