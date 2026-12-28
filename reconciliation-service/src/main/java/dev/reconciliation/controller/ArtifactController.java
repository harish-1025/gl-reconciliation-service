package dev.reconciliation.controller;

import dev.reconciliation.entity.RunArtifact;
import dev.reconciliation.service.ArtifactService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/runs/{id}/artifacts")
public class ArtifactController {
    private final ArtifactService artifacts;

    public ArtifactController(ArtifactService artifacts) {
        this.artifacts = artifacts;
    }

    @GetMapping("/worksheet")
    public ResponseEntity<Resource> worksheet(@PathVariable UUID id) {
        return download(id, RunArtifact.WORKSHEET);
    }

    @GetMapping("/feeder-draft")
    public ResponseEntity<Resource> feederDraft(@PathVariable UUID id) {
        return download(id, RunArtifact.FEEDER_DRAFT);
    }

    @GetMapping("/feeder")
    public ResponseEntity<Resource> feeder(@PathVariable UUID id) {
        return download(id, RunArtifact.FINAL_FEEDER);
    }

    private ResponseEntity<Resource> download(UUID id, RunArtifact artifact) {
        var file = new FileSystemResource(artifacts.download(id, artifact));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(artifact.mediaType))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(artifact.filename).build().toString())
                .body(file);
    }
}
