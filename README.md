# GL reconciliation service

An analyst receives two extracts for one close-of-business cycle. After both uploads arrive, a Spring Batch job compares the balances, prepares an Excel working sheet, verifies the adjustments and exports the feeder. This runs as one Spring Boot application with PostgreSQL. All committed examples are synthetic.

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

Once the run is `COMPLETED`, use **Send and Download** on either GET request below, or run:

```powershell
Invoke-WebRequest "$base/$id/artifacts/worksheet" -OutFile WorkingSheet.xlsx
Invoke-WebRequest "$base/$id/artifacts/feeder-draft" -OutFile GLFeeder_DRAFT.csv
```

## From upload to result

### Prepare the client GLFeeder.csv

1. Create a run with the execution date, for example `{"cycle":"NOV-COB","executionDate":"2026-11-06"}`.
2. Upload the two workbooks from [samples/feeder](samples/feeder) using the usual GL and Entries endpoints. On the GL workbook supply the product code, cost center and branch as well as the movement data. The normalized column names are `product_code`, `cost_center` and `branch`. The reader also accepts `BDO_PROD`, `GL_COST_CENTER` and `GL_BRANCH`. The sample shows the GL extract column names. Use text for PN and identifiers with leading zeros.
3. Check `GET /api/runs/{id}`. Once the run is `COMPLETED` and `feederStatus` is `PREPARED`, use **Send and Download** on `GET /api/runs/{id}/artifacts/feeder`. Compare the download with [the expected CSV](samples/feeder/GLFeeder_expected.csv). The synthetic example produces seven rows across six balance types and two currencies.

The final batch step reads the same persisted values used to write WS. For the six supported interest balance types, a nonzero worksheet DIFF selects one row per PN, balance type and currency. A zero or missing DIFF is excluded. FDR debit and credit go directly into DEBIT_AMOUNT and CREDIT_AMOUNT, retaining their signs and decimal values. The metadata lookup uses the first GL input row for the exact PN and worksheet currency, preserving the original upload order. BOOKING_DATE is the supplied execution date in day-month-year format. Flag is R. Both ICBS account fields and FileUpload_Date are empty as in the reference layout.

Verification results remain available for analyst review before handoff. Preparing the CSV does not post entries. If a selected row lacks a feeder amount or any required GL lookup field, the entire final download is withheld, the run reports `NEEDS_INPUT` with a message, and the worksheet and draft remain available. With no qualifying rows a requested export contains just the header. Omitting the execution date preserves the existing worksheet/draft workflow (`NOT_REQUESTED`).

### Batch workflow

1. **Create the run.** `POST /api/runs` creates a run ID and associates it with the supplied cycle. Use that ID for both extracts. The analyst selects inputs from the same business cycle.
2. **Upload each workbook.** The two upload endpoints accept multipart XLSX files in either order and return HTTP 202 when accepted. The first upload leaves the run in `WAITING`. The second moves it to `READY`. An identical repeat upload for the same slot is safe. Different bytes in an occupied slot return HTTP 409.
3. **Import and compare.** The worker claims a ready run and sets it to `PROCESSING`. Two Spring Batch steps read workbooks using Apache POI and write balances to PostgreSQL in transactions of 100 rows by default. A third step pairs balances by loan ID, balance type and currency, compares them using Java `BigDecimal`, and stores the results.
4. **Export.** Two further Spring Batch steps, `prepareWorksheet` and `prepareFeederDraft`, each run a tasklet (one file-writing operation). They read this run's persisted comparisons in key order through a JDBC cursor. Apache POI writes the workbook, and Apache Commons CSV writes the draft. Each step finishes its temporary file before moving it into place.
5. **Verify the prepared amounts.** After the worksheet is written and before draft export, the `verifyAdjustments` batch step checks the persisted feeder amounts against the imported movements. The job can complete with PNs for manual review.
6. **Review.** `GET /api/runs/{id}` returns the run and verification summaries. `GET /api/runs/{id}/discrepancies` returns the original closing-balance mismatches and missing counterparts once the run completes. It supports `offset` and `limit` (maximum 500 per page).

### Try the PN verification in Postman

Use the same two upload requests with the files under [samples/verification](samples/verification). Open the existing run-status endpoint when the run completes. The verification fields for these samples are:

```json
{
  "verificationStatus": "REVIEW_REQUIRED",
  "issueCount": 1,
  "pnsForReview": ["L103"]
}
```

The sample has two original closing-balance mismatches (L101 and L102). Their prepared amounts pass verification. L103 has two different balance types that need review. One has an inconsistent Entries closing balance and the other lacks an Entries opening balance. The response lists each affected PN once, sorted by ID. A completed clean check returns `PASSED`, zero and an empty list. While processing, verification shows `PENDING`; historical unverified runs and failed runs show `NOT_RUN`. The issue count is null until a completed run has verification results.

For each PN, balance type and currency, the job stores `FDR_DEBIT = GL debit − Entries debit` and `FDR_CREDIT = Entries credit − GL credit`. The worksheet and review CSV use these same saved values. The verifier compares:

| Calculation using the saved adjustment | Expected value |
| --- | --- |
| GL debit − FDR_DEBIT | Entries debit |
| GL credit + FDR_CREDIT | Entries credit |
| Reconstructed debit + reconstructed credit | Entries closing balance |

All three checks must pass for every key of a PN. Verification currently covers an explicitly zero Entries opening balance. Missing amounts, missing counterparts and nonzero openings route the PN to manual review. A verification pass describes the worksheet arithmetic. Posting approval and the final debit/credit mapping remain separate.

### Read the working sheet and draft

- **SOR** shows GL closing balances. **Entries** shows source-of-truth closing balances. **WS** pairs them by PN, balance type and currency, with a row for every comparison. A missing source cell and its differences stay blank.
- **WS_DIFF_GL_MINUS_ENTRIES** follows the sign of the manual worksheet. **REQUIRED_CHANGE_ENTRIES_MINUS_GL** is the existing API difference, the signed change needed to bring the reported GL balance to the source amount. For sample L101 / ACCPRINCIPALINT / INR, GL 95 and Entries 100 give worksheet DIFF **−5** and required change **+5**.
- Ordinary numeric rows link WS to the source tabs using Excel formulas and include cached results. When the amounts exceed the workbook's safe calculation precision, the entire row's amounts are written as exact decimal text. The persisted Java decimal result supplies the draft in either case.
- The CSV has one row per nonzero, two-sided mismatch. A run with no eligible rows produces a header-only CSV. Each row carries its run ID, cycle and `DRAFT_PENDING_MAPPING` status. Debit, credit and GL account are intentionally blank until the posting mapping is agreed. Free-text identifiers beginning with a spreadsheet formula marker receive a protective apostrophe in the review CSV.
- Both downloads require a completed run (HTTP 409 while waiting, processing or failed). A completed run from an older version without saved exports returns HTTP 404 for its downloads. Start a fresh run to generate its files.

### Workbook contract

Use one worksheet per file and one closing balance per loan, balance type and currency. The first row must contain these case-sensitive headers in any order:

| loan_id | balance_type | currency | amount |
| --- | --- | --- | ---: |
| L101 | ACCPRINCIPALINT | INR | 100.00 |

The first three columns contain text. Amounts can be numeric cells or decimal text, with up to 16 integer digits and 8 decimal places. Supply values for the required cells. The reader rejects formulas in those cells and duplicate keys within an extract. The upload limit is 10 MB per file. POI opens one workbook at a time in memory. Chunk size controls database commits.

For verification, add `debit` and `credit` columns to both inputs, retaining their signs, plus `opening_balance` on Entries. A genuine zero must be supplied as zero. Blank cells mean unknown. The original four-column uploads still produce the worksheet and draft and return every affected PN for review.

**Difference = Entries Interest (source of truth) minus GL Balance (reported).** The samples cover three loans and six balance types. Four balances match. Two require review:

| Loan | Balance type | Entries Interest | GL Balance | Difference |
| --- | --- | ---: | ---: | ---: |
| L101 | ACCPRINCIPALINT | 100.00 | 95.00 | +5.00 |
| L102 | DUEPRINCIPALINT | 80.00 | 85.00 | -5.00 |

These are normalized closing-balance examples. Reproducing transaction-level debit and credit pivots requires debit and credit movements in the input. Verification and client posting rules are separate from this review draft.

### Storage and recovery

Set `UPLOAD_DIR` to choose the runtime upload directory (default `./data/uploads`). Each run has a subdirectory with server-generated input filenames. Set `OUTPUT_DIR` for generated files (default `./output/<run-id>/`, where the run ID is appended to the configured directory). PostgreSQL holds the run, input references and checksums, imported balances, results and Spring Batch job metadata. Keep the database volume and both file directories across restarts.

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
| `configuration` | Definition of the seven batch steps, transaction sizes and JDBC writers |

`mvn verify` runs calculation and multipart HTTP integration tests. The default test database is H2. To exercise an isolated PostgreSQL test database, pass `-Dit.jdbc.url=...`, `-Dit.jdbc.user=...` and `-Dit.jdbc.password=...` to Maven. The packaged app defaults to PostgreSQL. Use `DB_URL`, `DB_USER` and `DB_PASSWORD` to override the connection.

The original CSV comparison also runs from the command line:

```sh
java -jar reconciliation-service/target/reconciliation-service-0.1.0-SNAPSHOT.jar 2026-11-06-COB samples/Entries_Interest.csv samples/GL_Balance.csv
```
