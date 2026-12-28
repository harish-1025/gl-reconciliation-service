package dev.reconciliation;

import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import dev.reconciliation.service.AdjustmentVerificationService;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkbookRunApiTest {
    @TempDir
    static Path uploads;
    private ConfigurableApplicationContext context;
    private RestClient api;

    @BeforeAll
    void start() {
        context = new SpringApplicationBuilder(ReconciliationApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + System.getProperty("it.jdbc.url", "jdbc:h2:mem:batchtest;MODE=PostgreSQL"),
                "--spring.datasource.username=" + System.getProperty("it.jdbc.user", "sa"),
                "--spring.datasource.password=" + System.getProperty("it.jdbc.password", ""),
                "--reconciliation.upload-dir=" + uploads, "--reconciliation.chunk-size=2",
                "--reconciliation.output-dir=" + uploads.resolve("outputs"),
                "--reconciliation.poll-ms=100");
        api = RestClient.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll
    void stop() {
        if (context != null) context.close();
    }

    @Test
    void bothUploadOrdersProduceTheSameTwoDiscrepancies() {
        for (boolean glFirst : new boolean[]{true,false}) {
            String id = createRun();
            var gl = new ClassPathResource("samples/GL_Balance.xlsx");
            var entries = new ClassPathResource("samples/Entries_Interest.xlsx");
            String first = glFirst ? "gl-balance" : "entries-interest";
            Resource firstFile = glFirst ? gl : entries;
            assertEquals("WAITING", upload(id,first,firstFile).get("status").asString());
            assertEquals("WAITING", upload(id,first,firstFile).get("status").asString());
            assertEquals(409, assertThrows(RestClientResponseException.class, () ->
                    upload(id,first,glFirst ? entries : gl)).getStatusCode().value());
            assertEquals("READY", upload(id,glFirst ? "entries-interest" : "gl-balance",glFirst ? entries : gl)
                    .get("status").asString());
            JsonNode result = terminalRun(id);
            assertEquals("COMPLETED", result.get("status").asString(), result::toString);
            assertEquals(4, result.get("matches").asInt());
            assertEquals(2, result.get("discrepancies").asInt());
            assertIssues(result, List.of("L101", "L102", "L103"));
            JsonNode rows = api.get().uri("/api/runs/{id}/discrepancies", id).retrieve().body(JsonNode.class);
            assertEquals(2,rows.size());
            assertEquals("L101",rows.get(0).get("key").get("loanId").asString());
            assertEquals(5,rows.get(0).get("difference").asInt());
            assertEquals(-5,rows.get(1).get("difference").asInt());
        }
    }

    @Test
    void failedWorkbookCannotExposePartialResults() {
        String id = createRun();
        upload(id,"entries-interest",new ClassPathResource("samples/Entries_Interest.xlsx"));
        var broken = new ByteArrayResource(new byte[]{1,2,3}) {
            @Override public String getFilename() { return "broken.xlsx"; }
        };
        upload(id,"gl-balance",broken);
        var status = terminalRun(id);
        assertEquals("FAILED",status.get("status").asString(), status::toString);
        assertEquals("NOT_RUN", status.get("verificationStatus").asString());
        assertEquals(409, assertThrows(RestClientResponseException.class, () -> artifact(id, "worksheet"))
                .getStatusCode().value());
        assertEquals(409, assertThrows(RestClientResponseException.class,
                () -> api.get().uri("/api/runs/{id}/discrepancies",id).retrieve().toBodilessEntity())
                .getStatusCode().value());
    }

    @Test
    void worksheetIncludesAllSixBalancesAndDraftContainsOnlyTheTwoSignedChanges() throws Exception {
        String id = createRun();
        upload(id, "entries-interest", new ClassPathResource("samples/Entries_Interest.xlsx"));
        assertEquals(409, assertThrows(RestClientResponseException.class, () -> artifact(id, "feeder-draft"))
                .getStatusCode().value());
        upload(id, "gl-balance", new ClassPathResource("samples/GL_Balance.xlsx"));
        var status = terminalRun(id);
        assertEquals("COMPLETED", status.get("status").asString(), status::toString);
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(artifact(id, "worksheet")))) {
            assertEquals(id, book.getProperties().getCoreProperties().getIdentifier());
            assertEquals(6, book.getSheet("SOR").getLastRowNum());
            assertEquals(6, book.getSheet("Entries").getLastRowNum());
            var ws = book.getSheet("WS");
            assertEquals(6, ws.getLastRowNum());
            var row = ws.getRow(1);
            assertEquals("L101", row.getCell(0).getStringCellValue());
            assertEquals("ACCPRINCIPALINT", row.getCell(1).getStringCellValue());
            assertEquals(CellType.FORMULA, row.getCell(5).getCellType());
            assertEquals(-5, row.getCell(5).getNumericCellValue());
            var evaluator = book.getCreationHelper().createFormulaEvaluator();
            assertEquals(-5, evaluator.evaluate(row.getCell(5)).getNumberValue());
            assertEquals(5, evaluator.evaluate(row.getCell(6)).getNumberValue());
            assertEquals("MATCHED", ws.getRow(2).getCell(7).getStringCellValue());
        }
        var draft = draft(id);
        assertEquals(2, draft.size());
        assertEquals("L101", draft.get(0).get("PN_NUMBER"));
        assertEquals("L102", draft.get(1).get("PN_NUMBER"));
        assertEquals(0, new BigDecimal(draft.get(0).get("REQUIRED_CHANGE_ENTRIES_MINUS_GL")).compareTo(new BigDecimal("5")));
        assertEquals(0, new BigDecimal(draft.get(1).get("REQUIRED_CHANGE_ENTRIES_MINUS_GL")).compareTo(new BigDecimal("-5")));
        for (var item : draft) {
            assertEquals(id, item.get("RUN_ID"));
            assertEquals("DRAFT_PENDING_MAPPING", item.get("STATUS"));
            assertTrue(item.get("DEBIT_AMOUNT").isEmpty());
            assertTrue(item.get("CREDIT_AMOUNT").isEmpty());
            assertTrue(item.get("GL_ACCOUNT").isEmpty());
        }
    }

    @Test
    void missingCounterpartRemainsVisibleAndHeaderOnlyDraftIsDownloadable() throws Exception {
        String id = createRun();
        var entries = new ClassPathResource("samples/verification/GL_Balance.xlsx");
        upload(id, "entries-interest", entries);
        try (var input = entries.getInputStream(); var book = new XSSFWorkbook(input);
             var bytes = new ByteArrayOutputStream()) {
            var sheet = book.getSheetAt(0);
            // In this workbook the L101/ACCPRINCIPALINT record is the fifth data row.
            sheet.removeRow(sheet.getRow(5));
            book.write(bytes);
            upload(id, "gl-balance", new ByteArrayResource(bytes.toByteArray()) {
                @Override public String getFilename() { return "missing.xlsx"; }
            });
        }
        var result = terminalRun(id);
        assertEquals("COMPLETED", result.get("status").asString());
        assertIssues(result, List.of("L101"));
        assertTrue(draft(id).isEmpty());
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(artifact(id, "worksheet")))) {
            var row = book.getSheet("WS").getRow(1);
            assertEquals("MISSING_REPORTED", row.getCell(7).getStringCellValue());
            assertNull(row.getCell(3));
            assertNull(row.getCell(5));
            assertNull(row.getCell(6));
        }
    }

    @Test
    void reportsOnlyDistinctProblemLoansAndPublishesPreparedAmounts() throws Exception {
        String id = createRun();
        var pending = upload(id, "gl-balance", new ClassPathResource("samples/verification/GL_Balance.xlsx"));
        assertEquals("PENDING", pending.get("verificationStatus").asString());
        assertTrue(pending.get("issueCount").isNull());
        upload(id, "entries-interest", new ClassPathResource("samples/verification/Entries_Interest.xlsx"));
        var result = terminalRun(id);
        assertEquals("COMPLETED", result.get("status").asString(), result::toString);
        assertIssues(result, List.of("L103"));
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(artifact(id, "worksheet")))) {
            assertEquals(3, book.getNumberOfSheets());
            var row = book.getSheet("WS").getRow(1);
            assertEquals(7, row.getCell(8).getNumericCellValue());
            assertEquals(12, row.getCell(9).getNumericCellValue());
        }
        var line = draft(id).get(0);
        assertEquals(0, new BigDecimal(line.get("FDR_DEBIT")).compareTo(new BigDecimal("7")));
        assertEquals(0, new BigDecimal(line.get("FDR_CREDIT")).compareTo(new BigDecimal("12")));
    }

    @Test
    void passingRunCanDetectOffsettingErrorsInPersistedFeederLegsAndNonzeroOpening() {
        String id = createRun();
        var balanced = new ClassPathResource("samples/verification/GL_Balance.xlsx");
        upload(id, "gl-balance", balanced);
        upload(id, "entries-interest", balanced);
        var result = terminalRun(id);
        assertEquals("COMPLETED", result.get("status").asString(), result::toString);
        assertIssues(result, List.of());

        // Keep the reconstructed closing balance unchanged while making each saved leg wrong.
        var db = context.getBean(JdbcClient.class);
        UUID runId = UUID.fromString(id);
        db.sql("update recon_result set feeder_debit=1, feeder_credit=1 where run_id=? and loan_id='L101'")
                .param(runId).update();
        db.sql("update recon_balance set opening_balance=5 where run_id=? and source='ENTRIES_INTEREST' and loan_id='L102'")
                .param(runId).update();
        var verification = context.getBean(AdjustmentVerificationService.class);
        verification.verify(runId);
        verification.verify(runId);
        var rechecked = api.get().uri("/api/runs/{id}", id).retrieve().body(JsonNode.class);
        assertIssues(rechecked, List.of("L101", "L102"));
    }

    private void assertIssues(JsonNode run, List<String> expected) {
        assertEquals(expected.isEmpty() ? "PASSED" : "REVIEW_REQUIRED", run.get("verificationStatus").asString());
        assertEquals(expected.size(), run.get("issueCount").asInt());
        assertEquals(expected, run.get("pnsForReview").valueStream().map(JsonNode::asString).toList());
    }

    private byte[] artifact(String id, String kind) {
        return api.get().uri("/api/runs/{id}/artifacts/{kind}", id, kind).retrieve().body(byte[].class);
    }

    private java.util.List<CSVRecord> draft(String id) throws Exception {
        var text = new String(artifact(id, "feeder-draft"), StandardCharsets.UTF_8);
        var format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get();
        try (var parser = format.parse(new StringReader(text))) {
            assertTrue(parser.getHeaderNames().contains("REQUIRED_CHANGE_ENTRIES_MINUS_GL"));
            return parser.getRecords();
        }
    }

    private String createRun() {
        return createRun(Map.of("cycle","DEMO-" + UUID.randomUUID()));
    }

    private String createRun(Map<String,String> metadata) {
        return api.post().uri("/api/runs").contentType(MediaType.APPLICATION_JSON)
                .body(metadata).retrieve().body(JsonNode.class).get("id").asString();
    }

    @Test
    void finalFeederMatchesTheExpectedClientCsvAcrossSixTypesAndTwoCurrencies() throws Exception {
        String id = createRun(Map.of("cycle", "different-from-execution-date", "executionDate", "2026-11-06"));
        upload(id, "gl-balance", new ClassPathResource("samples/feeder/GL_Balance.xlsx"));
        upload(id, "entries-interest", new ClassPathResource("samples/feeder/Entries_Interest.xlsx"));
        var run = terminalRun(id);
        assertEquals("COMPLETED", run.get("status").asString(), run::toString);
        assertEquals("PREPARED", run.get("feederStatus").asString(), run::toString);
        var response = api.get().uri("/api/runs/{id}/artifacts/feeder", id).retrieve().toEntity(byte[].class);
        assertEquals("GLFeeder.csv", response.getHeaders().getContentDisposition().getFilename());
        String actual = new String(response.getBody(), StandardCharsets.UTF_8);
        var expected = new ClassPathResource("samples/feeder/GLFeeder_expected.csv");
        assertEquals(expected.getContentAsString(StandardCharsets.UTF_8).lines().toList(), actual.lines().toList());
    }

    @Test
    void incompleteLookupDoesNotPublishAPartialFinalFile() {
        String id = createRun(Map.of("cycle", "demo", "executionDate", "2026-11-06"));
        upload(id, "entries-interest", new ClassPathResource("samples/verification/Entries_Interest.xlsx"));
        upload(id, "gl-balance", new ClassPathResource("samples/verification/GL_Balance.xlsx"));
        var run = terminalRun(id);
        assertEquals("COMPLETED", run.get("status").asString(), run::toString);
        assertEquals("NEEDS_INPUT", run.get("feederStatus").asString(), run::toString);
        assertTrue(artifact(id, "worksheet").length > 0);
        assertEquals(409, assertThrows(RestClientResponseException.class, () -> artifact(id, "feeder"))
                .getStatusCode().value());
    }

    private JsonNode upload(String id, String endpoint, Resource file) {
        var body = new LinkedMultiValueMap<String,Object>();
        body.add("file",file);
        return api.post().uri("/api/runs/{id}/{endpoint}",id,endpoint).contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body).retrieve().body(JsonNode.class);
    }

    private JsonNode terminalRun(String id) {
        return assertTimeoutPreemptively(Duration.ofSeconds(45), () -> {
            while (true) {
                var run = api.get().uri("/api/runs/{id}",id).retrieve().body(JsonNode.class);
                String status = run.get("status").asString();
                if ("COMPLETED".equals(status) || "FAILED".equals(status)) return run;
                Thread.sleep(100);
            }
        });
    }
}
