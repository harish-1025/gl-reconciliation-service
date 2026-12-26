package dev.reconciliation;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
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
        assertEquals(409, assertThrows(RestClientResponseException.class,
                () -> api.get().uri("/api/runs/{id}/discrepancies",id).retrieve().toBodilessEntity())
                .getStatusCode().value());
    }

    private String createRun() {
        return api.post().uri("/api/runs").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("cycle","DEMO-" + UUID.randomUUID())).retrieve().body(JsonNode.class).get("id").asString();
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
