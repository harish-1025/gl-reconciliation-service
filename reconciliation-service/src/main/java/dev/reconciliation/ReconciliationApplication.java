package dev.reconciliation;

import dev.reconciliation.service.ClosingBalanceCsvReader;
import dev.reconciliation.service.ReconciliationService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ReconciliationApplication {
    public static void main(String[] args) throws Exception {
        if (args.length == 3 && !args[0].startsWith("--")) {
            new ReconciliationDemo(new ClosingBalanceCsvReader(), new ReconciliationService()).run(args);
            return;
        }
        SpringApplication.run(ReconciliationApplication.class, args);
    }
}
