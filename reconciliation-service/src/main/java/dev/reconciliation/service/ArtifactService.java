package dev.reconciliation.service;

import dev.reconciliation.entity.BalanceComparison;
import dev.reconciliation.entity.RunArtifact;
import dev.reconciliation.repository.RunRepository;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.UUID;

@Service
public class ArtifactService {
    private final RunRepository runs;
    private final Path root;
    private final ClientFeederWriter clientFeeder;

    public ArtifactService(RunRepository runs, ClientFeederWriter clientFeeder,
                           @Value("${reconciliation.output-dir}") String root) {
        this.runs = runs;
        this.clientFeeder = clientFeeder;
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    public void generate(UUID id, RunArtifact artifact) throws IOException {
        var run = runs.view(id);
        if (artifact == RunArtifact.FINAL_FEEDER && run.executionDate() == null) return;
        Path folder = Files.createDirectories(root.resolve(id.toString()));
        Path temporary = Files.createTempFile(folder, artifact.filename, ".part");
        try {
            if (artifact == RunArtifact.FINAL_FEEDER) {
                String missingInput = clientFeeder.write(id, run.executionDate(), temporary);
                if (missingInput != null) {
                    runs.feederStatus(id, "NEEDS_INPUT", missingInput);
                    return;
                }
            } else {
                try (var rows = runs.exportRows(id, artifact == RunArtifact.FEEDER_DRAFT)) {
                    if (artifact == RunArtifact.WORKSHEET) {
                        WorkingSheet.write(temporary, id, run.cycle(), rows.iterator());
                    } else {
                        writeDraft(temporary, id, run.cycle(), rows.iterator());
                    }
                }
            }
            Files.move(temporary, folder.resolve(artifact.filename), StandardCopyOption.REPLACE_EXISTING);
            if (artifact == RunArtifact.FINAL_FEEDER) runs.feederStatus(id, "PREPARED", null);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public Path download(UUID id, RunArtifact artifact) {
        var run = runs.view(id);
        if (!"COMPLETED".equals(run.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Downloads require a completed run");
        }
        if (artifact == RunArtifact.FINAL_FEEDER && !"PREPARED".equals(run.feederStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Feeder status: " + run.feederStatus());
        }
        Path path = root.resolve(id.toString()).resolve(artifact.filename);
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This run has no saved " + artifact.filename);
        }
        return path;
    }

    private static void writeDraft(Path target, UUID id, String cycle, Iterator<BalanceComparison> rows)
            throws IOException {
        try (var out = Files.newBufferedWriter(target, StandardCharsets.UTF_8);
             var csv = new CSVPrinter(out, CSVFormat.DEFAULT)) {
            csv.printRecord("RUN_ID", "CYCLE", "PN_NUMBER", "BALANCE_TYPE", "CURRENCY", "WS_DIFF_GL_MINUS_ENTRIES",
                    "REQUIRED_CHANGE_ENTRIES_MINUS_GL", "DEBIT_AMOUNT", "CREDIT_AMOUNT", "GL_ACCOUNT", "STATUS",
                    "FDR_DEBIT", "FDR_CREDIT");
            while (rows.hasNext()) {
                var row = rows.next();
                var key = row.key();
                csv.printRecord(id, spreadsheetText(cycle), spreadsheetText(key.loanId()), spreadsheetText(key.balanceType()),
                        key.currency(), row.difference().negate().toPlainString(), row.difference().toPlainString(),
                        "", "", "", "DRAFT_PENDING_MAPPING",
                        row.feederDebit() == null ? "" : row.feederDebit().toPlainString(),
                        row.feederCredit() == null ? "" : row.feederCredit().toPlainString());
            }
        }
    }

    // Protect free-text identifiers when the review CSV is opened in a spreadsheet.
    private static String spreadsheetText(String value) {
        return "=+-@".indexOf(value.stripLeading().charAt(0)) >= 0 ? "'" + value : value;
    }
}
