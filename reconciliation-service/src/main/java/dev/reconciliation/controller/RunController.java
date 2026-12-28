package dev.reconciliation.controller;

import dev.reconciliation.entity.*;
import dev.reconciliation.repository.RunRepository;
import dev.reconciliation.service.UploadService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/runs")
public class RunController {
    private final RunRepository runs;
    private final UploadService uploads;

    public RunController(RunRepository runs, UploadService uploads) {
        this.runs = runs;
        this.uploads = uploads;
    }

    public record CreateRun(String cycle, LocalDate executionDate) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RunView create(@RequestBody CreateRun request) {
        if (request.cycle() == null || request.cycle().isBlank() || request.cycle().length() > 80) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a cycle of 1 to 80 characters");
        }
        return runs.view(runs.create(request.cycle().strip(), request.executionDate()));
    }

    @PostMapping(value="/{id}/gl-balance", consumes="multipart/form-data")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RunView gl(@PathVariable UUID id, @RequestPart("file") MultipartFile file) throws IOException {
        return uploads.receive(id, ExtractType.GL_BALANCE, file);
    }

    @PostMapping(value="/{id}/entries-interest", consumes="multipart/form-data")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RunView entries(@PathVariable UUID id, @RequestPart("file") MultipartFile file) throws IOException {
        return uploads.receive(id, ExtractType.ENTRIES_INTEREST, file);
    }

    @GetMapping("/{id}")
    public RunView status(@PathVariable UUID id) {
        return runs.view(id);
    }

    @GetMapping("/{id}/discrepancies")
    public List<BalanceComparison> discrepancies(@PathVariable UUID id, @RequestParam(defaultValue="0") int offset,
                                                 @RequestParam(defaultValue="100") int limit) {
        if (offset < 0 || limit < 1 || limit > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "offset >= 0 and limit between 1 and 500 required");
        }
        return runs.discrepancies(id, offset, limit);
    }
}
