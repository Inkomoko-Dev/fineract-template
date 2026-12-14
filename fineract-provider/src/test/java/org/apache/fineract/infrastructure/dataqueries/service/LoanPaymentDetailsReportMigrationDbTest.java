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

import java.io.File;
import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@EnabledIfEnvironmentVariable(named = "CGLT864_REPORT_DB_URL", matches = ".+")
class LoanPaymentDetailsReportMigrationDbTest {

    private static final String REPORT_NAME = "Loan Payment Details Report";
    private static final String CHANGELOG_ROOT = "src/main/resources/db/changelog/tenant/";
    private static final String LEGACY_REPORT = "custom-changelog/CGLT-825_loan_payment_details_mfi_code.xml";
    private static final String ALL_PAYMENTS_REPORT = "custom-changelog/report-loan-payment-details.xml";
    private static final String MFI_REPORT = "parts/CGLT-825_posted_mfi_reporting.xml";
    private static final String SETTLEMENTS = """
            SELECT tx.id, loan.account_no
            FROM m_loan_topup topup
            JOIN m_account_transfer_transaction transfer ON transfer.account_transfer_details_id = topup.account_transfer_details_id
            JOIN m_loan_transaction tx ON tx.id = transfer.to_loan_transaction_id AND tx.loan_id = topup.closure_loan_id
            JOIN m_loan loan ON loan.id = topup.closure_loan_id
            """;
    private static final String LEDGER = """
            SELECT tx.id AS 'Transaction ID', loan.account_no AS 'Account Number/Loan ID', tx.transaction_date AS 'Transaction Date',
                loan.currency_code AS 'Currency', tx.amount AS 'Total Amount Paid', COALESCE(tx.principal_portion_derived, 0) AS 'Principal Paid',
                COALESCE(tx.interest_portion_derived, 0) AS 'Interest Paid',
                COALESCE(tx.fee_charges_portion_derived, 0) + COALESCE(tx.penalty_charges_portion_derived, 0)
                    + COALESCE(tx.overpayment_portion_derived, 0) + COALESCE(tx.unrecognized_income_portion, 0) AS 'Charges & Others Paid',
                pt.value AS 'Payment Type', pd.receipt_number AS 'Reference Number', pd.routing_code AS 'Payment Hub Transaction ID',
                pd.mfi_code AS 'MFI Code', CASE WHEN tx.is_reversed THEN 'Yes' ELSE 'No' END AS 'Is Reversed'
            FROM m_loan_transaction tx
            JOIN m_loan loan ON loan.id = tx.loan_id
            LEFT JOIN m_payment_detail pd ON pd.id = tx.payment_detail_id
            LEFT JOIN m_payment_type pt ON pt.id = pd.payment_type_id
            WHERE tx.id IN (%s)
            """;

    @ParameterizedTest(name = "Stored report reconciles on upgrade from legacy SQL = {0}")
    @ValueSource(booleans = { false, true })
    void migratedReportReconcilesWithTheLedger(boolean existingTenant) throws Exception {
        var server = new DriverManagerDataSource(System.getenv("CGLT864_REPORT_DB_URL"),
                System.getenv().getOrDefault("CGLT864_REPORT_DB_USER", "root"),
                System.getenv().getOrDefault("CGLT864_REPORT_DB_PASSWORD", ""));
        String schema = "cglt864_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = server.getConnection()) {
            var fixture = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(fixture);
            jdbc.execute("CREATE DATABASE " + schema);
            try {
                connection.setCatalog(schema);
                seed(fixture);
                applyMigrations(connection, jdbc, existingTenant);
                verifyStoredReport(jdbc);
            } finally {
                jdbc.execute("DROP DATABASE " + schema);
            }
        }
    }

    private void seed(SingleConnectionDataSource fixture) {
        var script = new ClassPathResource("loan-payment-details-report-fixture.sql", getClass());
        new ResourceDatabasePopulator(script).execute(fixture);
    }

    private void applyMigrations(Connection connection, JdbcTemplate jdbc, boolean existingTenant) throws Exception {
        Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
        var files = new FileSystemResourceAccessor(new File(CHANGELOG_ROOT));
        new Liquibase(LEGACY_REPORT, files, database).update("");
        if (existingTenant) {
            assertThat(paymentIds(runReport(jdbc, "-1", "-1", "-1", "", "2025-01-01", "2025-01-31"))).containsExactlyInAnyOrder(101L, 103L,
                    105L);
        }
        new Liquibase(ALL_PAYMENTS_REPORT, files, database).update("");
        new Liquibase(MFI_REPORT, files, database).update("");
    }

    private void verifyStoredReport(JdbcTemplate jdbc) {
        var allPayments = runReport(jdbc, "-1", "-1", "-1", "", "2025-01-01", "2025-01-31");
        assertReconciles(jdbc, allPayments, 101L, 102L, 103L, 104L, 105L, 106L, 107L, 108L);
        assertReconciles(jdbc, runReport(jdbc, "0", "0", "-1", "", "2025-01-01", "2025-01-31"), 101L, 102L, 103L, 104L, 105L, 106L,
                107L, 108L);
        assertReconciles(jdbc, runReport(jdbc, "1", "KES", "2", "", "2025-01-01", "2025-01-31"), 101L);
        assertReconciles(jdbc, runReport(jdbc, "3", "KES", "2", "", "2025-01-01", "2025-01-31"), 105L);
        assertReconciles(jdbc, runReport(jdbc, "-1", "-1", "2", "", "2025-01-01", "2025-01-31"), 101L, 102L, 103L, 104L, 105L, 106L,
                108L);
        assertReconciles(jdbc, runReport(jdbc, "-1", "KES", "2", "", "2025-01-03", "2025-01-06"), 103L, 104L, 105L, 106L);
        assertReconciles(jdbc, runReport(jdbc, "-1", "USD", "-1", "", "2025-01-01", "2025-01-31"), 108L);
        assertReconciles(jdbc, runReport(jdbc, "-1", "-1", "-1", "MFI-A", "2025-01-01", "2025-01-31"), 101L);
        assertReconciles(jdbc, runReport(jdbc, "-1", "-1", "-1", "mfi-a", "2025-01-01", "2025-01-31"), 103L);
        assertThat(runReport(jdbc, "-1", "-1", "-1", "", "2025-01-08", "2025-01-31")).isEmpty();

        assertThat(jdbc.queryForList("""
                SELECT link.report_parameter_name
                FROM stretchy_report report
                JOIN stretchy_report_parameter link ON link.report_id = report.id
                WHERE report.report_name = ?
                """, String.class, REPORT_NAME)).containsExactlyInAnyOrder("paymentTypeId", "paymentMfiCode");

        var loansById = payments(allPayments).stream().collect(Collectors.toMap(Payment::id, Payment::accountNumber));
        assertThat(jdbc.query(SETTLEMENTS, (row, index) -> Map.entry(row.getLong("id"), row.getString("account_no"))))
                .containsExactlyInAnyOrder(Map.entry(105L, "OLD-TYPED"), Map.entry(106L, "OLD-UNTYPED"))
                .allSatisfy(settlement -> assertThat(loansById).containsEntry(settlement.getKey(), settlement.getValue()));

        assertThat(allPayments).filteredOn(row -> ((Number) row.get("Transaction ID")).longValue() == 103L).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("Created By", "poster").containsEntry("Reversed By", "reverser"));
    }

    private List<Map<String, Object>> runReport(JdbcTemplate jdbc, String paymentType, String currency, String office, String mfiCode,
            String start, String end) {
        String sql = jdbc.queryForObject("SELECT report_sql FROM stretchy_report WHERE report_name = ?", String.class, REPORT_NAME);
        sql = sql.replace("${paymentTypeId}", paymentType).replace("${currencyId}", currency).replace("${officeId}", office)
                .replace("${paymentMfiCode}", mfiCode).replace("${startDate}", start).replace("${endDate}", end);
        assertThat(sql).doesNotContain("${");
        return jdbc.queryForList(sql);
    }

    private List<Long> paymentIds(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> ((Number) row.get("Transaction ID")).longValue()).toList();
    }

    private void assertReconciles(JdbcTemplate jdbc, List<Map<String, Object>> rows, Long... expectedIds) {
        assertThat(paymentIds(rows)).containsExactlyInAnyOrder(expectedIds);
        String ids = List.of(expectedIds).stream().map(String::valueOf).collect(Collectors.joining(", "));
        var expected = payments(jdbc.queryForList(LEDGER.formatted(ids)));
        var actual = payments(rows);
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(totalsByCurrency(actual)).isEqualTo(totalsByCurrency(expected));
    }

    private Map<String, BigDecimal> totalsByCurrency(List<Payment> payments) {
        return payments.stream().collect(
                Collectors.groupingBy(Payment::currency, Collectors.reducing(BigDecimal.ZERO, Payment::amount, BigDecimal::add)));
    }

    private List<Payment> payments(List<Map<String, Object>> rows) {
        return rows.stream()
                .map(row -> new Payment(((Number) row.get("Transaction ID")).longValue(), (String) row.get("Account Number/Loan ID"),
                        LocalDate.parse(row.get("Transaction Date").toString()), (String) row.get("Currency"),
                        (BigDecimal) row.get("Total Amount Paid"), (BigDecimal) row.get("Principal Paid"), (BigDecimal) row.get("Interest Paid"),
                        (BigDecimal) row.get("Charges & Others Paid"), (String) row.get("Payment Type"), (String) row.get("Reference Number"),
                        (String) row.get("Payment Hub Transaction ID"), (String) row.get("MFI Code"), (String) row.get("Is Reversed")))
                .toList();
    }

    private record Payment(long id, String accountNumber, LocalDate date, String currency, BigDecimal amount, BigDecimal principal,
            BigDecimal interest, BigDecimal chargesAndOthers, String paymentType, String reference, String hubId, String mfiCode,
            String reversed) {}
}
