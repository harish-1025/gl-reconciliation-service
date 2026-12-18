# GL Reconciliation and Correction Service

A Spring Boot project inspired by a close-of-business reconciliation workflow. The analyst compares balances from two extracts, reviews discrepancies, and prepares a feeder for bank handoff. The bank executes the feeder. The committed inputs are synthetic.

## Milestone 1 · Compare two extracts

Run the commands from the repository root with Java 17 or later and Maven.

```sh
mvn verify
java -jar reconciliation-service/target/reconciliation-service-0.1.0-SNAPSHOT.jar 2026-11-06-COB samples/Entries_Interest.csv samples/GL_Balance.csv
```

The demo uses `Entries_Interest.csv` as the source of truth and `GL_Balance.csv` as the reported extract. Both synthetic files use the same closing-balance columns.

| Loan | Balance type | Entries Interest | GL Balance | Difference |
| --- | --- | ---: | ---: | ---: |
| L101 | ACCPRINCIPALINT | 100.00 | 95.00 | +5.00 |
| L101 | ACCPRINCIPALINTSP | 40.00 | 40.00 | 0.00 |
| L102 | DUEPRINCIPALINT | 80.00 | 85.00 | -5.00 |
| L102 | DUEPRINCIPALINTSP | 25.00 | 25.00 | 0.00 |
| L103 | PDLPRINCIPALINT | 60.00 | 60.00 | 0.00 |
| L103 | PDLPRINCIPALINTSP | 15.00 | 15.00 | 0.00 |

Each invocation handles one accounting cycle. Feed both CSVs for that cycle. Rows match by loan ID, balance type, and currency, so the order of rows is irrelevant. The application subtracts the reported amount from the source-of-truth amount with Java `BigDecimal`. Missing counterparts are reported independently. A repeated key within one extract is rejected because this input contract expects one closing balance per key.

### Code to read first

1. `ClosingBalanceCsvReader` turns each CSV row into a Java balance snapshot.
2. `ReconciliationService` indexes and matches the two inputs and calculates the difference.
3. `ReconciliationServiceTest` proves that the same loan can have multiple balance types and that a missing counterpart has no calculated difference.

### Build sequence

1. **Milestone 1:** Java reconciliation with two synthetic files and tests.
2. **Milestone 2:** Multipart REST uploads, PostgreSQL run tracking, and restartable Spring Batch imports.
3. **Milestone 3:** Correction Service, inter-service verification, and a synthetic feeder export.
4. **Milestone 4:** Spring Cloud Gateway, Eureka, and Docker Compose for the full demo.

A nonzero discrepancy gives the required change in the reported balance. The feeder's debit, credit, and GL account fields require a validated posting mapping.
