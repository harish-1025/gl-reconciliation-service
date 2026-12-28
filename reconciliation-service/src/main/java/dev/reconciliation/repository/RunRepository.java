package dev.reconciliation.repository;

import dev.reconciliation.entity.BalanceComparison;
import dev.reconciliation.entity.BalanceSnapshot;
import dev.reconciliation.entity.ExtractType;
import dev.reconciliation.entity.RunView;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.stream.Stream;

@Repository
public class RunRepository {
    private final JdbcClient db;
    private final JdbcTemplate jdbc;

    public RunRepository(JdbcClient db, JdbcTemplate jdbc) {
        this.db = db;
        this.jdbc = jdbc;
    }

    public UUID create(String cycle, LocalDate executionDate) {
        UUID id = UUID.randomUUID();
        db.sql("insert into recon_run(id,cycle,status,execution_date,feeder_status) values (:id,:cycle,'WAITING',:date,:feeder)")
                .param("id", id).param("cycle", cycle).param("date", executionDate, java.sql.Types.DATE)
                .param("feeder", executionDate == null ? "NOT_REQUESTED" : "PENDING").update();
        return id;
    }

    public void lock(UUID id) {
        db.sql("select id from recon_run where id=? for update").param(id).query(UUID.class).optional()
                .orElseThrow(RunRepository::unknownRun);
    }

    public RunView view(UUID id) {
        return db.sql("""
                select r.id, r.cycle, r.status, r.failure, r.verification_done,
                    r.execution_date, coalesce(r.feeder_status,'NOT_REQUESTED') feeder_status, r.feeder_message,
                    array(select p.loan_id from recon_review_pn p where p.run_id=r.id
                          and r.status='COMPLETED' order by p.loan_id) review_pns,
                    exists(select 1 from recon_upload where run_id=r.id and source='ENTRIES_INTEREST') has_entries,
                    exists(select 1 from recon_upload where run_id=r.id and source='GL_BALANCE') has_gl,
                    (select count(*) from recon_result where run_id=r.id and status='MATCHED') matches,
                    (select count(*) from recon_result where run_id=r.id and status<>'MATCHED') discrepancies
                from recon_run r where id=?
                """).param(id).query((rs, n) -> {
                    String status = rs.getString("status");
                    boolean done = "COMPLETED".equals(status);
                    List<ExtractType> received = new ArrayList<>(2);
                    if (rs.getBoolean("has_entries")) received.add(ExtractType.ENTRIES_INTEREST);
                    if (rs.getBoolean("has_gl")) received.add(ExtractType.GL_BALANCE);
                    boolean verified = done && rs.getBoolean("verification_done");
                    List<String> issues = Arrays.stream((Object[]) rs.getArray("review_pns").getArray())
                            .map(Object::toString).toList();
                    String verificationStatus;
                    if (verified) {
                        verificationStatus = issues.isEmpty() ? "PASSED" : "REVIEW_REQUIRED";
                    } else {
                        verificationStatus = done || "FAILED".equals(status) ? "NOT_RUN" : "PENDING";
                    }
                    return new RunView(id, rs.getString("cycle"), status, rs.getString("failure"), received,
                            done ? rs.getLong("matches") : 0, done ? rs.getLong("discrepancies") : 0,
                            verificationStatus, verified ? issues.size() : null, issues,
                            rs.getObject("execution_date", LocalDate.class), rs.getString("feeder_status"),
                            rs.getString("feeder_message"));
                }).optional().orElseThrow(RunRepository::unknownRun);
    }

    public Optional<String> digest(UUID id, ExtractType source) {
        return db.sql("select digest from recon_upload where run_id=? and source=?")
                .params(id, source.name()).query(String.class).optional();
    }

    public void register(UUID id, ExtractType source, String name, String digest) {
        db.sql("insert into recon_upload(run_id,source,stored_name,digest) values(?,?,?,?)")
                .params(id, source.name(), name, digest).update();
        db.sql("""
                update recon_run set status='READY' where id=? and status='WAITING'
                and (select count(*) from recon_upload where run_id=?)=2
                """).params(id,id).update();
    }

    public String file(UUID id, ExtractType source) {
        return db.sql("select stored_name from recon_upload where run_id=? and source=?")
                .params(id, source.name()).query(String.class).single();
    }

    public Optional<UUID> nextReady() {
        return db.sql("select id from recon_run where status='READY' order by created_at,id limit 1")
                .query(UUID.class).optional();
    }

    public boolean claim(UUID id) {
        return db.sql("update recon_run set status='PROCESSING' where id=? and status='READY'").param(id).update()==1;
    }

    public void complete(UUID id) {
        db.sql("update recon_run set status='COMPLETED' where id=?").param(id).update();
    }

    public void feederStatus(UUID id, String status, String message) {
        db.sql("update recon_run set feeder_status=:status, feeder_message=:message where id=:id")
                .param("status", status).param("message", message, java.sql.Types.VARCHAR).param("id", id).update();
    }

    public void fail(UUID id, String reason) {
        db.sql("update recon_run set status='FAILED', failure=? where id=?")
                .params(reason.substring(0, Math.min(500, reason.length())),id).update();
    }

    public void markInterrupted() {
        db.sql("""
                update recon_run set status='FAILED', failure='Worker stopped during import. Submit a fresh run.'
                where status='PROCESSING'
                """).update();
    }

    public List<BalanceComparison> discrepancies(UUID id, int offset, int limit) {
        var run = view(id);
        if (!"COMPLETED".equals(run.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Results require a completed run");
        }
        return db.sql("""
                select * from recon_result where run_id=? and status<>'MATCHED'
                order by loan_id, balance_type, currency limit ? offset ?
                """).params(id,limit,offset).query(RunRepository::comparison).list();
    }

    /** The export step consumes and closes this cursor in its batch transaction. */
    public Stream<BalanceComparison> exportRows(UUID id, boolean feederOnly) {
        String sql = "select * from recon_result where run_id=?"
                + (feederOnly ? " and status='MISMATCH' and difference<>0" : "")
                + " order by loan_id, balance_type, currency";
        return jdbc.queryForStream(connection -> {
            var statement = connection.prepareStatement(sql);
            statement.setObject(1, id);
            statement.setFetchSize(250);
            return statement;
        }, RunRepository::comparison);
    }

    private static BalanceComparison comparison(ResultSet rs, int rowNumber) throws SQLException {
        return new BalanceComparison(
                new BalanceSnapshot.Key(rs.getString("loan_id"), rs.getString("balance_type"),
                        Currency.getInstance(rs.getString("currency"))),
                BalanceComparison.Status.valueOf(rs.getString("status")), rs.getBigDecimal("authoritative_amount"),
                rs.getBigDecimal("reported_amount"), rs.getBigDecimal("difference"),
                rs.getBigDecimal("feeder_debit"), rs.getBigDecimal("feeder_credit"));
    }

    private static ResponseStatusException unknownRun() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown run");
    }
}
