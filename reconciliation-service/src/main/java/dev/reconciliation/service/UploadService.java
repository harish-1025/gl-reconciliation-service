package dev.reconciliation.service;

import dev.reconciliation.entity.ExtractType;
import dev.reconciliation.entity.RunView;
import dev.reconciliation.repository.RunRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class UploadService {
    private final RunRepository runs;
    private final Path root;

    public UploadService(RunRepository runs, @Value("${reconciliation.upload-dir}") String root) {
        this.runs = runs;
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Transactional(rollbackFor = IOException.class)
    public RunView receive(UUID id, ExtractType source, MultipartFile upload) throws IOException {
        String original = upload.getOriginalFilename();
        if (original == null || !original.toLowerCase(Locale.ROOT).endsWith(".xlsx") || upload.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A non-empty .xlsx workbook is required");
        }
        runs.lock(id);
        Path folder = Files.createDirectories(root.resolve(id.toString()));
        Path target = folder.resolve(UUID.randomUUID() + ".xlsx");
        boolean registered = false;
        try {
            var hash = sha256();
            try (var input = new DigestInputStream(upload.getInputStream(), hash)) {
                Files.copy(input, target);
            }
            String digest = HexFormat.of().formatHex(hash.digest());
            var existing = runs.digest(id, source);
            if (existing.isPresent()) {
                if (!existing.get().equals(digest)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "This source already exists; create a new run");
                }
            } else {
                runs.register(id, source, target.getFileName().toString(), digest);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) {
                            try {
                                Files.deleteIfExists(target);
                            } catch (IOException cleanupFailure) {
                                org.slf4j.LoggerFactory.getLogger(UploadService.class)
                                        .warn("Could not remove rolled-back upload for run {}", id, cleanupFailure);
                            }
                        }
                    }
                });
                registered = true;
            }
            return runs.view(id);
        } finally {
            if (!registered) {
                Files.deleteIfExists(target);
            }
        }
    }

    public Path path(UUID id, ExtractType source) {
        return root.resolve(id.toString()).resolve(runs.file(id, source));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
