package dev.reconciliation.service;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

@Component
public class ClientFeederWriter {
    private static final DateTimeFormatter BOOKING_DATE = DateTimeFormatter.ofPattern("dd-MM-uuuu");
    private static final String SELECT_ROWS = """
            with gl_lookup as (
                select loan_id, currency, product_code, cost_center, branch,
                       row_number() over (partition by loan_id, currency order by source_row) as position_in_extract
                from recon_balance where run_id=? and source='GL_BALANCE'
            )
            select r.loan_id, r.balance_type, r.feeder_debit, r.feeder_credit,
                   g.product_code, g.currency, g.cost_center, g.branch
            from recon_result r
            left join gl_lookup g on g.loan_id=r.loan_id and g.currency=r.currency and g.position_in_extract=1
            where r.run_id=? and r.difference<>0 and r.balance_type in (
                'ACCPRINCIPALINT','ACCPRINCIPALINTSP','DUEPRINCIPALINT','DUEPRINCIPALINTSP',
                'PDLPRINCIPALINT','PDLPRINCIPALINTSP')
            order by r.balance_type, r.loan_id, r.currency
            """;

    private final JdbcTemplate jdbc;

    public ClientFeederWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private record Line(String pn, String type, BigDecimal debit, BigDecimal credit, String product,
                        String currency, String costCenter, String branch) {}

    /** Returns a missing-input message if the temporary file must be discarded. */
    public String write(UUID id, LocalDate date, Path temporary) throws IOException {
        try (var rows = jdbc.queryForStream(connection -> {
                 var statement = connection.prepareStatement(SELECT_ROWS);
                 statement.setObject(1, id);
                 statement.setObject(2, id);
                 statement.setFetchSize(250);
                 return statement;
             }, (rs, n) -> new Line(rs.getString("loan_id"), rs.getString("balance_type"),
                     rs.getBigDecimal("feeder_debit"), rs.getBigDecimal("feeder_credit"), rs.getString("product_code"),
                     rs.getString("currency"), rs.getString("cost_center"), rs.getString("branch")));
             var out = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8);
             var csv = new CSVPrinter(out, CSVFormat.DEFAULT)) {
            csv.printRecord("PN_NUMBER", "DEBIT_AMOUNT", "CREDIT_AMOUNT", "ICBS_GL_Account",
                    "ICBS_GL_Account_Description", "Product_Code", "Balance_Type_Description", "GL_CCY",
                    "GL_COST_CENTER", "GL_BRANCH", "BOOKING_DATE", "FileUpload_Date", "Flag");
            var iterator = rows.iterator();
            String booking = BOOKING_DATE.format(date);
            while (iterator.hasNext()) {
                Line line = iterator.next();
                if (line.debit() == null || line.credit() == null) {
                    return "Missing worksheet feeder amount for " + line.pn() + " / " + line.type();
                }
                if (line.product() == null || line.currency() == null || line.costCenter() == null || line.branch() == null) {
                    return "Incomplete GL product, currency, cost center or branch for " + line.pn() + " / " + line.type();
                }
                csv.printRecord(line.pn(), line.debit().stripTrailingZeros().toPlainString(),
                        line.credit().stripTrailingZeros().toPlainString(), "", "", line.product(), line.type(),
                        line.currency(), line.costCenter(), line.branch(), booking, "", "R");
            }
        }
        return null;
    }
}
