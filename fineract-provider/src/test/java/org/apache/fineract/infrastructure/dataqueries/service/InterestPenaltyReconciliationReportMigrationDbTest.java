/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.dataqueries.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import liquibase.Liquibase;
import liquibase.changelog.ChangeLogHistoryServiceFactory;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.lockservice.LockServiceFactory;
import liquibase.resource.FileSystemResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@EnabledIfEnvironmentVariable(named = "CGLT766_REPORT_DB_URL", matches = ".+")
class InterestPenaltyReconciliationReportMigrationDbTest {

    private static final String RECEIVABLE = "Interest and Penalty Receivable Report";
    private static final String RECEIVED = "Interest and Penalty Received Report";
    private static final String CHANGELOG_ROOT = "src/main/resources/db/changelog/tenant/";
    private static final String CHANGELOG = "custom-changelog/CGLT-766_interest_penalty_reconciliation_reports.xml";
    private static final String FIRST_CHANGESET_OF_THE_TWO_REPORTS = "CGLT-766-param-receivableViewSelect";
    private static final List<String> CHANGESETS_OF_THE_TWO_REPORTS = List.of("CGLT-766-param-receivableViewSelect",
            "CGLT-766-param-receivedViewSelect", "CGLT-766-receivable-report", "CGLT-766-receivable-report-count",
            "CGLT-766-received-report", "CGLT-766-received-report-count", "CGLT-766-receivable-report-permission",
            "CGLT-766-received-report-permission", "CGLT-766-report-grants", "CGLT-766-remove-split-reports");
    private static final String FROM = "2025-01-01";
    private static final String TO = "2025-03-31";
    private static final List<String> RECEIVABLE_MOVEMENTS = List.of("Interest Accrued", "Interest Accrual Reversals", "Interest Received",
            "Interest Receipt Reversals", "Net Interest Received", "Interest Waived", "Interest Written Off", "Interest Adjustments",
            "Interest Waiver/Write-off Reversals", "Interest Receivable Movement", "Interest Waived - Not Posted",
            "Interest Cancelled - Not Accrued", "Penalty Charged", "Penalty Accrued", "Penalty Accrual Reversals", "Penalty Received",
            "Penalty Receipt Reversals", "Net Penalty Received", "Penalty Waived", "Penalty Written Off", "Penalty Adjustments",
            "Penalty Waiver/Write-off Reversals", "Penalty Receivable Movement", "Penalty Receivable Movement (Accrual Basis)",
            "Penalty Waived - Not Posted", "GL Interest Receivable Movement", "GL Penalty Receivable Movement");
    private static final List<String> RECEIVED_AMOUNTS = List.of("Interest Received", "Interest Reversals", "Net Interest Received",
            "Penalty Received", "Penalty Reversals", "Net Penalty Received", "GL Interest Credited", "GL Penalty Credited",
            "Variance (CBS - GL)");
    private static final String LEDGER = """
            SELECT COALESCE(SUM(CASE WHEN je.type_enum = 2 THEN je.amount ELSE -je.amount END), 0)
            FROM acc_gl_journal_entry je
            JOIN m_loan_transaction tx ON tx.id = je.loan_transaction_id
            JOIN m_loan loan ON loan.id = tx.loan_id
            WHERE loan.id = ? AND je.entry_date <= ? AND je.account_id IN (
                SELECT mapping.gl_account_id FROM acc_product_mapping mapping
                WHERE mapping.product_id = loan.product_id AND mapping.financial_account_type IN (7, 9))
            """;

    @Test
    void mergedSplitReportsAreReplacedByTwoReportsAndTheirGrantsCarryOver() throws Exception {
        withSchema((connection, jdbc) -> {
            migrate(connection, CHANGELOG_ROOT, changesetsBefore(FIRST_CHANGESET_OF_THE_TWO_REPORTS));
            assertThat(reportNames(jdbc)).hasSize(7);
            grant(jdbc, "Branch Viewer", "READ_Interest and Penalty Receivable - Loan Summary",
                    "READ_Interest and Penalty Received - Transactions");
            grant(jdbc, "Exceptions Reviewer", "READ_Interest and Penalty Reconciliation - Exceptions");

            migrate(connection, CHANGELOG_ROOT, null);

            assertThat(reportNames(jdbc)).containsExactlyInAnyOrder(RECEIVABLE, RECEIVED);
            assertThat(jdbc.queryForList("SELECT code FROM m_permission", String.class)).containsExactlyInAnyOrder("READ_" + RECEIVABLE,
                    "READ_" + RECEIVED);
            assertThat(grants(jdbc)).containsExactlyInAnyOrder(entry("Branch Viewer", RECEIVABLE), entry("Branch Viewer", RECEIVED),
                    entry("Exceptions Reviewer", RECEIVABLE), entry("Finance Role", RECEIVABLE), entry("Finance Role", RECEIVED),
                    entry("CBS-Admin", RECEIVABLE), entry("CBS-Admin", RECEIVED));
            assertThat(parameters(jdbc, RECEIVABLE)).containsExactlyInAnyOrder("view", "startDate", "asOn", "officeId", "currencyId",
                    "loanProductId", "filterClientId", "filterLoanId");
            assertThat(parameters(jdbc, RECEIVED)).containsExactlyInAnyOrder("view", "startDate", "endDate", "officeId", "currencyId",
                    "loanProductId", "filterClientId", "filterLoanId");
            verifyReports(jdbc);
        });
    }

    @Test
    void databaseWhoseSplitReportsAndTheirGrantsAreAlreadyGoneStillGetsTheCurrentSqlAndGrants() throws Exception {
        withSchema((connection, jdbc) -> {
            migrate(connection, CHANGELOG_ROOT, null);
            jdbc.update("UPDATE stretchy_report SET report_sql = 'select 1', report_count_sql = NULL");
            jdbc.update("DELETE FROM m_role_permission");
            for (String id : CHANGESETS_OF_THE_TWO_REPORTS) {
                jdbc.update("DELETE FROM DATABASECHANGELOG WHERE ID = ?", id);
            }
            assertThat(reportNames(jdbc)).containsExactlyInAnyOrder(RECEIVABLE, RECEIVED);
            assertThat(storedSql(jdbc, RECEIVABLE)).isEqualTo("select 1");
            assertThat(grants(jdbc)).isEmpty();

            migrate(connection, CHANGELOG_ROOT, null);

            assertThat(jdbc.queryForList("SELECT ID FROM DATABASECHANGELOG WHERE EXECTYPE = 'EXECUTED' AND ID IN ("
                    + "'CGLT-766-receivable-report', 'CGLT-766-received-report', 'CGLT-766-report-grants')", String.class)).hasSize(3);
            assertThat(reportNames(jdbc)).containsExactlyInAnyOrder(RECEIVABLE, RECEIVED);
            assertThat(grants(jdbc)).containsExactlyInAnyOrder(entry("Finance Role", RECEIVABLE), entry("Finance Role", RECEIVED),
                    entry("CBS-Admin", RECEIVABLE), entry("CBS-Admin", RECEIVED));
            assertThat(parameters(jdbc, RECEIVABLE)).hasSize(8);
            assertThat(parameters(jdbc, RECEIVED)).hasSize(8);
            verifyReports(jdbc);
        });
    }

    @Test
    void reportSqlFixedInPlaceIsReappliedWithoutRestoringRevokedGrants(@TempDir Path root) throws Exception {
        withSchema((connection, jdbc) -> {
            migrate(connection, CHANGELOG_ROOT, null);
            jdbc.update("""
                    DELETE rp FROM m_role_permission rp
                    JOIN m_role r ON r.id = rp.role_id
                    JOIN m_permission p ON p.id = rp.permission_id
                    WHERE r.name = 'Finance Role' AND p.code = ?
                    """, "READ_" + RECEIVABLE);
            Integer applied = jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Integer.class);
            String xml = Files.readString(Path.of(CHANGELOG_ROOT, CHANGELOG));
            int end = xml.indexOf("]]></column>", xml.indexOf("<changeSet id=\"CGLT-766-receivable-report\""));
            Path edited = root.resolve(CHANGELOG);
            Files.createDirectories(edited.getParent());
            Files.writeString(edited, xml.substring(0, end) + "\n-- fixed in place" + xml.substring(end));
            assertThat(grants(jdbc)).doesNotContain(entry("Finance Role", RECEIVABLE));

            migrate(connection, root + "/", null);

            assertThat(storedSql(jdbc, RECEIVABLE)).endsWith("-- fixed in place");
            assertThat(jdbc.queryForObject("SELECT EXECTYPE FROM DATABASECHANGELOG WHERE ID = 'CGLT-766-receivable-report'", String.class))
                    .isEqualTo("RERAN");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Integer.class)).isEqualTo(applied);
            assertThat(grants(jdbc)).doesNotContain(entry("Finance Role", RECEIVABLE)).contains(entry("Finance Role", RECEIVED));
        });
    }

    private void verifyReports(JdbcTemplate jdbc) {
        var loans = byLoan(run(jdbc, RECEIVABLE, Map.of("view", "1")));
        assertThat(loans.keySet()).as("cash-basis loan 14 has no receivable").containsExactlyInAnyOrder(11L, 12L, 13L);
        var alpha = loans.get(11L);
        assertThat(alpha).containsEntry("Client ID", 1L).containsEntry("Client Name", "Alpha Traders")
                .containsEntry("Loan Account No", "000000011").containsEntry("Balance Validation Status", "OK");
        assertThat(String.valueOf(alpha.get("Disbursement Date"))).isEqualTo("2024-12-01");
        assertAmounts(alpha, "Opening Interest Receivable", "100.00", "Interest Accrued", "220.00", "Interest Received", "150.00",
                "Interest Receipt Reversals", "50.00", "Net Interest Received", "100.00", "Interest Waived", "20.00",
                "Interest Written Off", "200.00", "Interest Waiver/Write-off Reversals", "200.00", "Closing Interest Receivable", "200.00",
                "Penalty Charged", "33.33", "Penalty Received", "33.33", "Closing Penalty Receivable", "0.00", "Combined GL Balance",
                "200.00", "GL Variance (Subledger - GL)", "0.00");
        var beta = loans.get(12L);
        assertThat(beta).containsEntry("Balance Validation Status", "OK");
        assertAmounts(beta, "Interest Received", "80.00", "Interest Adjustments", "20.00", "Closing Interest Receivable", "200.00",
                "Penalty Charged", "40.00", "Penalty Received", "10.00", "Closing Penalty Receivable", "30.00", "GL Interest Receivable",
                "200.00", "GL Penalty Receivable", "30.00", "GL Variance (Subledger - GL)", "0.00");
        var gamma = loans.get(13L);
        assertThat(gamma).containsEntry("Balance Validation Status", "NEGATIVE PENALTY RECEIVABLE (waiver without charge)");
        assertAmounts(gamma, "Penalty Waived", "166.44", "Closing Penalty Receivable", "-166.44", "GL Variance (Subledger - GL)", "0.00");
        loans.forEach((loanId, row) -> {
            assertThat(amount(row, "Closing Interest Receivable")).as("TC-02 interest, loan %s", loanId)
                    .isEqualByComparingTo(amount(row, "Opening Interest Receivable").add(amount(row, "Interest Accrued"))
                            .subtract(amount(row, "Interest Accrual Reversals")).subtract(amount(row, "Net Interest Received"))
                            .subtract(amount(row, "Interest Waived")).subtract(amount(row, "Interest Written Off"))
                            .subtract(amount(row, "Interest Adjustments")).add(amount(row, "Interest Waiver/Write-off Reversals")));
            assertThat(amount(row, "Closing Penalty Receivable")).as("TC-02 penalty, loan %s", loanId)
                    .isEqualByComparingTo(amount(row, "Opening Penalty Receivable").add(amount(row, "Penalty Charged"))
                            .subtract(amount(row, "Net Penalty Received")).subtract(amount(row, "Penalty Waived"))
                            .subtract(amount(row, "Penalty Written Off")).subtract(amount(row, "Penalty Adjustments"))
                            .add(amount(row, "Penalty Waiver/Write-off Reversals")));
            assertThat(amount(row, "Combined GL Balance")).as("TC-05 GL tie-out, loan %s", loanId)
                    .isEqualByComparingTo(jdbc.queryForObject(LEDGER, BigDecimal.class, loanId, TO));
        });

        var drillDown = run(jdbc, RECEIVABLE, Map.of("view", "3"));
        for (long loanId : List.of(11L, 12L, 13L)) {
            var rows = rowsOf(drillDown, loanId);
            var total = single(rows, "Loan Total");
            for (String column : RECEIVABLE_MOVEMENTS) {
                assertThat(sum(rows, "Transaction", column)).as("TC-06 %s, loan %s", column, loanId)
                        .isEqualByComparingTo(amount(total, column));
            }
            assertThat(amount(total, "Combined GL Opening Balance").add(amount(total, "GL Interest Receivable Movement"))
                    .add(amount(total, "GL Penalty Receivable Movement")).add(amount(total, "GL Timing Differences")))
                            .as("GL opening + movement + timing, loan %s", loanId)
                            .isEqualByComparingTo(amount(total, "Combined GL Balance"));
        }
        assertThat(rowsOf(drillDown, 11L)).filteredOn(row -> Long.valueOf(107L).equals(row.get("Transaction ID"))).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("Transaction Type", "Write-off").containsEntry("Reversed", "Yes"));
        assertThat(rowsOf(drillDown, 12L)).extracting(row -> row.get("Transaction Type")).contains("Receipt", "Goodwill Credit");

        var glAccounts = run(jdbc, RECEIVABLE, Map.of("view", "4")).stream()
                .collect(Collectors.toMap(
                        row -> (String) Objects.requireNonNullElse(row.get("Interest Receivable GL"), row.get("Penalty Receivable GL")),
                        row -> row));
        assertThat(glAccounts.keySet()).containsExactlyInAnyOrder("1161-01", "1161-02", "1162-02");
        glAccounts.values()
                .forEach(row -> assertAmounts(row, "GL Variance (Subledger - GL)", "0.00", "GL Postings Outside Report Scope", "0.00"));
        assertThat(glAccounts.get("1161-02")).containsEntry("Balance Validation Status", "RECONCILED");
        assertThat(glAccounts.get("1162-02")).containsEntry("Balance Validation Status", "RECONCILED");
        assertThat(glAccounts.get("1161-01")).as("zero variance does not hide a negative balance")
                .containsEntry("Balance Validation Status", "1 LOANS WITH NEGATIVE BALANCES");

        assertThat(byLoan(run(jdbc, RECEIVABLE, Map.of("view", "5"))).keySet()).containsExactly(13L);
        assertThat(byLoan(run(jdbc, RECEIVABLE, Map.of("view", "1", "officeId", "3"))).keySet()).containsExactly(12L);
        assertThat(byLoan(run(jdbc, RECEIVABLE, Map.of("view", "1", "filterLoanId", "11"))).keySet()).containsExactly(11L);
        assertThat(byLoan(run(jdbc, RECEIVABLE, Map.of("view", "1", "filterClientId", "3"))).keySet()).containsExactly(13L);
        assertThat(byLoan(run(jdbc, RECEIVABLE, Map.of("view", "1", "startDate", "2025-03-01"))).get(11L))
                .satisfies(row -> assertAmounts(row, "Opening Interest Receivable", "220.00", "Closing Interest Receivable", "200.00"));

        var receipts = run(jdbc, RECEIVED, Map.of("view", "1"));
        assertThat(receipts).extracting(row -> row.get("Transaction ID")).containsExactlyInAnyOrder(103L, 104L, 122L, 123L, 141L, 142L);
        for (var row : receipts) {
            var tx = jdbc.queryForMap("""
                    SELECT tx.transaction_date, ROUND(COALESCE(tx.interest_portion_derived, 0), 2) AS interest,
                        ROUND(COALESCE(tx.penalty_charges_portion_derived, 0), 2) AS penalty, pd.receipt_number
                    FROM m_loan_transaction tx LEFT JOIN m_payment_detail pd ON pd.id = tx.payment_detail_id WHERE tx.id = ?
                    """, row.get("Transaction ID"));
            assertThat(String.valueOf(row.get("Transaction Date / Period"))).as("TC-03 date")
                    .isEqualTo(String.valueOf(tx.get("transaction_date")));
            assertThat(row.get("Receipt Reference")).as("TC-03 reference").isEqualTo(tx.get("receipt_number"));
            assertThat(amount(row, "Interest Received")).as("TC-03 interest").isEqualByComparingTo((BigDecimal) tx.get("interest"));
            assertThat(amount(row, "Penalty Received")).as("TC-03 penalty").isEqualByComparingTo((BigDecimal) tx.get("penalty"));
            assertThat(amount(row, "Variance (CBS - GL)")).isEqualByComparingTo("0");
        }
        var receiptTypes = receipts.stream().collect(Collectors.toMap(row -> (Long) row.get("Transaction ID"), row -> row));
        assertThat(receiptTypes.get(122L)).containsEntry("Transaction Type", "Merchant Issued Refund")
                .containsEntry("Reconciliation Status", "Matched");
        assertThat(receiptTypes.get(123L)).containsEntry("Transaction Type", "Payout Refund").containsEntry("Reconciliation Status",
                "Matched");
        assertThat(receiptTypes.get(104L)).containsEntry("Reversed", "Yes").containsEntry("Reconciliation Status", "Reversed");
        assertThat(receiptTypes.get(141L)).containsEntry("Matched Entry", "Income").containsEntry("Interest Income GL", "4070-01");

        var receivedLoans = byLoan(run(jdbc, RECEIVED, Map.of("view", "2")));
        assertAmounts(receivedLoans.get(11L), "Interest Received", "150.00", "Interest Reversals", "50.00", "Net Interest Received",
                "100.00", "Net Penalty Received", "33.33");
        assertAmounts(receivedLoans.get(12L), "Net Interest Received", "80.00", "Net Penalty Received", "10.00");
        assertAmounts(receivedLoans.get(14L), "Interest Received", "65.00", "Interest Reversals", "25.00", "Net Interest Received", "40.00",
                "Net Penalty Received", "5.00");
        receivedLoans.forEach((loanId, row) -> assertThat(amount(row, "Net Interest Received")).as("TC-04, loan %s", loanId)
                .isEqualByComparingTo(amount(row, "Interest Received").subtract(amount(row, "Interest Reversals"))));

        var receivedDrillDown = run(jdbc, RECEIVED, Map.of("view", "3"));
        for (long loanId : List.of(11L, 12L, 14L)) {
            var rows = rowsOf(receivedDrillDown, loanId);
            var total = single(rows, "Loan Total");
            for (String column : RECEIVED_AMOUNTS) {
                assertThat(sum(rows, "Transaction", column)).as("TC-06 %s, loan %s", column, loanId)
                        .isEqualByComparingTo(amount(total, column));
            }
        }

        assertThat(run(jdbc, RECEIVED, Map.of("view", "4"))).isNotEmpty().allSatisfy(
                row -> assertThat(row).containsEntry("Row Type", "GL Summary").containsEntry("Reconciliation Status", "RECONCILED"));
        assertThat(byLoan(run(jdbc, RECEIVED, Map.of("view", "2", "startDate", "2025-03-01", "filterLoanId", "14"))).get(14L))
                .as("a window holding only a reversed receipt nets to zero").satisfies(row -> assertAmounts(row, "Interest Received",
                        "25.00", "Interest Reversals", "25.00", "Net Interest Received", "0.00"));

        for (String view : List.of("1", "2", "3", "4", "5")) {
            verifyPaging(jdbc, RECEIVABLE, view);
        }
        for (String view : List.of("1", "2", "3", "4")) {
            verifyPaging(jdbc, RECEIVED, view);
        }
    }

    private void verifyPaging(JdbcTemplate jdbc, String report, String view) {
        var all = run(jdbc, report, Map.of("view", view));
        String countSql = substitute(
                jdbc.queryForObject("SELECT report_count_sql FROM stretchy_report WHERE report_name = ?", String.class, report),
                Map.of("view", view));
        assertThat(jdbc.queryForObject(countSql, Long.class)).as("%s view %s count", report, view).isEqualTo(all.size());
        var paged = new ArrayList<Map<String, Object>>();
        for (int offset = 0; offset < all.size(); offset += 4) {
            paged.addAll(run(jdbc, report, Map.of("view", view, "limit", "4", "offset", String.valueOf(offset))));
        }
        assertThat(paged).as("%s view %s pages", report, view).isEqualTo(all);
    }

    private List<Map<String, Object>> run(JdbcTemplate jdbc, String report, Map<String, String> params) {
        return jdbc.queryForList(substitute(storedSql(jdbc, report), params));
    }

    private String substitute(String sql, Map<String, String> params) {
        var values = new HashMap<String, String>();
        values.put("officeId", "1");
        values.put("currencyId", "-1");
        values.put("loanProductId", "-1");
        values.put("filterClientId", "-1");
        values.put("filterLoanId", "-1");
        values.put("startDate", FROM);
        values.put("asOn", TO);
        values.put("endDate", TO);
        values.put("currentUserHierarchy", ".");
        values.put("limit", "100000");
        values.put("offset", "0");
        values.putAll(params);
        for (var value : values.entrySet()) {
            sql = sql.replace("${" + value.getKey() + "}", value.getValue());
        }
        assertThat(sql).doesNotContain("${");
        return sql;
    }

    private String storedSql(JdbcTemplate jdbc, String report) {
        return jdbc.queryForObject("SELECT report_sql FROM stretchy_report WHERE report_name = ?", String.class, report);
    }

    private Map<Long, Map<String, Object>> byLoan(List<Map<String, Object>> rows) {
        var loans = new LinkedHashMap<Long, Map<String, Object>>();
        rows.stream().filter(row -> "Loan".equals(row.get("Row Type"))).forEach(row -> loans.put((Long) row.get("Loan ID"), row));
        return loans;
    }

    private List<Map<String, Object>> rowsOf(List<Map<String, Object>> rows, long loanId) {
        return rows.stream().filter(row -> Long.valueOf(loanId).equals(row.get("Loan ID"))).toList();
    }

    private Map<String, Object> single(List<Map<String, Object>> rows, String rowType) {
        return rows.stream().filter(row -> rowType.equals(row.get("Row Type"))).reduce((a, b) -> {
            throw new AssertionError("more than one " + rowType + " row");
        }).orElseThrow();
    }

    private BigDecimal sum(List<Map<String, Object>> rows, String rowType, String column) {
        return rows.stream().filter(row -> rowType.equals(row.get("Row Type"))).map(row -> amount(row, column)).reduce(BigDecimal.ZERO,
                BigDecimal::add);
    }

    private static BigDecimal amount(Map<String, Object> row, String column) {
        assertThat(row).containsKey(column);
        Object value = row.get(column);
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }

    private static void assertAmounts(Map<String, Object> row, String... columnsAndAmounts) {
        for (int i = 0; i < columnsAndAmounts.length; i += 2) {
            assertThat(amount(row, columnsAndAmounts[i])).as("%s of loan %s", columnsAndAmounts[i], row.get("Loan ID"))
                    .isEqualByComparingTo(columnsAndAmounts[i + 1]);
        }
    }

    private List<String> reportNames(JdbcTemplate jdbc) {
        return jdbc.queryForList("SELECT report_name FROM stretchy_report", String.class);
    }

    private List<String> parameters(JdbcTemplate jdbc, String report) {
        return jdbc.queryForList("""
                SELECT link.report_parameter_name FROM stretchy_report report
                JOIN stretchy_report_parameter link ON link.report_id = report.id
                WHERE report.report_name = ?
                """, String.class, report);
    }

    private List<Map.Entry<String, String>> grants(JdbcTemplate jdbc) {
        return jdbc.query("""
                SELECT r.name, p.entity_name FROM m_role_permission rp
                JOIN m_role r ON r.id = rp.role_id
                JOIN m_permission p ON p.id = rp.permission_id
                """, (row, index) -> Map.entry(row.getString(1), row.getString(2)));
    }

    private void grant(JdbcTemplate jdbc, String role, String... codes) {
        for (String code : codes) {
            jdbc.update("INSERT INTO m_role_permission SELECT r.id, p.id FROM m_role r JOIN m_permission p ON p.code = ? WHERE r.name = ?",
                    code, role);
        }
    }

    private int changesetsBefore(String id) throws Exception {
        var ids = Pattern.compile("<changeSet id=\"([^\"]+)\"").matcher(Files.readString(Path.of(CHANGELOG_ROOT, CHANGELOG))).results()
                .map(match -> match.group(1)).toList();
        assertThat(ids).contains(id);
        return ids.indexOf(id);
    }

    private void migrate(Connection connection, String root, Integer changesets) throws Exception {
        ChangeLogHistoryServiceFactory.getInstance().resetAll();
        LockServiceFactory.getInstance().resetAll();
        Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
        var liquibase = new Liquibase(CHANGELOG, new FileSystemResourceAccessor(new File(root)), database);
        if (changesets == null) {
            liquibase.update("");
        } else {
            liquibase.update(changesets, "");
        }
        connection.setAutoCommit(true);
    }

    private void withSchema(SchemaTest test) throws Exception {
        var server = new DriverManagerDataSource(System.getenv("CGLT766_REPORT_DB_URL"),
                System.getenv().getOrDefault("CGLT766_REPORT_DB_USER", "root"),
                System.getenv().getOrDefault("CGLT766_REPORT_DB_PASSWORD", ""));
        String schema = "cglt766_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = server.getConnection()) {
            var fixture = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(fixture);
            jdbc.execute("CREATE DATABASE " + schema);
            try {
                connection.setCatalog(schema);
                new ResourceDatabasePopulator(new ClassPathResource("interest-penalty-reconciliation-report-fixture.sql", getClass()))
                        .execute(fixture);
                test.run(connection, jdbc);
            } finally {
                jdbc.execute("DROP DATABASE " + schema);
            }
        }
    }

    @FunctionalInterface
    private interface SchemaTest {

        void run(Connection connection, JdbcTemplate jdbc) throws Exception;
    }
}
