package dev.reconciliation.batch;

import dev.reconciliation.repository.RunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class RunWorker {
    private static final Logger LOG = LoggerFactory.getLogger(RunWorker.class);
    private final RunRepository runs;
    private final JobOperator operator;
    private final Job reconcile;
    private volatile boolean ready;

    public RunWorker(RunRepository runs, JobOperator operator, Job reconcile) {
        this.runs = runs;
        this.operator = operator;
        this.reconcile = reconcile;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ready() {
        // This milestone deploys one worker. Recover abandoned runs from its previous process.
        runs.markInterrupted();
        ready = true;
    }

    @Scheduled(fixedDelayString = "${reconciliation.poll-ms:1000}")
    public void poll() {
        if (ready) {
            runs.nextReady().filter(runs::claim).ifPresent(this::process);
        }
    }

    private void process(UUID id) {
        try {
            var params = new JobParametersBuilder().addString("runId", id.toString()).toJobParameters();
            var execution = operator.start(reconcile, params);
            if (execution.getStatus() == BatchStatus.COMPLETED) {
                runs.complete(id);
            } else {
                String message = execution.getStepExecutions().stream()
                        .filter(step -> step.getStatus() == BatchStatus.FAILED)
                        .map(step -> "Step " + step.getStepName() + " failed. See application log for run " + id)
                        .findFirst().orElse("Batch job failed. See application log for run " + id);
                for (var failure : execution.getAllFailureExceptions()) {
                    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                        if (cause instanceof IllegalArgumentException && cause.getMessage() != null) {
                            message = cause.getMessage();
                            break;
                        }
                    }
                }
                runs.fail(id, message);
            }
        } catch (Exception failure) {
            LOG.error("Reconciliation job failed for run {}", id, failure);
            runs.fail(id, "Job could not complete. See application log for run " + id);
        }
    }
}
