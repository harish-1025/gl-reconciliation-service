package dev.reconciliation.service;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdjustmentVerificationService {
    private final JdbcClient db;

    public AdjustmentVerificationService(JdbcClient db) {
        this.db = db;
    }

    @Transactional
    public void verify(UUID runId) {
        db.sql("delete from recon_review_pn where run_id=?").param(runId).update();
        // SQL decimal arithmetic preserves the signs and scale used in worksheet preparation.
        // IS NOT TRUE also catches an unknown result when a source or an operand is missing.
        db.sql("""
                insert into recon_review_pn(run_id, loan_id)
                select distinct run_id, loan_id
                from (
                    select r.run_id, r.loan_id, e.opening_balance, e.amount as closing_balance,
                           e.debit as entries_debit, e.credit as entries_credit,
                           g.debit - r.feeder_debit as reconstructed_debit,
                           g.credit + r.feeder_credit as reconstructed_credit
                    from recon_result r
                    left join recon_balance g on g.run_id=r.run_id and g.source='GL_BALANCE'
                        and g.loan_id=r.loan_id and g.balance_type=r.balance_type and g.currency=r.currency
                    left join recon_balance e on e.run_id=r.run_id and e.source='ENTRIES_INTEREST'
                        and e.loan_id=r.loan_id and e.balance_type=r.balance_type and e.currency=r.currency
                    where r.run_id=?
                ) balances
                where (opening_balance=0 and reconstructed_debit=entries_debit
                       and reconstructed_credit=entries_credit
                       and reconstructed_debit + reconstructed_credit=closing_balance) is not true
                """).param(runId).update();
        db.sql("update recon_run set verification_done=true where id=?").param(runId).update();
    }
}
