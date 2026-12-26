# GL reconciliation service

An analyst receives two extracts for one close-of-business cycle. The service accepts each workbook separately, compares the balances when both have arrived, and returns discrepancies for review. This milestone runs as one Spring Boot application with a Spring Batch worker and PostgreSQL. All committed examples are synthetic.

## Run the example

From the repository root, with Java 17+, Maven and Docker Compose installed, run:

```sh
docker compose up -d postgres
mvn verify
java -jar reconciliation-service/target/reconciliation-service-0.1.0-SNAPSHOT.jar
```

The API listens on `127.0.0.1:8080`. In a second PowerShell terminal, run:

```powershell
$base = 'http://127.0.0.1:8080/api/runs'
$run = Invoke-RestMethod -Method Post -Uri $base -ContentType 'application/json' -Body '{"cycle":"2026-11-06-COB"}'
$id = $run.id
curl.exe -F "file=@samples/GL_Balance.xlsx" "$base/$id/gl-balance"
curl.exe -F "file=@samples/Entries_Interest.xlsx" "$base/$id/entries-interest"
Invoke-RestMethod "$base/$id"
```

Repeat the final GET until the status is `COMPLETED` or `FAILED`. On completion, retrieve the differences:

```powershell
Invoke-RestMethod "$base/$id/discrepancies?offset=0&limit=100" | ConvertTo-Json -Depth 5
```

In Postman, create the run with the same JSON body, then send the two uploads as `POST` requests. For each one, select **Body → form-data**, choose **File** for the `file` field and attach the corresponding workbook.

## From upload to result

1. **Create the run.** `POST /api/runs` creates a run ID and associates it with the supplied cycle. Use that ID for both extracts. The analyst selects inputs from the same business cycle.
2. **Upload each workbook.** The two upload endpoints accept multipart XLSX files in either order and return HTTP 202 when accepted. The first upload leaves the run in `WAITING`. The second moves it to `READY`. An identical repeat upload for the same slot is safe. Different bytes in an occupied slot return HTTP 409.
3. **Import and compare.** The worker claims a ready run and sets it to `PROCESSING`. Two Spring Batch steps read workbooks using Apache POI and write balances to PostgreSQL in transactions of 100 rows by default. A third step pairs balances by loan ID, balance type and currency, compares them using Java `BigDecimal`, and stores the results.
4. **Review.** `GET /api/runs/{id}` returns the status and completed counts. `GET /api/runs/{id}/discrepancies` returns mismatches and missing counterparts once the run completes. It supports `offset` and `limit` (maximum 500 per page). Both values are needed to calculate a difference. A missing counterpart has a null difference and needs analyst review.

### Workbook contract

Use one worksheet per file and one closing balance per loan, balance type and currency. The first row must contain these case-sensitive headers in any order:

| loan_id | balance_type | currency | amount |
| --- | --- | --- | ---: |
| L101 | ACCPRINCIPALINT | INR | 100.00 |

The first three columns contain text. Amounts can be numeric cells or decimal text, with up to 16 integer digits and 8 decimal places. Supply values for the required cells. The reader rejects formulas in those cells and duplicate keys within an extract. The upload limit is 10 MB per file. POI opens one workbook at a time in memory. Chunk size controls database commits.

**Difference = Entries Interest (source of truth) minus GL Balance (reported).** The samples cover three loans and six balance types. Four balances match. Two require review:

| Loan | Balance type | Entries Interest | GL Balance | Difference |
| --- | --- | ---: | ---: | ---: |
| L101 | ACCPRINCIPALINT | 100.00 | 95.00 | +5.00 |
| L102 | DUEPRINCIPALINT | 80.00 | 85.00 | -5.00 |

These are normalized closing-balance examples. Adapting raw transaction extracts requires the source-specific column mapping and aggregation rules. The signed difference describes the required change to the reported balance. A future verification service and an agreed debit/credit posting map are needed for feeder generation and client handoff.

### Storage and recovery

Set `UPLOAD_DIR` to choose the runtime upload directory (default `./data/uploads`). Each run has a subdirectory with server-generated filenames. PostgreSQL holds the run, input references and checksums, imported balances, results and Spring Batch job metadata. The Compose database uses a named volume. Keep both the database and upload directory if the application restarts.

Run one application instance in this milestone. Ready runs survive a restart. If the worker stops during processing, the next startup marks that run failed. Submit a fresh run after fixing a failed input. Results are available only after completion.

### Code walkthrough

Start under `reconciliation-service/src/main/java/dev/reconciliation/`.

| Package | Responsibility |
| --- | --- |
| `controller` | Multipart and JSON endpoints in `RunController` |
| `service` | File registration in `UploadService` and comparison rules in `ReconciliationService` |
| `repository` | SQL for run state and result queries in `RunRepository` |
| `entity` | Java records for balance keys, amounts, comparisons and run responses |
| `batch` | Worker that picks up ready runs and reader that maps worksheet rows to records |
| `configuration` | Definition of the three batch steps, transaction sizes and JDBC writers |

`mvn verify` runs calculation and multipart HTTP integration tests. The default test database is H2. To exercise an isolated PostgreSQL test database, pass `-Dit.jdbc.url=...`, `-Dit.jdbc.user=...` and `-Dit.jdbc.password=...` to Maven. The packaged app defaults to PostgreSQL. Use `DB_URL`, `DB_USER` and `DB_PASSWORD` to override the connection.

The original CSV comparison also runs from the command line:

```sh
java -jar reconciliation-service/target/reconciliation-service-0.1.0-SNAPSHOT.jar 2026-11-06-COB samples/Entries_Interest.csv samples/GL_Balance.csv
```
