package dev.reconciliation.configuration;

import dev.reconciliation.batch.WorkbookBalanceReader;
import dev.reconciliation.entity.*;
import dev.reconciliation.service.ReconciliationService;
import dev.reconciliation.service.UploadService;
import dev.reconciliation.service.ArtifactService;
import dev.reconciliation.service.AdjustmentVerificationService;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.Currency;
import java.util.UUID;

@Configuration
@EnableScheduling
public class ReconciliationJobConfiguration {
    @Bean
    @StepScope
    WorkbookBalanceReader workbookReader(UploadService uploads, @Value("#{jobParameters['runId']}") String id,
                                         @Value("#{stepExecution.stepName}") String stepName) {
        ExtractType source = ExtractType.valueOf(stepName);
        return new WorkbookBalanceReader(uploads.path(UUID.fromString(id), source), source == ExtractType.GL_BALANCE);
    }

    @Bean
    @StepScope
    ItemWriter<BalanceSnapshot> balanceWriter(JdbcTemplate jdbc, @Value("#{jobParameters['runId']}") String id,
                                              @Value("#{stepExecution.stepName}") String stepName) {
        UUID runId = UUID.fromString(id);
        return chunk -> jdbc.batchUpdate("""
                insert into recon_balance(run_id,source,loan_id,balance_type,currency,amount,debit,credit,opening_balance,
                    source_row,product_code,cost_center,branch)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, chunk.getItems(), chunk.size(), (ps, row) -> {
                    ps.setObject(1, runId);
                    ps.setString(2, stepName);
                    ps.setString(3, row.key().loanId());
                    ps.setString(4, row.key().balanceType());
                    ps.setString(5, row.key().currency().getCurrencyCode());
                    ps.setBigDecimal(6, row.amount());
                    ps.setBigDecimal(7, row.debit());
                    ps.setBigDecimal(8, row.credit());
                    ps.setBigDecimal(9, row.openingBalance());
                    ps.setInt(10, row.sourceRow());
                    ps.setString(11, row.productCode());
                    ps.setString(12, row.costCenter());
                    ps.setString(13, row.branch());
                });
    }

    @Bean
    @StepScope
    JdbcCursorItemReader<BalanceComparison> comparisonReader(DataSource dataSource,
                                                            @Value("#{jobParameters['runId']}") String id) {
        return new JdbcCursorItemReaderBuilder<BalanceComparison>()
                .name("comparisonReader")
                .dataSource(dataSource)
                .sql("""
                        select loan_id, balance_type, currency,
                            max(case when source='ENTRIES_INTEREST' then amount end) authoritative,
                            max(case when source='GL_BALANCE' then amount end) reported,
                            max(case when source='GL_BALANCE' then debit end)
                                - max(case when source='ENTRIES_INTEREST' then debit end) feeder_debit,
                            max(case when source='ENTRIES_INTEREST' then credit end)
                                - max(case when source='GL_BALANCE' then credit end) feeder_credit
                        from recon_balance where run_id=?
                        group by loan_id,balance_type,currency order by loan_id,balance_type,currency
                        """)
                .preparedStatementSetter(ps -> ps.setObject(1, UUID.fromString(id)))
                .rowMapper((rs,n) -> ReconciliationService.compareAmounts(
                        new BalanceSnapshot.Key(rs.getString("loan_id"),rs.getString("balance_type"),
                                Currency.getInstance(rs.getString("currency"))),
                        rs.getBigDecimal("authoritative"),rs.getBigDecimal("reported"))
                        .withFeederAmounts(rs.getBigDecimal("feeder_debit"), rs.getBigDecimal("feeder_credit")))
                .build();
    }

    @Bean
    @StepScope
    ItemWriter<BalanceComparison> resultWriter(JdbcTemplate jdbc, @Value("#{jobParameters['runId']}") String id) {
        UUID runId = UUID.fromString(id);
        return chunk -> jdbc.batchUpdate("""
                insert into recon_result(run_id,loan_id,balance_type,currency,status,authoritative_amount,
                    reported_amount,difference,feeder_debit,feeder_credit) values(?,?,?,?,?,?,?,?,?,?)
                """, chunk.getItems(), chunk.size(), (ps, row) -> {
                    ps.setObject(1, runId);
                    ps.setString(2, row.key().loanId());
                    ps.setString(3, row.key().balanceType());
                    ps.setString(4, row.key().currency().getCurrencyCode());
                    ps.setString(5, row.status().name());
                    ps.setBigDecimal(6, row.authoritativeAmount());
                    ps.setBigDecimal(7, row.reportedAmount());
                    ps.setBigDecimal(8, row.difference());
                    ps.setBigDecimal(9, row.feederDebit());
                    ps.setBigDecimal(10, row.feederCredit());
                });
    }

    @Bean
    Job reconcile(JobRepository jobs, PlatformTransactionManager transactions, ArtifactService artifacts,
                  AdjustmentVerificationService verification,
                  WorkbookBalanceReader workbookReader, ItemWriter<BalanceSnapshot> balanceWriter,
                  JdbcCursorItemReader<BalanceComparison> comparisonReader, ItemWriter<BalanceComparison> resultWriter,
                  @Value("${reconciliation.chunk-size}") int chunkSize) {
        Step entries = importStep(ExtractType.ENTRIES_INTEREST, jobs, transactions, chunkSize, workbookReader, balanceWriter);
        Step gl = importStep(ExtractType.GL_BALANCE, jobs, transactions, chunkSize, workbookReader, balanceWriter);
        Step compare = new StepBuilder("compare",jobs).<BalanceComparison,BalanceComparison>chunk(chunkSize)
                .transactionManager(transactions).reader(comparisonReader).writer(resultWriter).build();
        Step worksheet = exportStep("prepareWorksheet", RunArtifact.WORKSHEET, jobs, transactions, artifacts);
        Step draft = exportStep("prepareFeederDraft", RunArtifact.FEEDER_DRAFT, jobs, transactions, artifacts);
        Step feeder = exportStep("prepareClientFeeder", RunArtifact.FINAL_FEEDER, jobs, transactions, artifacts);
        Step verify = new StepBuilder("verifyAdjustments", jobs).tasklet((contribution, context) -> {
            String id = contribution.getStepExecution().getJobParameters().getString("runId");
            verification.verify(UUID.fromString(id));
            return RepeatStatus.FINISHED;
        }, transactions).build();
        return new JobBuilder("reconcile",jobs).start(entries).next(gl).next(compare).next(worksheet)
                .next(verify).next(draft).next(feeder).build();
    }

    private Step exportStep(String name, RunArtifact artifact, JobRepository jobs,
                            PlatformTransactionManager transactions, ArtifactService artifacts) {
        return new StepBuilder(name, jobs).tasklet((contribution, context) -> {
            String id = contribution.getStepExecution().getJobParameters().getString("runId");
            artifacts.generate(UUID.fromString(id), artifact);
            return RepeatStatus.FINISHED;
        }, transactions).build();
    }

    private Step importStep(ExtractType source, JobRepository jobs, PlatformTransactionManager transactions, int size,
                            WorkbookBalanceReader reader, ItemWriter<BalanceSnapshot> writer) {
        return new StepBuilder(source.name(),jobs).<BalanceSnapshot,BalanceSnapshot>chunk(size)
                .transactionManager(transactions).reader(reader).writer(writer).build();
    }
}
