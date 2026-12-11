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
package org.apache.fineract.portfolio.creditdecision.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.OfficeAccessScope;
import org.apache.fineract.portfolio.client.domain.ClientIdentifierStatus;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionCatalogue;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.CreateProfileRequest;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogFilter;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogPageData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.ProfileData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.SaveDraftRequest;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.LoanDecisionData;
import org.apache.fineract.portfolio.creditdecision.exception.CreditDecisionLogNotFoundException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Runs the real migrations and the real SQL for the per-loan credit decision against a throw-away MySQL schema, with a
 * scripted decision engine in place of the network. Switched off unless CREDIT_DECISION_TEST_JDBC_URL is set. See
 * {@link CreditDecisionServiceDbTest} for how.
 */
@EnabledIfEnvironmentVariable(named = "CREDIT_DECISION_TEST_JDBC_URL", matches = ".+")
class CreditDecisionLoanServiceDbTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 9);

    /** Stands in for the decision engine: answers from a queue and remembers what it was asked. */
    private static final class ScriptedEngine implements CreditDecisionEngineTransport {

        final Deque<Object> script = new ArrayDeque<>();
        final List<String> bodies = new ArrayList<>();

        @Override
        public Response post(final String url, final String jsonBody, final int timeoutSeconds, final String bearerToken) throws IOException {
            bodies.add(jsonBody);
            final Object next = script.isEmpty() ? new Response(200, "{\"recommendation\":\"AUTO_APPROVE\"}") : script.poll();
            if (next instanceof IOException) {
                throw (IOException) next;
            }
            final Response response = (Response) next;
            return response.getStatus() == 200 ? new Response(200, complete(response.getBody(), jsonBody)) : response;
        }
    }

    /**
     * Makes a scripted reply the way the engine sends it: a complete contract that echoes the request it answers. A field a
     * test wants left out is written as {@code null}, which is different from a field that was simply not written.
     */
    private static String complete(final String replyJson, final String requestJson) {
        final com.google.gson.JsonObject reply = com.google.gson.JsonParser.parseString(replyJson).getAsJsonObject();
        if (!reply.has("requestId")) {
            reply.addProperty("requestId", com.google.gson.JsonParser.parseString(requestJson).getAsJsonObject().get("requestId").getAsString());
        }
        if (!reply.has("assessmentStatus")) {
            reply.addProperty("assessmentStatus", "COMPLETED");
        }
        if (!reply.has("recommendedAction") && reply.has("recommendation")) {
            final String decision = reply.get("recommendation").getAsString();
            reply.addProperty("recommendedAction", "INELIGIBLE".equals(decision) ? "reject" : "proceed");
        }
        return reply.toString();
    }

    private Connection connection;
    private JdbcTemplate jdbc;
    private PlatformTransactionManager transactions;
    private CreditDecisionService profiles;
    private CreditDecisionLoanService service;
    private CreditDecisionLoanFacts facts;
    private CreditDecisionKillSwitch killSwitch;
    private CreditDecisionAutoStart autoStart;
    private ScriptedEngine engine;
    private List<Object> published;
    private PlatformSecurityContext context;

    private long product;
    private long otherProduct;

    @BeforeEach
    void freshSchema() throws Exception {
        final String url = System.getenv("CREDIT_DECISION_TEST_JDBC_URL");
        final String user = System.getenv().getOrDefault("CREDIT_DECISION_TEST_JDBC_USER", "root");
        final String password = System.getenv().getOrDefault("CREDIT_DECISION_TEST_JDBC_PASSWORD", "");
        connection = DriverManager.getConnection(url, user, password);
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));

        jdbc.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (final String table : jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()",
                String.class)) {
            jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
        }
        jdbc.execute("SET FOREIGN_KEY_CHECKS = 1");

        // just enough of the Fineract schema for the migrations and the queries to run
        jdbc.execute("CREATE TABLE m_product_loan (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(100), currency_code VARCHAR(3))");
        jdbc.execute("CREATE TABLE m_permission (id BIGINT AUTO_INCREMENT PRIMARY KEY, `grouping` VARCHAR(45), code VARCHAR(100) UNIQUE, "
                + "entity_name VARCHAR(100), action_name VARCHAR(100), can_maker_checker TINYINT(1))");
        jdbc.execute("CREATE TABLE m_role (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(100))");
        jdbc.execute("CREATE TABLE m_role_permission (role_id BIGINT, permission_id BIGINT)");
        jdbc.execute("CREATE TABLE c_configuration (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(100), value BIGINT NULL, "
                + "date_value DATE NULL, string_value VARCHAR(100) NULL, enabled TINYINT(1), is_trap_door TINYINT(1), "
                + "description VARCHAR(500))");
        jdbc.execute("CREATE TABLE m_code_value (id BIGINT AUTO_INCREMENT PRIMARY KEY, code_value VARCHAR(100))");
        jdbc.execute("CREATE TABLE m_office (id BIGINT AUTO_INCREMENT PRIMARY KEY, hierarchy VARCHAR(100))");
        jdbc.execute("CREATE TABLE m_group (id BIGINT AUTO_INCREMENT PRIMARY KEY, office_id BIGINT)");
        jdbc.execute("CREATE TABLE m_client (id BIGINT AUTO_INCREMENT PRIMARY KEY, account_no VARCHAR(20), office_id BIGINT, "
                + "date_of_birth DATE, submittedon_date DATE, activation_date DATE, client_classification_cv_id BIGINT, "
                + "image_id BIGINT NULL, display_name VARCHAR(200) NULL)");
        jdbc.execute("CREATE TABLE m_loan (id BIGINT AUTO_INCREMENT PRIMARY KEY, account_no VARCHAR(20), client_id BIGINT, "
                + "group_id BIGINT, product_id BIGINT, loan_status_id INT, loan_decision_state INT NULL, currency_code VARCHAR(3), "
                + "principal_amount DECIMAL(19,6), principal_amount_proposed DECIMAL(19,6), disbursedon_date DATE, submittedon_date DATE, "
                + "approved_principal DECIMAL(19,6) NULL, fixed_emi_amount DECIMAL(19,6) NULL, "
                + "term_frequency INT, term_period_frequency_enum INT, loanpurpose_cv_id BIGINT, writtenoffon_date DATE, "
                + "loan_counter INT NULL, generic_loan_counter INT NULL, repay_every INT NULL, repayment_period_frequency_enum INT NULL, "
                + "office_id BIGINT NULL, "
                + "expected_maturedon_date DATE NULL, closedon_date DATE NULL, description VARCHAR(500) NULL)");
        jdbc.execute("CREATE TABLE loan_cashflow_information (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT, "
                + "`CashFlowType_cd_CashFlowType` INT, `ParticularType_cd_ParticularType` INT, `Name` VARCHAR(100), "
                + "`PreviousMonth2` DECIMAL(19,6), `PreviousMonth1` DECIMAL(19,6), `Month0` DECIMAL(19,6))");
        jdbc.execute("CREATE TABLE m_loan_cashflow_projection (id BIGINT AUTO_INCREMENT PRIMARY KEY, schedule_id INT, "
                + "cashflow_info_id BIGINT, projection_rate INT, amount DECIMAL(30,6))");
        jdbc.execute("CREATE TABLE m_image (id BIGINT AUTO_INCREMENT PRIMARY KEY, location VARCHAR(500), storage_type_enum INT NULL)");
        jdbc.execute("CREATE TABLE m_client_identifier (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, document_type_id BIGINT, "
                + "document_key VARCHAR(100), status INT, active INT NULL, description VARCHAR(1000) NULL)");
        jdbc.execute("CREATE TABLE m_document (id BIGINT AUTO_INCREMENT PRIMARY KEY, parent_entity_type VARCHAR(50), parent_entity_id BIGINT, "
                + "name VARCHAR(250), file_name VARCHAR(250), location VARCHAR(500), is_kiva_profile_image TINYINT(1) NULL, "
                + "document_type_cv_id BIGINT NULL)");
        jdbc.execute("CREATE TABLE m_business_owners (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, ownership DECIMAL(5,2), "
                + "image_id BIGINT NULL, is_active TINYINT(1) DEFAULT 1)");
        jdbc.execute("CREATE TABLE m_client_other_info (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, strata_cv_id INT, "
                + "national_identification_number VARCHAR(100) NULL)");
        jdbc.execute("CREATE TABLE m_loan_disbursement_detail (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT, "
                + "expected_disburse_date DATE NULL, disbursedon_date DATE NULL, principal DECIMAL(19,6) NULL)");
        jdbc.execute("CREATE TABLE m_loan_transaction (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT, transaction_type_enum INT, "
                + "transaction_date DATE, is_reversed TINYINT(1) DEFAULT 0, amount DECIMAL(19,6) NULL)");
        jdbc.execute("CREATE TABLE m_loan_repayment_schedule (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT, duedate DATE, "
                + "obligations_met_on_date DATE, completed_derived TINYINT(1), installment INT NULL, principal_amount DECIMAL(19,6) NULL, "
                + "interest_amount DECIMAL(19,6) NULL)");
        jdbc.execute("CREATE TABLE m_loan_arrears_aging (loan_id BIGINT PRIMARY KEY, total_overdue_derived DECIMAL(19,6))");
        jdbc.execute("CREATE TABLE m_transunion_crb_header (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, loan_id BIGINT, "
                + "report_date VARCHAR(255), request_no VARCHAR(255), created_on_utc DATETIME NULL)");
        jdbc.execute("CREATE TABLE m_transunion_crb_score_output (id BIGINT AUTO_INCREMENT PRIMARY KEY, header_id BIGINT, "
                + "positive_score VARCHAR(255))");
        jdbc.execute("CREATE TABLE m_transunion_crb_summary (id BIGINT AUTO_INCREMENT PRIMARY KEY, header_id BIGINT, "
                + "npa_accounts_all_sectors INT, open_accounts_all_sectors INT, fc_all_sectors INT)");
        jdbc.execute("CREATE TABLE m_transunion_crb_account (id BIGINT AUTO_INCREMENT PRIMARY KEY, header_id BIGINT, "
                + "worst_arrear VARCHAR(50) NULL, arrear_days VARCHAR(50) NULL, balance_amount DECIMAL(19,6) NULL, "
                + "scheduled_payment_amount DECIMAL(19,6) NULL, is_my_account VARCHAR(10) NULL)");
        jdbc.execute("CREATE TABLE m_address (id BIGINT AUTO_INCREMENT PRIMARY KEY, country_id BIGINT NULL)");
        jdbc.execute("CREATE TABLE m_client_address (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, address_id BIGINT, "
                + "is_active TINYINT(1))");
        jdbc.execute("CREATE TABLE m_business_detail (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, business_creation_date DATE)");
        jdbc.execute("CREATE TABLE m_client_non_person (id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT, in_business_since DATE NULL)");
        jdbc.execute("CREATE TABLE job (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(100), display_name VARCHAR(100), "
                + "cron_expression VARCHAR(100), create_time DATETIME, task_priority SMALLINT, group_name VARCHAR(100), job_key VARCHAR(500), "
                + "is_active TINYINT(1), currently_running TINYINT(1), updates_allowed TINYINT(1), scheduler_group SMALLINT, "
                + "is_misfired TINYINT(1), node_id INT, is_mismatched_job TINYINT(1))");
        jdbc.execute("CREATE TABLE m_appuser (id BIGINT AUTO_INCREMENT PRIMARY KEY, username VARCHAR(100), is_deleted TINYINT(1) DEFAULT 0, "
                + "enabled TINYINT(1) DEFAULT 1)");
        jdbc.execute("CREATE TABLE m_portfolio_command_source (id BIGINT AUTO_INCREMENT PRIMARY KEY, action_name VARCHAR(100), "
                + "entity_name VARCHAR(100), maker_id BIGINT, checker_id BIGINT NULL, processing_result_enum INT)");
        jdbc.execute("CREATE TABLE m_appuser_role (appuser_id BIGINT, role_id BIGINT)");
        jdbc.execute("CREATE TABLE m_loan_decision (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT, "
                + "loan_decision_state INT NULL, next_loan_ic_review_decision_state INT NULL, "
                + "is_due_diligence_signed TINYINT(1), is_reject_due_diligence TINYINT(1), due_diligence_recommended_amount DECIMAL(19,6), "
                + "due_diligence_term_frequency INT, due_diligence_term_period_frequency_type INT, is_idea_client TINYINT(1) NULL)");
        jdbc.update("INSERT INTO m_role (name) VALUES ('Super user')");
        // the head office: every client in these tests sits in it unless a test moves it
        jdbc.update("INSERT INTO m_office (hierarchy) VALUES ('.')");
        jdbc.update("INSERT INTO m_product_loan (name, currency_code) VALUES ('Business loan - individual', 'KES'), "
                + "('Digital micro-loan', 'RWF'), ('Islamic-idea-stage(Startup)-KC', 'USD')");
        product = jdbc.queryForObject("SELECT id FROM m_product_loan WHERE currency_code = 'KES'", Long.class);
        otherProduct = jdbc.queryForObject("SELECT id FROM m_product_loan WHERE currency_code = 'RWF'", Long.class);

        final Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
        final FileSystemResourceAccessor files = new FileSystemResourceAccessor(new File("src/main/resources/db/changelog/tenant/parts"));
        new Liquibase("CGLT-846_credit_decision_profiles.xml", files, database).update("");
        new Liquibase("CGLT-846_loan_credit_decision.xml", files, database).update("");
        new Liquibase("CGLT-846_policy_maker_checker.xml", files, database).update("");
        new Liquibase("CGLT-847_decision_log_hashes.xml", files, database).update("");
        new Liquibase("CGLT-849_kill_switch.xml", files, database).update("");
        new Liquibase("CGLT-849_exception_override.xml", files, database).update("");
        new Liquibase("CGLT-849_log_next_step_widen.xml", files, database).update("");
        new Liquibase("CGLT-849_log_actor.xml", files, database).update("");
        new Liquibase("CGLT-883_decision_log_contract.xml", files, database).update("");
        new Liquibase("CGLT-877_auto_start_outbox.xml", files, database).update("");
        new Liquibase("CGLT-884_assessment_snapshot.xml", files, database).update("");

        context = mock(PlatformSecurityContext.class);
        // the default user sees every office; the tests that need a narrower user say so
        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(List.of(".")));
        actAs("credit.analyst");
        profiles = new CreditDecisionService(jdbc, context);
        facts = new CreditDecisionLoanFacts(jdbc);
        engine = new ScriptedEngine();
        published = new ArrayList<>();
        killSwitch = new CreditDecisionKillSwitch(jdbc, context, profiles);
        transactions = new DataSourceTransactionManager(jdbc.getDataSource());
        service = new CreditDecisionLoanService(jdbc, context, profiles, facts, engine, published::add,
                CreditDecisionCircuitBreaker.disabled(), CreditDecisionBackoff.none(), killSwitch, transactions);
        autoStart = new CreditDecisionAutoStart(service, jdbc);
    }

    @AfterEach
    void closeConnection() throws Exception {
        // an open connection would keep metadata locks and block the next test's DROP TABLE
        if (connection != null) {
            connection.close();
        }
    }

    private void actAs(final String username) {
        final AppUser current = mock(AppUser.class);
        when(current.getUsername()).thenReturn(username);
        when(current.getId()).thenReturn(7L);
        when(context.authenticatedUser()).thenReturn(current);
        when(context.getAuthenticatedUserIfPresent()).thenReturn(current);
    }

    // ---------------------------------------------------------------- fixtures

    /** A profile for the KES product with the given parameters switched on, approved by a second person. */
    private ProfileData profile(final String mode, final String... keys) {
        final CreateProfileRequest create = new CreateProfileRequest();
        create.setName("Business loans");
        create.setProductIds(List.of(product));
        final ProfileData created = profiles.createProfile(create);
        final Map<String, Boolean> on = new java.util.LinkedHashMap<>();
        for (final String key : keys) {
            on.put(key, Boolean.TRUE);
        }
        final SaveDraftRequest edit = new SaveDraftRequest();
        edit.setProductIds(List.of(product));
        edit.setParams(CreditDecisionCatalogue.params(on));
        profiles.saveDraft(created.getId(), 1, edit);
        profiles.submit(created.getId(), 1, "Initial rollout");
        actAs("credit.head");
        profiles.approve(created.getId(), 1);
        actAs("credit.analyst");
        if ("OFF".equals(mode)) {
            return created;
        }
        final ProfileData asked = profiles.setMode(created.getId(), mode);
        if (asked.getPendingMode() == null) {
            return asked;
        }
        // going live is asked for by one person and approved by another
        actAs("credit.head");
        final ProfileData live = profiles.approveMode(created.getId());
        actAs("credit.analyst");
        return live;
    }

    private void connectEngine() {
        jdbc.update("UPDATE m_credit_decision_connection SET provider = 'Test engine', enabled = 1, "
                + "endpoint_url = 'http://engine.test/decide', retries = 0, timeout_seconds = 2 WHERE id = 1");
    }

    private long client(final String accountNo) {
        jdbc.update("INSERT INTO m_client (account_no, date_of_birth, submittedon_date, office_id) "
                + "VALUES (?, '1990-05-01', '2024-11-01', (SELECT id FROM m_office WHERE hierarchy = '.'))", accountNo);
        return jdbc.queryForObject("SELECT id FROM m_client WHERE account_no = ?", Long.class, accountNo);
    }

    private long loan(final String accountNo, final Long clientId, final long productId, final int status, final String amount) {
        jdbc.update("INSERT INTO m_loan (account_no, client_id, product_id, loan_status_id, currency_code, principal_amount_proposed, "
                + "term_frequency, term_period_frequency_enum) VALUES (?, ?, ?, ?, 'KES', ?, 12, 2)", accountNo, clientId, productId, status,
                new BigDecimal(amount));
        return jdbc.queryForObject("SELECT id FROM m_loan WHERE account_no = ?", Long.class, accountNo);
    }

    private long applicant(final String accountNo) {
        return loan(accountNo, client("C-" + accountNo), product, 100, "40000");
    }

    /** A recent report date, so a request sent today never meets a report that has aged past the limit. */
    private static final String RECENT_REPORT = LocalDate.now(java.time.ZoneOffset.UTC).minusDays(3).toString();

    private void bureau(final long loanId, final String score, final int npa) {
        bureau(loanId, score, npa, RECENT_REPORT);
    }

    private void bureau(final long loanId, final String score, final int npa, final String reportDate) {
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        jdbc.update("INSERT INTO m_transunion_crb_header (client_id, loan_id, report_date) VALUES (?, ?, ?)", clientId, loanId,
                reportDate);
        final long header = jdbc.queryForObject("SELECT MAX(id) FROM m_transunion_crb_header", Long.class);
        jdbc.update("INSERT INTO m_transunion_crb_score_output (header_id, positive_score) VALUES (?, ?)", header, score);
        jdbc.update("INSERT INTO m_transunion_crb_summary (header_id, npa_accounts_all_sectors, open_accounts_all_sectors) VALUES (?, ?, 2)",
                header, npa);
    }

    private CreditDecisionEngineTransport.Response reply(final String json) {
        return new CreditDecisionEngineTransport.Response(200, json);
    }

    /** A live profile, a connected engine, and an application that is flagged, verified and has its bureau report. */
    private long readyApplication() {
        profile("LIVE", "amount", "term", "currency", "bscore", "blist");
        connectEngine();
        final long loanId = applicant("A-1");
        bureau(loanId, "688", 0);
        service.setRequired(loanId, true);
        service.verify(loanId, "Checked amount and term with the customer");
        return loanId;
    }

    /** Another application like {@link #readyApplication()}, using the profile and engine that one already set up. */
    private long readyApplication(final String accountNo) {
        final long loanId = applicant(accountNo);
        bureau(loanId, "688", 0);
        service.setRequired(loanId, true);
        service.verify(loanId, "Checked amount and term with the customer");
        return loanId;
    }

    // ---------------------------------------------------------------- flag

    @Test
    void migrationAddsTheTableAndTheThreePermissionsForTheSuperUser() {
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM m_permission WHERE entity_name = 'CREDITDECISIONLOAN'", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM m_role_permission rp JOIN m_permission p ON p.id = rp.permission_id "
                + "WHERE p.entity_name = 'CREDITDECISIONLOAN'", Integer.class));
    }

    @Test
    void aLoanDoesNotNeedADecisionUnlessFlagged() {
        profile("LIVE", "amount");
        final long loanId = applicant("A-1");

        final LoanDecisionData status = service.status(loanId);
        assertTrue(status.isEligible());
        assertFalse(status.isRequired());
        assertFalse(status.isBlocksApproval());
        assertEquals(List.of(CreditDecisionLoanData.BLOCKER_NOT_REQUIRED), status.getBlockers());
        // nothing is held back for a loan that is not flagged
        service.assertOutcomeReceived(loanId);
    }

    @Test
    void onlyProductsInAProfileCanBeFlagged() {
        profile("LIVE", "amount");
        final long loanId = loan("B-1", client("C-B1"), otherProduct, 100, "9000");

        assertFalse(service.status(loanId).isEligible());
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.setRequired(loanId, true));
    }

    @Test
    void flaggingStartsPendingVerificationAndCanBeUndone() {
        profile("LIVE", "amount");
        final long loanId = applicant("A-1");

        final LoanDecisionData flagged = service.setRequired(loanId, true);
        assertTrue(flagged.isRequired());
        assertEquals(CreditDecisionLoanData.PENDING_VERIFICATION, flagged.getVerificationStatus());
        assertEquals(CreditDecisionLoanData.NOT_SENT, flagged.getRequestStatus());
        assertTrue(flagged.isBlocksApproval());

        final LoanDecisionData cleared = service.setRequired(loanId, false);
        assertFalse(cleared.isRequired());
        assertFalse(cleared.isBlocksApproval());
        service.assertOutcomeReceived(loanId);
    }

    @Test
    void theFlagAndTheVerificationOnlyChangeWhileTheApplicationWaitsForApproval() {
        profile("LIVE", "amount");
        final long loanId = applicant("A-1");
        service.setRequired(loanId, true);
        jdbc.update("UPDATE m_loan SET loan_status_id = 200 WHERE id = ?", loanId);

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.setRequired(loanId, false));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.verify(loanId, null));
        assertFalse(service.status(loanId).isCanChangeFlag());
    }

    @Test
    void anUnknownLoanIsNotFound() {
        assertThrows(LoanNotFoundException.class, () -> service.status(987654L));
    }

    // ---------------------------------------------------------------- verify

    @Test
    void verifyingNeedsAFlaggedLoanAndRecordsWhoAndWhen() {
        profile("LIVE", "amount");
        final long loanId = applicant("A-1");
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.verify(loanId, "x"));

        service.setRequired(loanId, true);
        actAs("loan.officer");
        final LoanDecisionData verified = service.verify(loanId, "  Phone number and amount corrected  ");
        assertEquals(CreditDecisionLoanData.VERIFIED, verified.getVerificationStatus());
        assertEquals("loan.officer", verified.getVerifiedBy());
        assertNotNull(verified.getVerifiedOn());
        assertEquals("Phone number and amount corrected", verified.getVerificationNote());
    }

    @Test
    void unverifyingPutsItBackToPendingAndClearsAnOutcomeGivenForTheOldDetails() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        assertEquals(CreditDecisionLoanData.DECIDED, service.send(loanId).getRequestStatus());

        final LoanDecisionData reopened = service.unverify(loanId);
        assertEquals(CreditDecisionLoanData.PENDING_VERIFICATION, reopened.getVerificationStatus());
        assertNull(reopened.getVerifiedBy());
        assertEquals(CreditDecisionLoanData.NOT_SENT, reopened.getRequestStatus());
        assertNull(reopened.getDecision());
        assertTrue(reopened.isBlocksApproval());
    }

    // ---------------------------------------------------------------- what the tab shows

    @Test
    void reopeningTheDetailsClearsTheAssessmentAndItIsShownAsSupersededNotAsCurrent() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720,\"decisionId\":\"DEC-1\","
                + "\"passedRules\":[{\"key\":\"amount\"}]}"));
        service.send(loanId);
        assertEquals(CreditDecisionLoanData.ATTEMPT_CURRENT, service.status(loanId).getAttemptState());
        assertNull(service.status(loanId).getPriorCompleted());

        final LoanDecisionData reopened = service.unverify(loanId);
        assertEquals(CreditDecisionLoanData.ATTEMPT_NOT_SENT, reopened.getAttemptState());
        // nothing of the old assessment is left as if it were current
        assertNull(reopened.getDecision());
        assertNull(reopened.getDecisionId());
        assertNull(reopened.getPassedRulesJson());
        assertNull(reopened.getWorkflowState());
        assertNull(reopened.getRequestedAmount());
        assertNull(reopened.getCurrencyCode());
        // the completed one is kept in the log and offered as superseded, with its rules
        assertNotNull(reopened.getPriorCompleted());
        assertEquals("DEC-1", reopened.getPriorCompleted().getDecisionId());
        assertEquals("AUTO_APPROVE", reopened.getPriorCompleted().getDecision());
        assertTrue(reopened.getPriorCompleted().getPassedRulesJson().contains("amount"));
    }

    @Test
    void theAmountsAreWhatWasAssessedNotWhatTheLoanSaysNow() {
        final long loanId = readyApplication();
        final long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        final long earlier = loan("A-0", clientId, product, 300, "25000");
        jdbc.update("UPDATE m_loan SET principal_amount = 25000 WHERE id = ?", earlier);
        jdbc.update("UPDATE m_loan SET principal_amount = 40000 WHERE id = ?", loanId);
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        service.send(loanId);

        // the loan changes after the assessment: the tab keeps showing what was assessed
        jdbc.update("UPDATE m_loan SET principal_amount = 99999 WHERE id = ?", loanId);
        jdbc.update("UPDATE m_loan SET principal_amount = 1 WHERE id = ?", earlier);
        final LoanDecisionData shown = service.status(loanId);
        assertEquals(0, new BigDecimal("40000").compareTo(shown.getRequestedAmount()));
        assertEquals(0, new BigDecimal("25000").compareTo(shown.getPreviousLoanAmount()));
        assertEquals("KES", shown.getCurrencyCode());
    }

    @Test
    void aHeldResendAfterADecisionLeavesTheCompletedOneOnRecordAndIsNotPresentedAsANewOne() {
        final long loanId = readyApplication();
        extendedLifecycle(true);
        stage(loanId, 1000);
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":640,\"decisionId\":\"DEC-1\"}"));
        service.send(loanId);
        assertEquals(CreditDecisionLoanData.ATTEMPT_CURRENT, service.status(loanId).getAttemptState());

        // the bureau report is taken away, so the next send is held back for missing details
        jdbc.update("DELETE FROM m_transunion_crb_header WHERE loan_id = ?", loanId);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));

        final LoanDecisionData held = service.status(loanId);
        assertEquals(CreditDecisionLoanData.ATTEMPT_HELD_AFTER_DECISION, held.getAttemptState());
        assertTrue(held.getErrorMessage().startsWith("Missing details"), held.getErrorMessage());
        assertEquals(CreditDecisionLoanData.DECIDED, held.getRequestStatus());
        assertEquals("DEC-1", held.getPriorCompleted().getDecisionId());
    }

    @Test
    void aHoldBeforeAnyAssessmentSaysWhatIsMissingInsteadOfShowingNothing() {
        final long loanId = applicant("A-1");
        profile("LIVE", "amount", "bscore");
        connectEngine();
        service.setRequired(loanId, true);
        service.verify(loanId, null);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));

        final LoanDecisionData held = service.status(loanId);
        assertEquals(CreditDecisionLoanData.ATTEMPT_HELD, held.getAttemptState());
        assertTrue(held.getErrorMessage().contains("Missing details"), held.getErrorMessage());
        assertNull(held.getPriorCompleted());
    }

    @Test
    void theDecisionIsRefusedOutsideTheUsersOfficesAndForAnApplicationWithNoOffice() {
        final long loanId = readyApplication();
        // no office on the application: refused even for a user who may see every office
        jdbc.update("UPDATE m_client SET office_id = NULL WHERE id = (SELECT client_id FROM m_loan WHERE id = ?)", loanId);
        assertThrows(NoAuthorizationException.class, () -> service.read(loanId));
        assertThrows(NoAuthorizationException.class, () -> service.history(loanId));

        inOffice(loanId, ".2.");
        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(List.of(".1.")));
        assertThrows(NoAuthorizationException.class, () -> service.read(loanId));
        assertThrows(NoAuthorizationException.class, () -> service.history(loanId));
        assertThrows(NoAuthorizationException.class, () -> service.assertAccess(loanId));

        // a user who works in both .1. and .2. (a multi-office user) can see it, and so can the root office
        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(List.of(".1.", ".2.")));
        assertEquals(loanId, service.read(loanId).getLoanId());
        assertDoesNotThrow(() -> service.history(loanId));
        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(List.of(".")));
        assertEquals(loanId, service.read(loanId).getLoanId());
    }

    @Test
    void theLogShowsOnlyTheEntriesOfTheUsersOffices() {
        final long mine = readyApplication();
        inOffice(mine, ".1.");
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        service.send(mine);
        final long theirs = readyApplication("A-2");
        inOffice(theirs, ".2.");
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        service.send(theirs);
        final long theirsLog = jdbc.queryForObject("SELECT id FROM m_credit_decision_log WHERE loan_id = ?", Long.class, theirs);

        final CreditDecisionLogReader logs = new CreditDecisionLogReader(jdbc, context);
        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(List.of(".1.")));
        final LogPageData page = logs.page(new LogFilter());
        assertEquals(1, page.getTotal());
        assertEquals(mine, page.getContent().get(0).getLoanId());
        assertEquals(1, logs.forExport(new LogFilter(), false).size());
        assertThrows(CreditDecisionLogNotFoundException.class, () -> logs.entry(theirsLog, false));

        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(List.of(".")));
        assertEquals(2, logs.page(new LogFilter()).getTotal());
        assertEquals(theirs, logs.entry(theirsLog, false).getLoanId());
    }

    /** Puts the client of this application in the office with this hierarchy. */
    private void inOffice(final long loanId, final String hierarchy) {
        jdbc.update("INSERT INTO m_office (hierarchy) VALUES (?)", hierarchy);
        final long office = jdbc.queryForObject("SELECT MAX(id) FROM m_office", Long.class);
        jdbc.update("UPDATE m_client SET office_id = ? WHERE id = (SELECT client_id FROM m_loan WHERE id = ?)", office, loanId);
    }

    // ---------------------------------------------------------- engine contract and handoff (CGLT-883 review)

    /** The directives the engine's outcomes handed to the workflow for this application, in order. */
    private List<String> outcomes(final long loanId) {
        final List<String> decisions = new ArrayList<>();
        for (final Object event : published) {
            if (event instanceof CreditDecisionOutcomeRecorded && ((CreditDecisionOutcomeRecorded) event).getLoanId() == loanId) {
                decisions.add(((CreditDecisionOutcomeRecorded) event).getDecision());
            }
        }
        return decisions;
    }

    @Test
    void theWholeEngineContractIsKeptOnTheLoanAndInTheLog() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"decisionId\":\"dec_900\",\"decisionScenario\":\"NEW_LOAN\",\"trancheNumber\":1,"
                + "\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"proceed\",\"policyVersion\":\"policy-v2.4\","
                + "\"decisionTimestamp\":\"2026-11-30T10:15:30+03:00\",\"passedRules\":[{\"rule\":\"MIN_AGE\"}],\"failedRules\":[]}"));

        final LoanDecisionData sent = service.send(loanId);

        assertEquals("AUTO_APPROVE", sent.getDecision());
        assertEquals("dec_900", sent.getDecisionId());
        assertEquals("NEW_LOAN", sent.getDecisionScenario());
        assertEquals(1, sent.getTrancheNumber());
        assertEquals("proceed", sent.getRecommendedAction());
        assertEquals("policy-v2.4", sent.getPolicyVersion());
        assertEquals("2026-11-30T10:15:30+03:00", sent.getDecisionTimestamp());
        assertEquals("COMPLETED", sent.getAssessmentStatus());
        assertEquals("HANDED_OFF", sent.getWorkflowState());
        assertTrue(sent.getPassedRulesJson().contains("MIN_AGE"));
        assertEquals(List.of("AUTO_APPROVE"), outcomes(loanId));
        assertEquals("dec_900", jdbc.queryForObject("SELECT decision_id FROM m_credit_decision_log WHERE loan_id = ?", String.class, loanId));
        assertEquals(java.sql.Date.valueOf("2026-11-30"), jdbc.queryForObject(
                "SELECT decision_date FROM m_credit_decision_log WHERE loan_id = ?", java.sql.Date.class, loanId),
                "the date filters use the engine's decision date");

        final LoanDecisionData reopened = service.unverify(loanId);
        assertNull(reopened.getDecisionId(), "re-opening the verification clears the engine contract as well as the outcome");
        assertNull(reopened.getWorkflowState());
    }

    @Test
    void goWithoutARecommendedActionIsRoutedToManualReviewAndNotApproved() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":null,\"score\":720}"));

        final LoanDecisionData sent = service.send(loanId);

        assertEquals("IC_REVIEW_REQUIRED", sent.getDecision());
        assertTrue(sent.getReasonCodes().contains(CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION), sent.getReasonCodes());
        assertEquals("HELD_FOR_REVIEW", sent.getWorkflowState());
        // CGLT-876 D-07: held GO waits at Review Application for manual DD (routing listener must not auto-route).
        assertEquals(List.of("IC_REVIEW_REQUIRED"), outcomes(loanId), "the GO is never handed over as an approval");
    }

    @Test
    void noGoWithProceedStaysIneligibleAndIsNeverPromotedToIc() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"INELIGIBLE\",\"recommendedAction\":\"proceed\",\"score\":300}"));

        final LoanDecisionData sent = service.send(loanId);

        assertEquals("INELIGIBLE", sent.getDecision());
        assertTrue(sent.getReasonCodes().contains(CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT), sent.getReasonCodes());
        assertEquals("HELD_FOR_REVIEW", sent.getWorkflowState());
        assertEquals(List.of("INELIGIBLE"), outcomes(loanId), "a NO-GO that contradicts itself stays INELIGIBLE — never IC (CGLT-876 D-07)");
    }

    @Test
    void fullDdIsRoutedToDueDiligenceWhateverTheOutcome() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"full DD\",\"score\":720}"));

        final LoanDecisionData sent = service.send(loanId);

        assertEquals("IC_REVIEW_REQUIRED", sent.getDecision());
        assertTrue(sent.getReasonCodes().contains(CreditDecisionReasonCodes.ENGINE_FULL_DD), sent.getReasonCodes());
        assertEquals(List.of("IC_REVIEW_REQUIRED"), outcomes(loanId));
    }

    @Test
    void aReplyForAnotherRequestIsNotUsedForThisApplication() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"requestId\":\"req_someone_else\",\"recommendation\":\"AUTO_APPROVE\","
                + "\"recommendedAction\":\"proceed\",\"score\":720}"));

        final LoanDecisionData sent = service.send(loanId);

        assertEquals(CreditDecisionLoanData.FAILED, sent.getRequestStatus());
        assertTrue(sent.getErrorMessage().contains("does not answer this request"), sent.getErrorMessage());
        assertNull(sent.getDecision());
        assertEquals(List.of(), outcomes(loanId));
    }

    @Test
    void anEmptyAcceptedReplyStaysSentWaitingForADecision() {
        // CGLT-877 TC-16: HTTP 2xx with an empty body is dispatch-accepted, not a usable decision yet.
        final long loanId = readyApplication();
        engine.script.add(new CreditDecisionEngineTransport.Response(202, " "));

        final LoanDecisionData waiting = service.send(loanId);

        assertEquals(CreditDecisionLoanData.SENT, waiting.getRequestStatus());
        assertNull(waiting.getDecision());
        assertNull(waiting.getErrorMessage());
        assertEquals(List.of(), outcomes(loanId));
    }

    @Test
    void aConflictingReplyForAKnownDecisionIsKeptAndDoesNotDecideTheOtherApplication() {
        final long first = readyApplication();
        engine.script.add(reply("{\"decisionId\":\"dec_dup\",\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"proceed\","
                + "\"score\":720}"));
        assertEquals("AUTO_APPROVE", service.send(first).getDecision());

        final long second = readyApplication("A-2");
        engine.script.add(reply("{\"decisionId\":\"dec_dup\",\"recommendation\":\"INELIGIBLE\",\"recommendedAction\":\"reject\","
                + "\"score\":300}"));
        final LoanDecisionData other = service.send(second);

        assertEquals(CreditDecisionLoanData.FAILED, other.getRequestStatus(),
                "conflict with no prior decision must not stay SENT / waiting (CGLT-877 D-14)");
        assertTrue(other.getErrorMessage().contains("different reply"), other.getErrorMessage());
        assertEquals(List.of(), outcomes(second), "the conflicting reply does not decide the second application");
        assertEquals("BLOCKED_CONFLICT", jdbc.queryForObject(
                "SELECT workflow_state FROM m_credit_decision_log WHERE loan_id = ? AND duplicate_conflict = TRUE", String.class, second),
                "the conflicting reply is kept in the log for investigation");
        assertEquals("AUTO_APPROVE", service.status(first).getDecision(), "the first reply still stands");
    }

    @Test
    void aResendAfterDecidedUsesAFreshRequestIdAndKeepsThePriorDecisionOnConflict() {
        // CGLT-876 D-11: Send on an already-decided REVIEW loan must not reuse requestId (stub conflict → stuck SENT).
        // Only IC_REVIEW_REQUIRED may be sent again after DECIDED.
        final long loanId = readyApplication();
        engine.script.add(reply("{\"decisionId\":\"dec_prior\",\"recommendation\":\"IC_REVIEW_REQUIRED\",\"recommendedAction\":\"review\","
                + "\"score\":500}"));
        final LoanDecisionData first = service.send(loanId);
        assertEquals(CreditDecisionLoanData.DECIDED, first.getRequestStatus());
        assertEquals("IC_REVIEW_REQUIRED", first.getDecision());
        final String firstRequestId = first.getRequestId();
        assertNotNull(firstRequestId);

        // Conflicting reply for the same decisionId — with a fresh requestId the send still reaches the engine, but the
        // prior DECIDED outcome must be restored (not left as SENT / "waiting for a decision").
        engine.script.add(reply("{\"decisionId\":\"dec_prior\",\"recommendation\":\"INELIGIBLE\",\"recommendedAction\":\"reject\","
                + "\"score\":300}"));
        final LoanDecisionData conflicted = service.send(loanId);
        final String conflictRequestJson = engine.bodies.get(engine.bodies.size() - 1);
        assertFalse(conflictRequestJson.contains("\"requestId\":\"" + firstRequestId + "\""),
                "DECIDED resend must mint a new requestId: " + conflictRequestJson);
        assertEquals(CreditDecisionLoanData.DECIDED, conflicted.getRequestStatus(), "must not stay SENT after conflict");
        assertEquals("IC_REVIEW_REQUIRED", conflicted.getDecision(), "first reply still stands");
        assertEquals(firstRequestId, conflicted.getRequestId(), "restored prior decision keeps its requestId");
        assertTrue(conflicted.getErrorMessage().contains("different reply"), conflicted.getErrorMessage());
        assertNotEquals(CreditDecisionLoanData.SENT, conflicted.getRequestStatus());

        // A non-conflicting resend with a new decisionId replaces the outcome cleanly.
        engine.script.add(reply("{\"decisionId\":\"dec_new\",\"recommendation\":\"IC_REVIEW_REQUIRED\",\"recommendedAction\":\"review\","
                + "\"score\":510}"));
        final LoanDecisionData replaced = service.send(loanId);
        assertNotEquals(firstRequestId, replaced.getRequestId());
        assertEquals(CreditDecisionLoanData.DECIDED, replaced.getRequestStatus());
        assertEquals("IC_REVIEW_REQUIRED", replaced.getDecision());
        assertNull(replaced.getErrorMessage());
    }

    // ---------------------------------------------------------------- send

    @Test
    void theRequestCannotBeSentUntilEverythingIsInPlace() {
        final long loanId = applicant("A-1");
        // no profile at all, nothing flagged
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));

        profile("OFF", "amount");
        service.setRequired(loanId, true);
        assertEquals(List.of(CreditDecisionLoanData.BLOCKER_PENDING_VERIFICATION, CreditDecisionLoanData.BLOCKER_PROFILE_OFF,
                CreditDecisionLoanData.BLOCKER_ENGINE_NOT_CONNECTED), service.status(loanId).getBlockers());
        assertTrue(engine.bodies.isEmpty());
    }

    @Test
    void sendBuildsTheRequestFromTheProfileAndKeepsTheOutcome() {
        final long loanId = readyApplication();
        actAs("loan.officer");
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720.5,\"reasonCodes\":[\"R1\",\"R2\"]}"));

        final LoanDecisionData sent = service.send(loanId);

        assertEquals(CreditDecisionLoanData.DECIDED, sent.getRequestStatus());
        assertEquals("AUTO_APPROVE", sent.getDecision());
        assertEquals(0, new BigDecimal("720.5").compareTo(sent.getScore()));
        assertEquals("R1, R2", sent.getReasonCodes());
        assertEquals("loan.officer", sent.getRequestedBy());
        assertNull(sent.getErrorMessage());
        assertFalse(sent.isBlocksApproval());
        assertEquals("Test engine", sent.getProvider());
        // what was exchanged stays with the application so it can be looked at later
        assertEquals("Business loans", sent.getRequestedProfileName());
        assertEquals(1, sent.getRequestedVersionNo());
        assertEquals(engine.bodies.get(0), sent.getRequestJson());
        assertTrue(sent.getReplyJson().contains("\"AUTO_APPROVE\""), sent.getReplyJson());

        assertEquals(1, engine.bodies.size());
        final String body = engine.bodies.get(0);
        assertTrue(body.contains("\"loanId\":" + loanId), body);
        assertTrue(body.contains("\"clientId\":"), body);
        assertTrue(body.contains("\"applicationId\":\"A-1\""), body);
        assertTrue(body.contains("\"customerId\":\"C-A-1\""), body);
        assertTrue(body.contains("\"countryCode\":\"KE\""), body);
        assertTrue(body.contains("\"entityId\":7"), body);
        assertTrue(body.contains("\"loanProductId\":" + product), body);
        assertTrue(body.contains("\"loanProductName\":\"Business loan - individual\""), body);
        assertTrue(body.contains("\"profile\":\"Business loans v1\""), body);
        assertTrue(body.contains("\"requestedAmount\":40000"), body);
        assertTrue(body.contains("\"termMonths\":12"), body);
        assertTrue(body.contains("\"currency\":\"KES\""), body);
        assertTrue(body.contains("\"bureauScore\":688"), body);
        assertTrue(body.contains("\"bureauListed\":\"No\""), body);
        // a parameter that is switched off is never sent
        assertFalse(body.contains("applicantAge"), body);

        // the exchange is written to the decision log
        final Map<String, Object> log = jdbc.queryForMap("SELECT * FROM m_credit_decision_log");
        assertEquals("A-1", log.get("application_ref"));
        assertEquals("DECIDED", log.get("status"));
        assertEquals("AUTO_APPROVE", log.get("decision"));
        assertEquals("Business loans", log.get("profile_name"));
        assertEquals(1, ((Number) log.get("version_no")).intValue());
    }

    @Test
    void theRequestIsHeldBackWhenAParameterThatMustHaveAValueHasNone() {
        profile("LIVE", "amount", "bscore");
        connectEngine();
        final long loanId = applicant("A-2"); // no bureau report on file
        service.setRequired(loanId, true);
        service.verify(loanId, null);

        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));
        assertTrue(e.getDefaultUserMessage().contains("Bureau score"), e.getDefaultUserMessage());
        assertTrue(engine.bodies.isEmpty());
        assertEquals(CreditDecisionLoanData.NOT_SENT, service.status(loanId).getRequestStatus());
        assertEquals("HELD", jdbc.queryForObject("SELECT status FROM m_credit_decision_log", String.class));
    }

    @Test
    void aBureauReportOlderThanThirtyDaysIsNotUsedAndTheOfficerIsTold() {
        profile("LIVE", "amount", "bscore");
        connectEngine();
        final long loanId = applicant("A-2");
        bureau(loanId, "688", 0, LocalDate.now(java.time.ZoneOffset.UTC).minusDays(41).toString());
        service.setRequired(loanId, true);
        service.verify(loanId, null);

        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));
        assertTrue(e.getDefaultUserMessage().contains("Bureau score"), e.getDefaultUserMessage());
        assertTrue(e.getDefaultUserMessage().contains("41 days old"), e.getDefaultUserMessage());
        assertTrue(e.getDefaultUserMessage().contains("Pull a fresh report"), e.getDefaultUserMessage());
        assertFalse(e.getDefaultUserMessage().contains(".."), e.getDefaultUserMessage());
        assertTrue(engine.bodies.isEmpty());
        assertEquals(CreditDecisionLoanData.NOT_SENT, service.status(loanId).getRequestStatus());
    }

    @Test
    void aBureauReportOnTheThirtiethDayIsStillUsed() {
        final long loanId = readyApplication();
        jdbc.update("UPDATE m_transunion_crb_header SET report_date = ? WHERE loan_id = ?", LocalDate.now(java.time.ZoneOffset.UTC).minusDays(30).toString(), loanId);
        assertEquals(new BigDecimal("688"), facts.resolve(loanId, List.of("bscore")).get("bscore"));
        assertNull(facts.staleBureauNote(loanId));

        jdbc.update("UPDATE m_transunion_crb_header SET report_date = ? WHERE loan_id = ?", LocalDate.now(java.time.ZoneOffset.UTC).minusDays(31).toString(), loanId);
        assertFalse(facts.resolve(loanId, List.of("bscore")).containsKey("bscore"));
        assertTrue(facts.staleBureauNote(loanId).contains("31 days old"));
    }

    @Test
    void aFresherReportPulledOnAnotherOfApplicationOfTheClientIsUsedWhenTheLoansOwnIsStale() {
        final long old = applicant("A-2");
        bureau(old, "500", 0, LocalDate.now(java.time.ZoneOffset.UTC).minusDays(60).toString());
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, old);
        jdbc.update("INSERT INTO m_transunion_crb_header (client_id, loan_id, report_date) VALUES (?, ?, ?)", clientId, old + 1000,
                LocalDate.now(java.time.ZoneOffset.UTC).minusDays(2).toString());
        final long fresh = jdbc.queryForObject("SELECT MAX(id) FROM m_transunion_crb_header", Long.class);
        jdbc.update("INSERT INTO m_transunion_crb_score_output (header_id, positive_score) VALUES (?, '710')", fresh);

        assertEquals(new BigDecimal("710"), facts.resolve(old, List.of("bscore")).get("bscore"));
        assertNull(facts.staleBureauNote(old));
    }

    @Test
    void aBureauReportWithNoUsableDateIsTreatedAsStaleUnlessItWasStoredRecently() {
        final long loanId = applicant("A-2");
        bureau(loanId, "688", 0, "not a date");
        assertFalse(facts.resolve(loanId, List.of("bscore")).containsKey("bscore"));
        assertTrue(facts.staleBureauNote(loanId).contains("no date"));

        jdbc.update("UPDATE m_transunion_crb_header SET created_on_utc = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusDays(1)), loanId);
        assertEquals(new BigDecimal("688"), facts.resolve(loanId, List.of("bscore")).get("bscore"));
    }

    @Test
    void aReportDateWithATimeAndOffsetIsRead() {
        final long loanId = applicant("A-2");
        final String stamp = java.time.OffsetDateTime.now(java.time.ZoneOffset.ofHours(2)).minusDays(45).toString();
        bureau(loanId, "688", 0, stamp);
        assertTrue(facts.staleBureauNote(loanId).contains("45 days old"), facts.staleBureauNote(loanId));
    }

    @Test
    void aSendThatGetsNoUsableReplyIsKeptAsFailedAndStillBlocksApproval() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"decision\":\"MAYBE\"}"));

        final LoanDecisionData failed = service.send(loanId);

        assertEquals(CreditDecisionLoanData.FAILED, failed.getRequestStatus());
        assertNull(failed.getDecision());
        assertTrue(failed.getErrorMessage().contains("MAYBE"), failed.getErrorMessage());
        assertTrue(failed.isBlocksApproval());
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.assertOutcomeReceived(loanId));
        assertEquals(1, engine.bodies.size(), "an answer that cannot be used is not asked for again");
        assertEquals("AWAITING", jdbc.queryForObject("SELECT status FROM m_credit_decision_log", String.class));

        // the person can try again, and a good answer replaces the failure
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":610}"));
        final LoanDecisionData retried = service.send(loanId);
        assertEquals(CreditDecisionLoanData.DECIDED, retried.getRequestStatus());
        assertEquals("AUTO_APPROVE", retried.getDecision());
        assertNull(retried.getErrorMessage());
        service.assertOutcomeReceived(loanId);
    }

    @Test
    void anEngineThatCannotBeReachedIsAskedAgainAsOftenAsTheConnectionSays() {
        final long loanId = readyApplication();
        jdbc.update("UPDATE m_credit_decision_connection SET retries = 1 WHERE id = 1");
        engine.script.add(new IOException("Connection refused"));
        engine.script.add(new IOException("Connection refused"));

        final LoanDecisionData failed = service.send(loanId);

        assertEquals(2, engine.bodies.size());
        assertEquals(CreditDecisionLoanData.FAILED, failed.getRequestStatus());
        assertTrue(failed.getErrorMessage().contains("could not be reached"), failed.getErrorMessage());
    }

    @Test
    void aTemporaryEngineErrorIsRetriedButARefusalIsNot() {
        final long loanId = readyApplication();
        jdbc.update("UPDATE m_credit_decision_connection SET retries = 2 WHERE id = 1");
        engine.script.add(new CreditDecisionEngineTransport.Response(503, "busy"));
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":402}"));
        final LoanDecisionData decided = service.send(loanId);
        assertEquals(2, engine.bodies.size());
        assertEquals("IC_REVIEW_REQUIRED", decided.getDecision());

        engine.bodies.clear();
        engine.script.add(new CreditDecisionEngineTransport.Response(401, "bad key"));
        final LoanDecisionData refused = service.send(loanId);
        assertEquals(1, engine.bodies.size());
        assertEquals(CreditDecisionLoanData.FAILED, refused.getRequestStatus());
        assertTrue(refused.getErrorMessage().contains("401"), refused.getErrorMessage());
    }

    @Test
    void afterRepeatedFailuresTheEngineIsNotCalledUntilThePauseIsOverAndThenOneTrialDecidesWhetherToResume() {
        final long[] clock = { 1_000_000L };
        final CreditDecisionCircuitBreaker breaker = new CreditDecisionCircuitBreaker(2, 60_000, () -> clock[0]);
        final CreditDecisionLoanService guarded = new CreditDecisionLoanService(jdbc, context, profiles, facts, engine, published::add,
                breaker, CreditDecisionBackoff.none(), killSwitch, transactions);
        final long first = readyApplication();
        final long second = readyApplication("A-2");
        final long third = readyApplication("A-3");

        engine.script.add(new IOException("down"));
        guarded.send(first);
        engine.script.add(new CreditDecisionEngineTransport.Response(503, "busy"));
        guarded.send(second);
        assertEquals(CreditDecisionCircuitBreaker.State.OPEN, breaker.state());
        assertEquals(2, engine.bodies.size());

        // while it is open the engine is not called, and the application is kept as failed with a clear reason
        final LoanDecisionData skipped = guarded.send(third);
        assertEquals(2, engine.bodies.size(), "the engine was not called");
        assertEquals(CreditDecisionLoanData.FAILED, skipped.getRequestStatus());
        assertTrue(skipped.getErrorMessage().contains("temporarily unavailable"), skipped.getErrorMessage());
        assertTrue(skipped.getErrorMessage().contains("sent again automatically"), skipped.getErrorMessage());
        assertNotNull(skipped.getNextRetryOn(), "it is picked up again by the scheduled job");

        // after the pause one trial call goes through, and an answer closes the breaker
        clock[0] += 61_000;
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\"}"));
        assertEquals(CreditDecisionLoanData.DECIDED, guarded.send(third).getRequestStatus());
        assertEquals(CreditDecisionCircuitBreaker.State.CLOSED, breaker.state());
        assertEquals(3, engine.bodies.size());
    }

    @Test
    void aRefusalFromTheEngineDoesNotCountAsAFailureOfTheEngine() {
        final CreditDecisionCircuitBreaker breaker = new CreditDecisionCircuitBreaker(2, 60_000, () -> 0L);
        final CreditDecisionLoanService guarded = new CreditDecisionLoanService(jdbc, context, profiles, facts, engine, published::add,
                breaker, CreditDecisionBackoff.none(), killSwitch, transactions);
        final long loanId = readyApplication();
        for (int i = 0; i < 4; i++) {
            engine.script.add(new CreditDecisionEngineTransport.Response(400, "bad request"));
            guarded.send(loanId);
        }
        assertEquals(CreditDecisionCircuitBreaker.State.CLOSED, breaker.state());
        assertEquals(4, engine.bodies.size());
    }

    // ---------------------------------------------------------------- approval

    @Test
    void approvalWaitsForTheOutcomeOnlyWhenTheProfileIsLive() {
        final long loanId = readyApplication();
        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertOutcomeReceived(loanId));
        assertEquals("error.msg.creditdecision.loan.outcome.required", e.getGlobalisationMessageCode());

        service.send(loanId);
        service.assertOutcomeReceived(loanId);

        // in Shadow the engine is consulted, but approval does not wait for it
        final long second = applicant("A-3");
        service.setRequired(second, true);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.assertOutcomeReceived(second));
        jdbc.update("UPDATE m_credit_decision_profile SET mode = 'SHADOW'");
        service.assertOutcomeReceived(second);
        assertFalse(service.status(second).isBlocksApproval());
    }

    // ---------------------------------------------------------------- CGLT-849 QA defects

    private void killSwitchOn(final String scope, final String key) {
        jdbc.update("INSERT INTO m_credit_decision_kill_switch (scope, scope_key, enabled, reason, updated_by, updated_on) "
                + "VALUES (?, ?, 1, 'test', 'other.server', NOW())", scope, key);
    }

    private void logRow(final String applicationRef, final Long loanId, final String status, final String decision, final String mode,
            final String requestId, final Integer replyMs, final String createdOn, final String riskTier) {
        final CreditDecisionData.LogEntryData entry = new CreditDecisionData.LogEntryData();
        entry.setApplicationRef(applicationRef);
        entry.setLoanId(loanId);
        entry.setStatus(status);
        entry.setDecision(decision);
        entry.setMode(mode);
        entry.setRequestId(requestId);
        entry.setReplyMs(replyMs);
        entry.setRiskTier(riskTier);
        final Long id = profiles.recordLog(entry);
        jdbc.update("UPDATE m_credit_decision_log SET created_on = ? WHERE id = ?", java.sql.Timestamp.valueOf(createdOn), id);
    }

    @Test
    void aKillSwitchChangedOnAnotherServerIsEnforcedAtOnce() {
        // D-02: another server writes straight to the table; this one keeps no copy that could go stale
        assertFalse(killSwitch.evaluate("KES", product).isKilled());
        killSwitchOn("COUNTRY", "KES");
        assertTrue(killSwitch.evaluate("KES", product).isKilled());
        assertFalse(killSwitch.evaluate("RWF", product).isKilled());
        jdbc.update("UPDATE m_credit_decision_kill_switch SET enabled = 0");
        assertFalse(killSwitch.evaluate("KES", product).isKilled());
    }

    @Test
    void aGoDecidedBeforeTheKillSwitchWasTurnedOnEntersIcLevelOneAtDueDiligence() {
        // D-01
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720,\"decisionId\":\"GO-K1\"}"));
        service.send(loanId);
        assertTrue(service.routesToLastIcReview(loanId));
        assertFalse(service.forcesIcLevelOne(loanId));

        killSwitchOn("GLOBAL", "*");

        assertFalse(service.routesToLastIcReview(loanId), "a GO decided before the switch is not trusted once the switch is on");
        assertTrue(service.forcesIcLevelOne(loanId));
    }

    @Test
    void aKillSwitchNeverPromotesAnEngineNoGo() {
        // D-11: a NO-GO whose recommended action contradicts it is held, and the switch must not send it to IC Level 1
        final long loanId = readyApplication();
        killSwitchOn("GLOBAL", "*");
        engine.script.add(
                reply("{\"recommendation\":\"INELIGIBLE\",\"recommendedAction\":\"proceed\",\"score\":300," + "\"decisionId\":\"NG-K1\"}"));
        service.send(loanId);

        final String codes = jdbc.queryForObject("SELECT reason_codes FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId);
        assertFalse(CreditDecisionReasonCodes.contains(codes, CreditDecisionReasonCodes.KILL_SWITCH), codes);
        assertFalse(service.forcesIcLevelOne(loanId));
    }

    @Test
    void theLogRecordsWhoCausedEachEntryAndDoesNotBelieveAnEntryThatNamesSomeoneElse() {
        // D-05
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720,\"decisionId\":\"GO-A1\"}"));
        service.send(loanId);
        assertEquals("credit.analyst",
                jdbc.queryForObject("SELECT actor_name FROM m_credit_decision_log ORDER BY id DESC LIMIT 1", String.class));
        assertEquals(7L, jdbc.queryForObject("SELECT actor_id FROM m_credit_decision_log ORDER BY id DESC LIMIT 1", Long.class));

        final CreditDecisionData.LogEntryData forged = new CreditDecisionData.LogEntryData();
        forged.setApplicationRef("X-1");
        forged.setStatus("HELD");
        forged.setActorName("someone.else");
        forged.setActorId(99L);
        profiles.recordLog(forged);
        assertEquals("credit.analyst",
                jdbc.queryForObject("SELECT actor_name FROM m_credit_decision_log ORDER BY id DESC LIMIT 1", String.class));

        // nobody signed in: the retry job
        when(context.getAuthenticatedUserIfPresent()).thenReturn(null);
        final CreditDecisionData.LogEntryData job = new CreditDecisionData.LogEntryData();
        job.setApplicationRef("X-2");
        job.setStatus("HELD");
        profiles.recordLog(job);
        assertEquals("system", jdbc.queryForObject("SELECT actor_name FROM m_credit_decision_log ORDER BY id DESC LIMIT 1", String.class));
    }

    @Test
    void theDashboardCountsApplicationsNotLogRowsAndMeasuresTurnaroundAndDropOff() {
        // D-15 / D-06
        final long first = readyApplication();
        final long second = readyApplication("A-2");
        final String day = org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem().toLocalDate().toString();
        // one application: held at 10:00, resent and decided at 10:05 (5 minutes)
        logRow("A-1", first, "HELD", null, "LIVE", "req-1", null, day + " 10:00:00", null);
        logRow("A-1", first, "DECIDED", "AUTO_APPROVE", "LIVE", "req-1", 600, day + " 10:05:00", "LOW");
        // another application that is still held
        logRow("A-2", second, "HELD", null, "LIVE", "req-2", null, day + " 11:00:00", null);
        jdbc.update("UPDATE m_loan_credit_decision SET error_message = 'The bureau score is missing' WHERE loan_id = ?", second);
        // a shadow run and a row posted by hand are not applications
        logRow("A-1", first, "DECIDED", "AUTO_APPROVE", "SHADOW", "req-1", 500, day + " 12:00:00", "LOW");
        logRow("MANUAL-1", null, "DECIDED", "AUTO_APPROVE", "LIVE", null, 400, day + " 12:30:00", "LOW");

        final CreditDecisionMetrics.MetricsData m = new CreditDecisionMetrics(jdbc).metrics(day, day, null, null);

        assertEquals(2, m.getThroughput(), "two applications, however many rows they have");
        assertEquals(5, m.getLogRows());
        assertEquals(1, m.getShadowRows());
        assertEquals(1, m.getManualRows());
        assertEquals(1, m.getResends());
        assertEquals(1, m.getDecided());
        assertEquals(1, m.getAutoApprove());
        assertEquals(1, m.getExceptions());
        assertEquals(300_000, m.getTatP50Ms().intValue(), "turnaround is first send to decision, not the engine's reply time");
        assertEquals(600, m.getEngineReplyP50Ms().intValue());
        assertEquals(1, m.getWithinSla());
        assertEquals(0, m.getBreachedSla());
        assertEquals(1, m.getByProduct().size());
        assertEquals(2, m.getByProduct().get(0).getCount());
        assertEquals("LOW", m.getByRiskTier().get(0).getKey());
        assertEquals(1, m.getDropOffReasons().size());
        assertEquals(CreditDecisionReasonCodes.BUREAU_MISSING, m.getDropOffReasons().get(0).getKey());

        // CGLT-849 D-16: a sync send that only wrote the DECIDED row must not report Application TAT as 0 ms —
        // fall back to reply_ms (wall clock of that send). Use its own day so other fixtures do not dilute p50.
        final String syncDay = "2020-01-15";
        final long syncLoan = readyApplication("A-SYNC-TAT");
        logRow("A-SYNC-TAT", syncLoan, "DECIDED", "AUTO_APPROVE", "LIVE", "req-sync", 850, syncDay + " 09:00:00", "LOW");
        final CreditDecisionMetrics.MetricsData sync = new CreditDecisionMetrics(jdbc).metrics(syncDay, syncDay, null, null);
        assertEquals(850, sync.getTatP50Ms().intValue(), "single DECIDED row: Application TAT uses reply_ms, not 0");
    }

    @Test
    void theExceptionQueueCanBeNarrowedByWhatTheUserTypesTheKindAndTheReason() {
        // D-14
        profile("LIVE", "amount", "bscore");
        connectEngine();
        final long failed = applicant("A-1");
        bureau(failed, "688", 0);
        service.setRequired(failed, true);
        service.verify(failed, null);
        fail(failed);
        final long held = applicant("A-2");
        service.setRequired(held, true);
        service.verify(held, null);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(held));

        assertEquals(2, service.exceptions().size());
        assertEquals(1, service.exceptions("A-2", null, null, null).size());
        assertEquals(held, service.exceptions("A-2", null, null, null).get(0).getLoanId());
        assertEquals(1, service.exceptions(null, "FAILED", null, null).size());
        assertEquals(failed, service.exceptions(null, "failed", null, null).get(0).getLoanId());
        assertEquals(1, service.exceptions(null, null, CreditDecisionReasonCodes.BUREAU_MISSING, null).size());
        assertEquals(2, service.exceptions(null, null, null, product).size());
        assertEquals(0, service.exceptions(null, null, null, product + 1000).size());
        assertEquals(0, service.exceptions("no-such-application", null, null, null).size());
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.exceptions(null, "BOGUS", null, null));
    }

    @Test
    void theEngineOutcomeIsKeptApartFromWhereCbsRoutedIt() {
        // D-01: the engine recommended AUTO_APPROVE but asked for full DD, which CBS holds for IC review
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"FULL_DD\",\"score\":909,\"decisionId\":\"FD-1\"}"));
        final LoanDecisionData decided = service.send(loanId);

        assertEquals("IC_REVIEW_REQUIRED", decided.getDecision(), "CBS routing");
        assertEquals("AUTO_APPROVE", decided.getEngineDecision(), "what the engine said");
        assertEquals("AUTO_APPROVE", service.status(loanId).getEngineDecision());
        // an application that was never sent has no engine outcome to show
        assertNull(service.status(applicant("A-9")).getEngineDecision());
    }

    @Test
    void aLiveGoOutcomeRoutesToLastIcReviewRatherThanStraightToContract() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720,\"decisionId\":\"GO-1\"}"));
        final LoanDecisionData decided = service.send(loanId);

        // CGLT-876: GO still needs the last IC review — contract stays blocked until next stage is Prepare and sign
        assertTrue(decided.isBlocksContract(), "GO does not open Prepare and sign contract before IC");
        assertFalse(decided.isBlocksIcReview(), "GO enters IC at the last configured level");
        assertTrue(service.routesToLastIcReview(loanId));
        final String goNextStep = jdbc.queryForObject("SELECT next_step FROM m_credit_decision_log ORDER BY id DESC LIMIT 1", String.class);
        assertNotNull(goNextStep);
        assertFalse(goNextStep.contains("Due Diligence complete"), "reply must not claim Due Diligence is already complete: " + goNextStep);
        service.assertOutcomeReceived(loanId);
        service.assertIcReviewAllowed(loanId);
        final GeneralPlatformDomainRuleException early = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertContractAllowed(loanId, "moved to Prepare and sign contract"));
        assertEquals("error.msg.creditdecision.loan.ic.review.required", early.getGlobalisationMessageCode());

        // parking at a bypassed / destination IC state alone must not open the contract (D-02)
        stage(loanId, 1700);
        setNextDecisionState(loanId, 1800);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertContractAllowed(loanId, "moved to Prepare and sign contract"));

        // only when the last IC has set next stage to Prepare and sign contract
        readyForContract(loanId, 1800);
        service.assertContractAllowed(loanId, "moved to Prepare and sign contract");
        assertFalse(service.status(loanId).isBlocksContract());
    }

    @Test
    void revalidationHoldsAutoApproveWhenAnotherActiveLoanExceedsThePolicy() {
        final long loanId = readyApplication();
        // No other open loans allowed. Insert before the first active-profile cache load in send().
        jdbc.update("INSERT INTO m_credit_decision_version_rule (version_id, scope, scope_key, rule_key, rule_value) "
                + "SELECT v.id, 'GLOBAL', '*', 'maxConcurrentLoans', 0 FROM m_credit_decision_profile_version v WHERE v.status = 'ACTIVE'");
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        service.send(loanId);
        assertTrue(service.bypassesIcReview(loanId));

        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        loan("ACTIVE-OTHER", clientId, product, 300, "10000");

        assertFalse(service.revalidateAutomation(loanId));
        assertFalse(service.bypassesIcReview(loanId));
        assertEquals(CreditDecisionLoanData.NOT_SENT,
                jdbc.queryForObject("SELECT request_status FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId));
        assertNotNull(jdbc.queryForObject("SELECT error_message FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId));
        assertNull(jdbc.queryForObject("SELECT request_id FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId),
                "CGLT-877 D-16: hold clears request_id so the next Send is a fresh attempt");
        assertNull(jdbc.queryForObject("SELECT decision_id FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId));
        assertTrue(service.isOnExceptionQueue(loanId));
        assertTrue(jdbc.queryForObject("SELECT reason_codes FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId)
                .contains(CreditDecisionReasonCodes.REVALIDATION_CONCURRENT_LOANS));
    }

    @Test
    void aResendAfterRevalidationHoldUsesAFreshRequestIdAndCanDecideAgain() {
        // CGLT-877 D-16: after GO is held at revalidation, reusing the old requestId collides with the prior log decision
        // ("first reply still stands") even though the loan has no current decision.
        final long loanId = readyApplication();
        jdbc.update("INSERT INTO m_credit_decision_version_rule (version_id, scope, scope_key, rule_key, rule_value) "
                + "SELECT v.id, 'GLOBAL', '*', 'maxConcurrentLoans', 0 FROM m_credit_decision_profile_version v WHERE v.status = 'ACTIVE'");
        engine.script.add(reply("{\"decisionId\":\"dec_before_hold\",\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"proceed\","
                + "\"score\":720}"));
        final LoanDecisionData first = service.send(loanId);
        final String firstRequestId = first.getRequestId();
        assertEquals("AUTO_APPROVE", first.getDecision());
        assertEquals("dec_before_hold", first.getDecisionId());

        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        loan("ACTIVE-OTHER-D16", clientId, product, 300, "10000");
        assertFalse(service.revalidateAutomation(loanId));

        // Simulate a pre-fix hold that left request_id / decision_id in place (QA loan 438498 style).
        jdbc.update("UPDATE m_loan_credit_decision SET request_id = ?, decision_id = ?, request_json = ? WHERE loan_id = ?", firstRequestId,
                "dec_before_hold", first.getRequestJson(), loanId);

        engine.script.add(reply("{\"decisionId\":\"dec_after_hold\",\"recommendation\":\"IC_REVIEW_REQUIRED\",\"recommendedAction\":\"review\","
                + "\"score\":610}"));
        final LoanDecisionData second = service.send(loanId);

        assertNotEquals(firstRequestId, second.getRequestId(), "must mint a new requestId after revalidation hold");
        assertEquals(CreditDecisionLoanData.DECIDED, second.getRequestStatus());
        assertEquals("IC_REVIEW_REQUIRED", second.getDecision());
        assertEquals("dec_after_hold", second.getDecisionId());
        assertNull(second.getErrorMessage());
        assertFalse(outcomes(loanId).isEmpty());
    }

    @Test
    void aResendFromFailedWithADecidedRequestIdMintsAFreshId() {
        // CGLT-877 D-16 (partly-fixed bounce): FAILED that still holds a requestId which already got a decision must
        // not reuse that id — otherwise every Send conflicts and the "send again" note just loops.
        final long loanId = readyApplication();
        engine.script.add(reply("{\"decisionId\":\"dec_failed_loop\",\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"proceed\","
                + "\"score\":720}"));
        final LoanDecisionData first = service.send(loanId);
        final String firstRequestId = first.getRequestId();
        assertEquals(CreditDecisionLoanData.DECIDED, first.getRequestStatus());

        jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, decision = NULL, score = NULL, decision_id = NULL, "
                + "error_message = ?, assessment_status = ?, workflow_state = ? WHERE loan_id = ?",
                CreditDecisionLoanData.FAILED, "This application has no current decision to keep; send again.",
                CreditDecisionEngineReply.STATUS_FAILED, "BLOCKED_CONFLICT", loanId);
        assertEquals(firstRequestId,
                jdbc.queryForObject("SELECT request_id FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId));

        engine.script.add(reply("{\"decisionId\":\"dec_after_failed\",\"recommendation\":\"IC_REVIEW_REQUIRED\",\"recommendedAction\":\"review\","
                + "\"score\":610}"));
        final LoanDecisionData second = service.send(loanId);

        assertNotEquals(firstRequestId, second.getRequestId(), "FAILED resend must mint a new requestId: " + second.getRequestId());
        assertEquals(CreditDecisionLoanData.DECIDED, second.getRequestStatus());
        assertEquals("IC_REVIEW_REQUIRED", second.getDecision());
        assertEquals("dec_after_failed", second.getDecisionId());
        assertNull(second.getErrorMessage());
    }

    @Test
    void aResendFromSentWithADecidedRequestIdMintsAFreshId() {
        // CGLT-877 D-16: SENT that still holds a requestId which already got a decision must mint a new id on Send.
        final long loanId = readyApplication();
        engine.script.add(reply("{\"decisionId\":\"dec_sent_loop\",\"recommendation\":\"AUTO_APPROVE\",\"recommendedAction\":\"proceed\","
                + "\"score\":720}"));
        final LoanDecisionData first = service.send(loanId);
        final String firstRequestId = first.getRequestId();

        jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, decision = NULL, score = NULL, decision_id = NULL, "
                + "error_message = NULL, assessment_status = NULL, workflow_state = ? WHERE loan_id = ?",
                CreditDecisionLoanData.SENT, "HANDED_OFF", loanId);

        engine.script.add(reply("{\"decisionId\":\"dec_after_sent\",\"recommendation\":\"IC_REVIEW_REQUIRED\",\"recommendedAction\":\"review\","
                + "\"score\":615}"));
        final LoanDecisionData second = service.send(loanId);

        assertNotEquals(firstRequestId, second.getRequestId(), "SENT resend must mint a new requestId");
        assertEquals(CreditDecisionLoanData.DECIDED, second.getRequestStatus());
        assertEquals("IC_REVIEW_REQUIRED", second.getDecision());
        assertEquals("dec_after_sent", second.getDecisionId());
        assertNull(second.getErrorMessage());
    }

    @Test
    void revalidationHoldsAutoApproveWhenArrearsExceedTolerance() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        service.send(loanId);

        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        final long other = loan("ARREARS-OTHER", clientId, product, 300, "10000");
        jdbc.update("INSERT INTO m_loan_arrears_aging (loan_id, total_overdue_derived) VALUES (?, 250.00)", other);

        // assertContractAllowed must hold then refuse (hold commits even if the outer command TX rolls back)
        final GeneralPlatformDomainRuleException refused = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertContractAllowed(loanId, "moved to Prepare and sign contract"));
        assertEquals("error.msg.creditdecision.loan.revalidation.held", refused.getGlobalisationMessageCode());
        assertTrue(service.isOnExceptionQueue(loanId));
        assertTrue(jdbc.queryForObject("SELECT reason_codes FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId)
                .contains(CreditDecisionReasonCodes.REVALIDATION_ARREARS));
        assertEquals(CreditDecisionReasonCodes.REVALIDATION_ARREARS, CreditDecisionReasonCodes.forException(
                CreditDecisionLoanData.EXCEPTION_HELD, jdbc.queryForObject(
                        "SELECT error_message FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId)));
        // CGLT-876 D-11: after a failed recheck, GO must not still look routable to the last IC level
        assertFalse(service.routesToLastIcReview(loanId));
        assertFalse(service.revalidateAutomation(loanId), "already held — revalidation stays false");
    }

    @Test
    void revalidationHoldsAutoApproveWhenApplicationStatusChanged() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        service.send(loanId);

        jdbc.update("UPDATE m_loan SET loan_status_id = 200 WHERE id = ?", loanId);

        assertFalse(service.revalidateAutomation(loanId));
        assertFalse(service.bypassesIcReview(loanId));
        assertTrue(jdbc.queryForObject("SELECT reason_codes FROM m_loan_credit_decision WHERE loan_id = ?", String.class, loanId)
                .contains(CreditDecisionReasonCodes.REVALIDATION_STATUS_CHANGED));
        // FR-03: status-change holds stay on the exception queue even when the loan has left pending approval
        assertTrue(service.isOnExceptionQueue(loanId));
    }

    @Test
    void anApplicationThatNeedsIcReviewGoesThroughItAndReachesTheContractAfterwards() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":610,\"reasonCodes\":[\"BUREAU_SCORE_MARGINAL\"]}"));
        final LoanDecisionData decided = service.send(loanId);

        // Due Diligence still happens, IC review is open and the contract is not
        assertTrue(decided.isBlocksContract());
        assertFalse(decided.isBlocksIcReview());
        assertFalse(service.routesToLastIcReview(loanId));
        final String reviewNextStep = jdbc.queryForObject("SELECT next_step FROM m_credit_decision_log ORDER BY id DESC LIMIT 1",
                String.class);
        assertNotNull(reviewNextStep);
        assertFalse(reviewNextStep.contains("Due Diligence complete"),
                "reply must not claim Due Diligence is already complete: " + reviewNextStep);
        service.assertOutcomeReceived(loanId, "moved to Due Diligence");
        service.assertNotIneligible(loanId, "moved to Due Diligence");
        service.assertIcReviewAllowed(loanId);
        final GeneralPlatformDomainRuleException early = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertContractAllowed(loanId, "moved to Prepare and sign contract"));
        assertEquals("error.msg.creditdecision.loan.ic.review.required", early.getGlobalisationMessageCode());

        // IC progress alone (without next=1900) keeps the contract closed
        stage(loanId, 1500);
        setNextDecisionState(loanId, 1600);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertContractAllowed(loanId, "moved to Prepare and sign contract"));

        // once the last IC has pointed at Prepare and sign contract, the contract is open
        readyForContract(loanId, 1500);
        service.assertContractAllowed(loanId, "moved to Prepare and sign contract");
        assertFalse(service.status(loanId).isBlocksContract());
    }

    @Test
    void anIneligibleApplicationCanOnlyBeRejectedAndAShadowProfileNeverHoldsAnything() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"INELIGIBLE\",\"score\":280}"));
        service.send(loanId);
        for (final String action : List.of("approved", "moved to Due Diligence", "put through IC review")) {
            final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class,
                    () -> service.assertNotIneligible(loanId, action));
            assertEquals("error.msg.creditdecision.loan.ineligible", e.getGlobalisationMessageCode());
            assertTrue(e.getDefaultUserMessage().contains("can only be rejected"));
        }
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.assertOutcomeReceived(loanId));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.assertIcReviewAllowed(loanId));

        jdbc.update("UPDATE m_credit_decision_profile SET mode = 'SHADOW'");
        service.assertNotIneligible(loanId, "approved");
        service.assertContractAllowed(loanId, "moved to Prepare and sign contract");
        service.assertIcReviewAllowed(loanId);
        assertFalse(service.routesToLastIcReview(loanId));
        final LoanDecisionData shadow = service.status(loanId);
        assertFalse(shadow.isBlocksContract());
        assertFalse(shadow.isBlocksIcReview());
    }

    @Test
    void theRiskTierMaximumExposureAndModelVersionAreKeptWithTheOutcomeAndInTheLog() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"scoringStatus\":\"COMPLETED\",\"recommendation\":\"AUTO_APPROVE\",\"score\":731,"
                + "\"riskTier\":\"LOW\",\"maxAllowedExposure\":150000.50,\"modelVersion\":\"scorecard-v3\"}"));
        final LoanDecisionData decided = service.send(loanId);

        assertEquals("LOW", decided.getRiskTier());
        assertEquals(0, new BigDecimal("150000.50").compareTo(decided.getMaxExposure()));
        assertEquals("scorecard-v3", decided.getModelVersion());
        final Map<String, Object> log = jdbc.queryForMap("SELECT * FROM m_credit_decision_log ORDER BY id DESC LIMIT 1");
        assertEquals("LOW", log.get("risk_tier"));
        assertEquals("scorecard-v3", log.get("model_version"));

        // re-opening the verification clears them with the outcome
        service.unverify(loanId);
        final LoanDecisionData cleared = service.status(loanId);
        assertNull(cleared.getRiskTier());
        assertNull(cleared.getMaxExposure());
        assertNull(cleared.getModelVersion());
    }

    @Test
    void theDecisionIsPublishedSoAnIneligibleApplicationCanBeRejected() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"INELIGIBLE\",\"reasonCodes\":[\"ACTIVE_DEFAULT\"]}"));
        service.send(loanId);

        assertEquals(1, published.size());
        final CreditDecisionOutcomeRecorded event = (CreditDecisionOutcomeRecorded) published.get(0);
        assertEquals(loanId, event.getLoanId());
        assertEquals("INELIGIBLE", event.getDecision());
        assertEquals("ACTIVE_DEFAULT", event.getReasonCodes());
        assertTrue(event.isLive());

        service.recordRejection(loanId, true, "The application was rejected automatically");
        service.recordRejection(loanId, false, "Could not reject");
        final List<CreditDecisionLoanData.EventData> history = service.history(loanId);
        assertEquals("FAILED", history.get(0).getEventType());
        assertEquals("REJECTED", history.get(1).getEventType());
        assertEquals("INELIGIBLE", history.get(1).getDecision());
    }

    @Test
    void aFailedSendPublishesNothing() {
        final long loanId = readyApplication();
        engine.script.add(new java.io.IOException("connection refused"));
        service.send(loanId);
        assertTrue(published.isEmpty());
    }

    // ---------------------------------------------------------------- automatic start

    @Test
    void anApplicationInAProfileIsFlaggedVerifiedAndSentOnceItsReviewIsAccepted() {
        profile("LIVE", "amount", "term", "currency");
        connectEngine();
        extendedLifecycle(true);
        final long loanId = applicant("A-1");
        stage(loanId, 1000);
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":640}"));

        service.autoStart(loanId);

        final LoanDecisionData status = service.status(loanId);
        assertTrue(status.isRequired());
        assertEquals(CreditDecisionLoanData.VERIFIED, status.getVerificationStatus());
        assertEquals(CreditDecisionLoanData.DECIDED, status.getRequestStatus());
        assertEquals("IC_REVIEW_REQUIRED", status.getDecision());
        assertEquals(List.of("ROUTED", "DECIDED", "VERIFIED", "FLAGGED"), service.history(loanId).stream()
                .map(CreditDecisionLoanData.EventData::getEventType).collect(java.util.stream.Collectors.toList()));
        assertTrue(service.history(loanId).get(3).getDetail().startsWith("Automatically"));
        assertEquals(1, engine.bodies.size());

        // nothing is sent again once there is an outcome
        service.autoStart(loanId);
        assertEquals(1, engine.bodies.size());
    }

    @Test
    void automaticStartLeavesAloneWhatItShould() {
        profile("LIVE", "amount");
        connectEngine();
        extendedLifecycle(true);

        // an officer switched the decision off for this application
        final long switchedOff = applicant("A-1");
        service.setRequired(switchedOff, true);
        service.setRequired(switchedOff, false);
        stage(switchedOff, 1000);
        service.autoStart(switchedOff);
        assertFalse(service.isRequired(switchedOff));

        // not yet reviewed, and already past the review
        final long notReviewed = applicant("A-2");
        service.autoStart(notReviewed);
        assertFalse(service.isRequired(notReviewed));
        final long pastReview = applicant("A-3");
        stage(pastReview, 1200);
        service.autoStart(pastReview);
        assertFalse(service.isRequired(pastReview));

        // a product that is in no profile, and a profile that is switched off
        final long otherProductLoan = loan("B-1", client("C-B1"), otherProduct, 100, "9000");
        stage(otherProductLoan, 1000);
        service.autoStart(otherProductLoan);
        assertFalse(service.isRequired(otherProductLoan));
        final long inOffProfile = applicant("A-4");
        stage(inOffProfile, 1000);
        jdbc.update("UPDATE m_credit_decision_profile SET mode = 'OFF'");
        service.autoStart(inOffProfile);
        assertFalse(service.isRequired(inOffProfile));
        assertTrue(engine.bodies.isEmpty());
    }

    @Test
    void whenTheEngineCannotBeReachedAutomaticStartLeavesTheApplicationReadyToSendByHand() {
        profile("LIVE", "amount");
        connectEngine();
        extendedLifecycle(true);
        final long loanId = applicant("A-1");
        stage(loanId, 1000);
        engine.script.add(new java.io.IOException("connection refused"));

        service.autoStart(loanId);

        final LoanDecisionData status = service.status(loanId);
        assertTrue(status.isRequired());
        assertEquals(CreditDecisionLoanData.FAILED, status.getRequestStatus());
        assertTrue(status.getBlockers().isEmpty(), "the officer can send it again");
        assertTrue(status.isBlocksApproval());

        // and a disconnected engine is not an error either
        jdbc.update("UPDATE m_credit_decision_connection SET enabled = 0 WHERE id = 1");
        final long second = applicant("A-2");
        stage(second, 1000);
        service.autoStart(second);
        assertEquals(CreditDecisionLoanData.NOT_SENT, service.status(second).getRequestStatus());
        assertTrue(service.status(second).isRequired());
    }

    @Test
    void aPendingAutoStartOutboxRowIsDrainedAndMarkedDone() {
        // CGLT-877: enqueue survives until drain/process — simulating a restart that lost the in-memory worker
        profile("LIVE", "amount", "term", "currency");
        connectEngine();
        extendedLifecycle(true);
        final long loanId = applicant("A-OUTBOX");
        stage(loanId, 1000);
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":640}"));

        autoStart.enqueue(loanId);
        assertEquals(CreditDecisionAutoStart.PENDING,
                jdbc.queryForObject("SELECT status FROM m_credit_decision_auto_start WHERE loan_id = ?", String.class, loanId));

        assertEquals(1, autoStart.drainPending());
        assertEquals(CreditDecisionLoanData.DECIDED, service.status(loanId).getRequestStatus());
        assertEquals(CreditDecisionAutoStart.DONE,
                jdbc.queryForObject("SELECT status FROM m_credit_decision_auto_start WHERE loan_id = ?", String.class, loanId));
        assertEquals(1, engine.bodies.size());

        // draining again does not re-send
        assertEquals(0, autoStart.drainPending());
        assertEquals(1, engine.bodies.size());
    }

    @Test
    void aHeldApplicationIsReevaluatedAutomaticallyOnceMissingBureauDataArrives() {
        // CGLT-877: HELD for missing bureau → officer pulls CRB → scheduleIfHeld re-sends without REEVALUATE
        profile("LIVE", "amount", "bscore");
        connectEngine();
        extendedLifecycle(true);
        final long loanId = applicant("A-HELD-REEVAL");
        stage(loanId, 1000);
        service.setRequired(loanId, true);
        service.verify(loanId, null);

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));
        assertTrue(service.isHeldForMissingData(loanId));
        assertEquals(CreditDecisionLoanData.NOT_SENT, service.status(loanId).getRequestStatus());

        // not held → scheduleIfHeld must not enqueue
        final long ready = applicant("A-READY");
        stage(ready, 1000);
        bureau(ready, "700", 0);
        service.setRequired(ready, true);
        service.verify(ready, null);
        service.send(ready);
        assertFalse(service.isHeldForMissingData(ready));
        autoStart.scheduleIfHeld(ready);
        assertEquals(0, jdbc.queryForList("SELECT loan_id FROM m_credit_decision_auto_start WHERE loan_id = ?", ready).size());

        // missing data arrives; gate still open, then durable outbox path (enqueue + drain) re-sends
        bureau(loanId, "688", 0);
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":688}"));
        assertTrue(service.isHeldForMissingData(loanId));
        autoStart.enqueue(loanId);
        assertEquals(1, autoStart.drainPending());
        assertEquals(CreditDecisionLoanData.DECIDED, service.status(loanId).getRequestStatus());
        assertEquals("AUTO_APPROVE", service.status(loanId).getDecision());
        assertFalse(service.isHeldForMissingData(loanId));
        assertEquals(CreditDecisionAutoStart.DONE,
                jdbc.queryForObject("SELECT status FROM m_credit_decision_auto_start WHERE loan_id = ?", String.class, loanId));
    }

    // ---------------------------------------------------------------- loan stages

    private void extendedLifecycle(final boolean on) {
        jdbc.update("DELETE FROM c_configuration WHERE name = 'Add-More-Stages-To-A-Loan-Life-Cycle'");
        jdbc.update("INSERT INTO c_configuration (name, enabled, is_trap_door) VALUES ('Add-More-Stages-To-A-Loan-Life-Cycle', ?, 0)", on);
    }

    private void stage(final long loanId, final Integer state) {
        jdbc.update("UPDATE m_loan SET loan_decision_state = ? WHERE id = ?", state, loanId);
    }

    private void setNextDecisionState(final long loanId, final Integer nextState) {
        final Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM m_loan_decision WHERE loan_id = ?", Integer.class, loanId);
        if (exists == null || exists == 0) {
            jdbc.update("INSERT INTO m_loan_decision (loan_id, next_loan_ic_review_decision_state) VALUES (?, ?)", loanId, nextState);
        } else {
            jdbc.update("UPDATE m_loan_decision SET next_loan_ic_review_decision_state = ? WHERE loan_id = ?", nextState, loanId);
        }
    }

    /** Current IC state after the last level signed; next stage is Prepare and sign contract (1900). */
    private void readyForContract(final long loanId, final Integer currentIcState) {
        stage(loanId, currentIcState);
        setNextDecisionState(loanId, 1900);
    }

    @Test
    void withTheExtendedLifecycleTheDecisionIsWorkedAfterTheReviewAndBeforeDueDiligence() {
        profile("LIVE", "amount");
        connectEngine();
        extendedLifecycle(true);
        final long loanId = applicant("A-1");

        // nothing has been reviewed yet: the flag can be set, but there is nothing to verify or send
        service.setRequired(loanId, true);
        assertTrue(service.status(loanId).isCanChangeFlag());
        assertFalse(service.status(loanId).isReviewStageOpen());
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.verify(loanId, null));

        // the review is accepted: verify and send
        stage(loanId, 1000);
        assertTrue(service.status(loanId).isReviewStageOpen());
        service.verify(loanId, null);
        service.send(loanId);

        // Due Diligence is accepted: the decision is read-only from here
        stage(loanId, 1200);
        final LoanDecisionData later = service.status(loanId);
        assertFalse(later.isReviewStageOpen());
        assertFalse(later.isCanChangeFlag());
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.setRequired(loanId, false));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.unverify(loanId));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));
        assertEquals(CreditDecisionLoanData.DECIDED, later.getRequestStatus());
    }

    @Test
    void withoutTheExtendedLifecycleAnyPendingApplicationCanBeWorked() {
        profile("LIVE", "amount");
        final long loanId = applicant("A-1");
        service.setRequired(loanId, true);
        assertTrue(service.status(loanId).isReviewStageOpen());
        service.verify(loanId, null);
    }

    @Test
    void icReviewWaitsForTheOutcomeAndOnlyAnIcReviewRequiredApplicationGoesThroughIt() {
        profile("LIVE", "amount");
        connectEngine();
        final long loanId = applicant("A-1");
        service.assertIcReviewAllowed(loanId);

        // flagged but no outcome yet
        service.setRequired(loanId, true);
        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertIcReviewAllowed(loanId));
        assertEquals("error.msg.creditdecision.loan.outcome.required", e.getGlobalisationMessageCode());

        service.verify(loanId, null);
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\"}"));
        service.send(loanId);
        service.assertIcReviewAllowed(loanId);

        service.unverify(loanId);
        service.setRequired(loanId, false);
        service.assertIcReviewAllowed(loanId);
    }

    @Test
    void theReviewCannotBeReturnedOnceTheEngineHasGivenItsOutcome() {
        final long loanId = readyApplication();
        service.assertReviewCanBeReturned(loanId);

        service.send(loanId);
        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertReviewCanBeReturned(loanId));
        assertEquals("error.msg.creditdecision.loan.review.cannot.be.returned", e.getGlobalisationMessageCode());

        // re-opening the verification clears the outcome and the review can be returned again
        service.unverify(loanId);
        service.assertReviewCanBeReturned(loanId);

        final long other = applicant("A-2");
        service.assertReviewCanBeReturned(other);
    }

    @Test
    void theRequirementCannotBeRemovedOnceTheEngineHasGivenItsOutcome() {
        final long loanId = readyApplication();
        assertTrue(service.status(loanId).isCanChangeFlag());
        service.send(loanId);

        assertFalse(service.status(loanId).isCanChangeFlag());
        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.setRequired(loanId, false));
        assertEquals("error.msg.creditdecision.loan.already.decided", e.getGlobalisationMessageCode());
        assertTrue(service.isRequired(loanId));

        // re-opening the verification clears the outcome, and then the requirement can be taken off
        service.unverify(loanId);
        assertTrue(service.status(loanId).isCanChangeFlag());
        service.setRequired(loanId, false);
        assertFalse(service.isRequired(loanId));
    }

    @Test
    void anIcReviewOutcomeCanBeAskedAgainInTheReviewStageButAFinalOneAndAnyOutcomeAfterItCannot() {
        profile("LIVE", "amount");
        connectEngine();
        extendedLifecycle(true);
        final long loanId = applicant("A-1");
        service.setRequired(loanId, true);
        stage(loanId, 1000);
        service.verify(loanId, null);
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":640}"));
        assertEquals("IC_REVIEW_REQUIRED", service.send(loanId).getDecision());

        // the details were corrected, so the request can go again from the review
        final LoanDecisionData waiting = service.status(loanId);
        assertTrue(waiting.isSendStageOpen());
        assertTrue(waiting.getBlockers().isEmpty(), waiting.getBlockers().toString());
        engine.script.add(reply("{\"recommendation\":\"AUTO_APPROVE\",\"score\":720}"));
        assertEquals("AUTO_APPROVE", service.send(loanId).getDecision());

        // AUTO_APPROVE is final
        final LoanDecisionData done = service.status(loanId);
        assertEquals(List.of(CreditDecisionLoanData.BLOCKER_OUTCOME_FINAL), done.getBlockers());
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));

        // nothing is sent once Due Diligence has been accepted; GO still needs last IC before contract
        stage(loanId, 1200);
        assertFalse(service.status(loanId).isSendStageOpen());
        assertFalse(service.status(loanId).isBlocksIcReview(), "GO opens IC at the last level");
        assertTrue(service.status(loanId).isBlocksContract(), "GO does not open contract from Due Diligence alone");
    }

    @Test
    void whatWasDoneToTheDecisionIsKeptWithWhoAndWhen() {
        profile("LIVE", "amount");
        connectEngine();
        final long loanId = applicant("A-1");
        actAs("loan.officer");
        service.setRequired(loanId, true);
        actAs("credit.analyst");
        service.verify(loanId, "Checked with the customer");
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\",\"score\":640,\"reasonCodes\":[\"R1\",\"R2\"]}"));
        service.send(loanId);
        service.unverify(loanId);
        service.setRequired(loanId, false);

        final List<CreditDecisionLoanData.EventData> history = service.history(loanId);
        assertEquals(List.of("UNFLAGGED", "REOPENED", "ROUTED", "DECIDED", "VERIFIED", "FLAGGED"),
                history.stream().map(CreditDecisionLoanData.EventData::getEventType).collect(java.util.stream.Collectors.toList()));
        assertEquals("loan.officer", history.get(5).getActor());
        assertEquals("credit.analyst", history.get(4).getActor());
        assertEquals("Checked with the customer", history.get(4).getDetail());

        final CreditDecisionLoanData.EventData decided = history.get(3);
        assertEquals("IC_REVIEW_REQUIRED", decided.getDecision());
        assertEquals(0, new BigDecimal("640").compareTo(decided.getScore()));
        assertEquals("R1, R2", decided.getDetail());
        // the request and the reply of that send are in the decision log
        assertNotNull(decided.getLogId());
        assertEquals("IC_REVIEW_REQUIRED", jdbc.queryForObject("SELECT decision FROM m_credit_decision_log WHERE id = ?", String.class, decided.getLogId()));
        assertTrue(history.get(1).getDetail().contains("IC_REVIEW_REQUIRED"));
        assertNotNull(decided.getOccurredOn());
    }

    @Test
    void aFailedAndAHeldRequestAreKeptInTheHistoryToo() {
        final long loanId = readyApplication();
        engine.script.add(new java.io.IOException("connection refused"));
        service.send(loanId);
        assertEquals("FAILED", service.history(loanId).get(0).getEventType());
        assertTrue(service.history(loanId).get(0).getDetail().contains("connection refused"));
    }

    @Test
    void theOutcomeHoldNamesTheStepThatIsRefused() {
        final long loanId = readyApplication();
        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.assertOutcomeReceived(loanId, "moved to Due Diligence"));
        assertTrue(e.getDefaultUserMessage().contains("moved to Due Diligence"));
    }

    // ---------------------------------------------------------------- what is sent for a client

    @Test
    void theCatalogueValuesAreWorkedOutFromTheLoanTheClientTheirHistoryTheBureauAndTheDueDiligence() {
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Retail'), ('Stock purchase')");
        final long retail = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Retail'", Long.class);
        final long stock = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Stock purchase'", Long.class);
        final long clientId = client("C-100");
        jdbc.update("UPDATE m_client SET client_classification_cv_id = ? WHERE id = ?", retail, clientId);

        // closed on time and late, one still active and overdue, one written off within 24 months
        final long closed = loan("L-10", clientId, product, 600, "20000");
        jdbc.update("INSERT INTO m_loan_repayment_schedule (loan_id, duedate, obligations_met_on_date, completed_derived) VALUES "
                + "(?, '2026-03-01', '2026-03-11', 1), (?, '2026-04-01', '2026-04-01', 1), (?, '2025-09-01', '2025-12-01', 1)", closed, closed,
                closed);
        final long active = loan("L-11", clientId, product, 300, "30000");
        jdbc.update("INSERT INTO m_loan_repayment_schedule (loan_id, duedate, obligations_met_on_date, completed_derived) VALUES "
                + "(?, '2026-10-01', NULL, 0), (?, '2026-12-01', NULL, 0)", active, active);
        jdbc.update("INSERT INTO m_loan_arrears_aging (loan_id, total_overdue_derived) VALUES (?, 1500.50)", active);
        final long writtenOff = loan("L-12", clientId, product, 601, "10000");
        jdbc.update("UPDATE m_loan SET writtenoffon_date = '2025-02-10' WHERE id = ?", writtenOff);

        final long current = loan("L-20", clientId, product, 100, "40000");
        jdbc.update("UPDATE m_loan SET loanpurpose_cv_id = ? WHERE id = ?", stock, current);
        bureau(current, "688", 0);
        jdbc.update("UPDATE m_transunion_crb_header SET request_no = ' TU-2026-778 '");
        jdbc.update("UPDATE m_transunion_crb_summary SET fc_all_sectors = 2");
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Rwanda')");
        final long rwanda = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Rwanda'", Long.class);
        jdbc.update("INSERT INTO m_address (country_id) VALUES (NULL), (?)", rwanda);
        jdbc.update("INSERT INTO m_client_address (client_id, address_id, is_active) VALUES (?, 1, 1), (?, 2, 1)", clientId, clientId);
        jdbc.update("INSERT INTO m_business_detail (client_id, business_creation_date) VALUES (?, '2025-11-09'), (?, '2024-05-20')", clientId,
                clientId);
        jdbc.update("INSERT INTO m_loan_decision (loan_id, is_due_diligence_signed, is_reject_due_diligence, "
                + "due_diligence_recommended_amount, due_diligence_term_frequency, due_diligence_term_period_frequency_type, "
                + "is_idea_client) VALUES (?, 1, 0, 35000, 10, 2, 0)", current);
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Host')");
        final long host = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Host'", Long.class);
        jdbc.update("INSERT INTO m_client_other_info (client_id, strata_cv_id) VALUES (?, ?)", clientId, host);
        jdbc.update("UPDATE m_loan SET loan_counter = 2, approved_principal = 38000, fixed_emi_amount = 3500 WHERE id = ?", current);

        final List<String> every = new ArrayList<>(CreditDecisionCatalogue.items().keySet());
        final Map<String, Object> values = facts.resolve(current, every, TODAY);

        assertEquals(0, new BigDecimal("40000").compareTo((BigDecimal) values.get("amount")));
        assertEquals(12L, values.get("term"));
        assertEquals("KES", values.get("currency"));
        assertEquals("Stock purchase", values.get("purpose"));
        assertEquals("Host", values.get("custCat"));
        assertEquals("Running", values.get("bizStage"));
        assertEquals(2, values.get("loanCycle"));
        assertEquals(1L, values.get("doneCycles"));
        assertFalse(values.containsKey("tranche"), "no disbursement rows means trancheNumber is omitted, not invented as 1");
        assertFalse(values.containsKey("selLimit"), "CBS copies the requested amount into approved_principal; not a limit before approval");
        assertEquals(0, new BigDecimal("3500").compareTo((BigDecimal) values.get("monthlyRepay")));
        assertEquals(36, values.get("age"));
        assertEquals(24L, values.get("tenure"));
        assertEquals("Retail", values.get("sector"));
        assertEquals(1L, values.get("cycles"));
        assertEquals(39, values.get("dpd")); // 2026-10-01 still unpaid on 2026-11-09
        assertEquals(2, values.get("late")); // 10 days on L-10 and the unpaid one on L-11
        assertEquals(0, new BigDecimal("1500.5").compareTo((BigDecimal) values.get("arrears")));
        assertEquals(1L, values.get("activeInt"));
        assertEquals("WRITTEN_OFF", values.get("prev"));
        assertEquals("Yes", values.get("wo"));
        assertEquals(0, new BigDecimal("688").compareTo((BigDecimal) values.get("bscore")));
        assertEquals("No", values.get("blist"));
        assertEquals(2L, values.get("bactive"));
        assertEquals(RECENT_REPORT, values.get("bdate"));
        assertEquals("TU-2026-778", values.get("benq"));
        assertEquals("Yes", values.get("bfraud"));
        assertEquals("Rwanda", values.get("resid"), "the newest active address that names a country");
        assertEquals(29L, values.get("bizMonths"), "whole months from the earliest business start, 2024-05-20");
        assertEquals("Yes", values.get("ddDone"));
        @SuppressWarnings("unchecked")
        final Map<String, Object> diligence = (Map<String, Object>) values.get("ddRes");
        assertEquals("PASSED", diligence.get("result"));
        assertEquals(0, new BigDecimal("35000").compareTo((BigDecimal) diligence.get("recommendedAmount")));
        assertEquals(10L, diligence.get("recommendedTermMonths"));

        // nothing in the core system holds these, so they are always missing
        assertFalse(values.containsKey("channel"));
        assertFalse(values.containsKey("kyc"));
        assertFalse(values.containsKey("bbank"));
    }


    @Test
    void aBankGuaranteeLetterIsNotSentAsTheStatementReference() {
        // CGLT-880 D-05
        final long loanId = applicant("A-CF-STMT");
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Guarantee')");
        final long guarantee = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Guarantee'", Long.class);
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location, document_type_cv_id) "
                + "VALUES ('loans', ?, 'QA Bank guarantee letter', 'guarantee.pdf', 'docs/guarantee.pdf', ?)", loanId, guarantee);
        assertFalse(facts.resolve(loanId, List.of("cfStmt"), TODAY).containsKey("cfStmt"));
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location) "
                + "VALUES ('loans', ?, 'Bank statement March', 'stmt.pdf', 'docs/stmt.pdf')", loanId);
        @SuppressWarnings("unchecked")
        final Map<String, Object> stmt = (Map<String, Object>) facts.resolve(loanId, List.of("cfStmt"), TODAY).get("cfStmt");
        assertEquals("Bank statement March", stmt.get("name"));
    }

    @Test
    void cashflowFieldsUseActualsForRunningAndProjectionsForIdeaStage() {
        assertEquals("monthlyBusinessSales", CreditDecisionCatalogue.find("cfSales").getDefaultField());
        assertEquals("financialAssessmentType", CreditDecisionCatalogue.find("cfType").getDefaultField());
        assertEquals("statementReference", CreditDecisionCatalogue.find("cfStmt").getDefaultField());

        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('INCOME'), ('EXPENSE'), ('Sales Income'), ('Other Income'), "
                + "('Purchases'), ('Business Expenses'), ('Household Expenses'), ('Stock purchase'), ('Bank statement')");
        final long income = code("INCOME");
        final long expense = code("EXPENSE");
        final long sales = code("Sales Income");
        final long other = code("Other Income");
        final long purchases = code("Purchases");
        final long bizExp = code("Business Expenses");
        final long house = code("Household Expenses");
        final long stock = code("Stock purchase");
        final long stmtType = code("Bank statement");

        final long running = applicant("A-CF-RUN");
        jdbc.update("UPDATE m_loan SET loanpurpose_cv_id = ?, description = 'Restock inventory', approved_principal = 50000, "
                + "fixed_emi_amount = 4200 WHERE id = ?", stock, running);
        jdbc.update("INSERT INTO m_loan_decision (loan_id, is_idea_client) VALUES (?, 0)", running);
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES "
                + "(?, ?, ?, 'Sales', 8000, 9000, 10000), (?, ?, ?, 'Other', 0, 0, 500), "
                + "(?, ?, ?, 'Buy', 3000, 3000, 4000), (?, ?, ?, 'Biz', 1000, 1000, 1500), (?, ?, ?, 'Home', 500, 500, 500)",
                running, income, sales, running, income, other, running, expense, purchases, running, expense, bizExp, running, expense,
                house);
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location, document_type_cv_id) "
                + "VALUES ('loans', ?, 'MoMo statement March', 'momo.pdf', 'docs/momo.pdf', ?)", running, stmtType);

        final Map<String, Object> actual = facts.resolve(running,
                List.of("cfSales", "cfExp", "cfNet", "cfType", "cfStmt", "cfUse", "cfUseNote", "cfLimit", "cfRepay"), TODAY);
        assertEquals("Actual", actual.get("cfType"));
        assertEquals(0, new BigDecimal("10500").compareTo((BigDecimal) actual.get("cfSales")));
        assertEquals(0, new BigDecimal("6000").compareTo((BigDecimal) actual.get("cfExp")));
        assertEquals(0, new BigDecimal("4500").compareTo((BigDecimal) actual.get("cfNet")));
        assertEquals("Stock purchase", actual.get("cfUse"));
        assertEquals("Restock inventory", actual.get("cfUseNote"));
        assertFalse(actual.containsKey("cfLimit"), "cfLimit waits for approval (CGLT-880 D-06)");
        assertEquals(0, new BigDecimal("4200").compareTo((BigDecimal) actual.get("cfRepay")));
        jdbc.update("UPDATE m_loan SET loan_status_id = 200 WHERE id = ?", running);
        assertEquals(0, new BigDecimal("50000").compareTo(
                (BigDecimal) facts.resolve(running, List.of("cfLimit"), TODAY).get("cfLimit")));
        @SuppressWarnings("unchecked")
        final Map<String, Object> stmt = (Map<String, Object>) actual.get("cfStmt");
        assertEquals("MoMo statement March", stmt.get("name"));

        final long idea = applicant("A-CF-IDEA");
        jdbc.update("INSERT INTO m_loan_decision (loan_id, is_idea_client) VALUES (?, 1)", idea);
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES (?, ?, ?, 'Sales', 0, 0, 0), (?, ?, ?, 'Buy', 0, 0, 0)",
                idea, income, sales, idea, expense, purchases);
        final long salesInfo = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class, idea,
                sales);
        final long buyInfo = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class, idea,
                purchases);
        jdbc.update("INSERT INTO m_loan_cashflow_projection (schedule_id, cashflow_info_id, projection_rate, amount) VALUES "
                + "(1, ?, 10, 12000), (2, ?, 10, 13000), (1, ?, 10, 7000), (2, ?, 10, 7500)", salesInfo, salesInfo, buyInfo, buyInfo);

        final Map<String, Object> projected = facts.resolve(idea, List.of("cfSales", "cfExp", "cfNet", "cfType"), TODAY);
        assertEquals("Projected", projected.get("cfType"));
        assertEquals(0, new BigDecimal("12000").compareTo((BigDecimal) projected.get("cfSales")));
        assertEquals(0, new BigDecimal("7000").compareTo((BigDecimal) projected.get("cfExp")));
        assertEquals(0, new BigDecimal("5000").compareTo((BigDecimal) projected.get("cfNet")));

        // CGLT-880 D-01: flag unset at Review Application, Month0 actuals present → Actual
        final long unknown = applicant("A-CF-NULL");
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES (?, ?, ?, 'Sales', 0, 0, 9000), "
                + "(?, ?, ?, 'Buy', 0, 0, 3000)", unknown, income, sales, unknown, expense, purchases);
        final Map<String, Object> unset = facts.resolve(unknown, List.of("cfSales", "cfExp", "cfNet", "cfType"), TODAY);
        assertEquals("Actual", unset.get("cfType"), "null is_idea_client with Month0 sends Actual");
        assertEquals(0, new BigDecimal("9000").compareTo((BigDecimal) unset.get("cfSales")));
        assertEquals(0, new BigDecimal("3000").compareTo((BigDecimal) unset.get("cfExp")));
        assertEquals(0, new BigDecimal("6000").compareTo((BigDecimal) unset.get("cfNet")));

        // CGLT-880 D-04: flag still null, stage unknown (no start date), projection rows must not force Projected —
        // Month0 Actual wins
        final long preDdRunning = applicant("A-CF-PRE");
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES (?, ?, ?, 'Sales', 0, 0, 1000), (?, ?, ?, 'Buy', 0, 0, 200)",
                preDdRunning, income, sales, preDdRunning, expense, purchases);
        final long preSalesInfo = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class,
                preDdRunning, sales);
        final long preBuyInfo = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class,
                preDdRunning, purchases);
        jdbc.update("INSERT INTO m_loan_cashflow_projection (schedule_id, cashflow_info_id, projection_rate, amount) VALUES "
                + "(1, ?, 10, 15000), (1, ?, 10, 9000)", preSalesInfo, preBuyInfo);
        final Map<String, Object> preDd = facts.resolve(preDdRunning, List.of("cfSales", "cfExp", "cfNet", "cfType"), TODAY);
        assertEquals("Actual", preDd.get("cfType"), "null is_idea_client must not use Projected just because projections exist");
        assertEquals(0, new BigDecimal("1000").compareTo((BigDecimal) preDd.get("cfSales")));
        assertEquals(0, new BigDecimal("200").compareTo((BigDecimal) preDd.get("cfExp")));
        assertEquals(0, new BigDecimal("800").compareTo((BigDecimal) preDd.get("cfNet")));

        // CGLT-880 D-07: Idea before DD (future business start) must not send Month0 labelled Actual
        final long ideaPreDd = applicant("A-CF-IDEA-PRE");
        final Long ideaPreClient = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, ideaPreDd);
        jdbc.update("INSERT INTO m_business_detail (client_id, business_creation_date) VALUES (?, '2027-06-01')", ideaPreClient);
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES "
                + "(?, ?, ?, 'Sales', 0, 0, 300000), (?, ?, ?, 'Buy', 0, 0, 170000)", ideaPreDd, income, sales, ideaPreDd, expense,
                purchases);
        final Map<String, Object> ideaActualTrap = facts.resolve(ideaPreDd, List.of("cfSales", "cfExp", "cfNet", "cfType", "bizStage"),
                TODAY);
        assertEquals("Idea", ideaActualTrap.get("bizStage"));
        assertEquals("Projected", ideaActualTrap.get("cfType"), "Idea before DD never labels Month0 as Actual");
        assertFalse(ideaActualTrap.containsKey("cfSales"), "Idea without projections must not send Month0 sales");
        assertFalse(ideaActualTrap.containsKey("cfExp"));
        assertFalse(ideaActualTrap.containsKey("cfNet"));

        final long ideaSalesInfo = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class,
                ideaPreDd, sales);
        final long ideaBuyInfo = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class,
                ideaPreDd, purchases);
        jdbc.update("INSERT INTO m_loan_cashflow_projection (schedule_id, cashflow_info_id, projection_rate, amount) VALUES "
                + "(1, ?, 10, 550000), (1, ?, 10, 220000)", ideaSalesInfo, ideaBuyInfo);
        final Map<String, Object> ideaProjectedPreDd = facts.resolve(ideaPreDd, List.of("cfSales", "cfExp", "cfNet", "cfType"), TODAY);
        assertEquals("Projected", ideaProjectedPreDd.get("cfType"));
        assertEquals(0, new BigDecimal("550000").compareTo((BigDecimal) ideaProjectedPreDd.get("cfSales")));
        assertEquals(0, new BigDecimal("220000").compareTo((BigDecimal) ideaProjectedPreDd.get("cfExp")));
        assertEquals(0, new BigDecimal("330000").compareTo((BigDecimal) ideaProjectedPreDd.get("cfNet")));

        // CGLT-880 D-07: Idea-stage product (past start + Month0) must still be Projected before DD — not Actual
        final long ideaProductId = jdbc.queryForObject("SELECT id FROM m_product_loan WHERE currency_code = 'USD'", Long.class);
        final long ideaByProduct = loan("A-CF-IDEA-PROD", client("C-A-CF-IDEA-PROD"), ideaProductId, 100, "40000");
        jdbc.update("INSERT INTO m_business_detail (client_id, business_creation_date) VALUES (?, '2020-01-15')",
                jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, ideaByProduct));
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES "
                + "(?, ?, ?, 'Sales', 0, 0, 300000), (?, ?, ?, 'Buy', 0, 0, 170000)", ideaByProduct, income, sales, ideaByProduct, expense,
                purchases);
        final Map<String, Object> ideaProductTrap = facts.resolve(ideaByProduct,
                List.of("cfSales", "cfExp", "cfNet", "cfType", "bizStage"), TODAY);
        assertEquals("Idea", ideaProductTrap.get("bizStage"), "idea-stage product is Idea even with a past start date");
        assertEquals("Projected", ideaProductTrap.get("cfType"), "idea-stage product must not send Month0 labelled Actual");
        assertFalse(ideaProductTrap.containsKey("cfSales"));
        assertFalse(ideaProductTrap.containsKey("cfExp"));
        assertFalse(ideaProductTrap.containsKey("cfNet"));
        final long ideaProdSales = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class,
                ideaByProduct, sales);
        final long ideaProdBuy = jdbc.queryForObject(
                "SELECT id FROM loan_cashflow_information WHERE loan_id = ? AND `ParticularType_cd_ParticularType` = ?", Long.class,
                ideaByProduct, purchases);
        jdbc.update("INSERT INTO m_loan_cashflow_projection (schedule_id, cashflow_info_id, projection_rate, amount) VALUES "
                + "(1, ?, 10, 400000), (1, ?, 10, 180000)", ideaProdSales, ideaProdBuy);
        final Map<String, Object> ideaProductProjected = facts.resolve(ideaByProduct, List.of("cfSales", "cfExp", "cfNet", "cfType"),
                TODAY);
        assertEquals("Projected", ideaProductProjected.get("cfType"));
        assertEquals(0, new BigDecimal("400000").compareTo((BigDecimal) ideaProductProjected.get("cfSales")));
        assertEquals(0, new BigDecimal("180000").compareTo((BigDecimal) ideaProductProjected.get("cfExp")));
        assertEquals(0, new BigDecimal("220000").compareTo((BigDecimal) ideaProductProjected.get("cfNet")));

        // one-sided cashflow: present side is kept, net is omitted (missing side is not zero)
        final long oneSide = applicant("A-CF-ONE");
        jdbc.update("INSERT INTO m_loan_decision (loan_id, is_idea_client) VALUES (?, 0)", oneSide);
        jdbc.update("INSERT INTO loan_cashflow_information (loan_id, `CashFlowType_cd_CashFlowType`, `ParticularType_cd_ParticularType`, "
                + "`Name`, `PreviousMonth2`, `PreviousMonth1`, `Month0`) VALUES (?, ?, ?, 'Sales', 0, 0, 8000)", oneSide, income, sales);
        final Map<String, Object> partial = facts.resolve(oneSide, List.of("cfSales", "cfExp", "cfNet", "cfType"), TODAY);
        assertEquals("Actual", partial.get("cfType"));
        assertEquals(0, new BigDecimal("8000").compareTo((BigDecimal) partial.get("cfSales")));
        assertFalse(partial.containsKey("cfExp"));
        assertFalse(partial.containsKey("cfNet"), "net requires both sales and expenses");

        // CGLT-880 D-08: catalogue text matches the new rules
        final String stmtDesc = CreditDecisionCatalogue.find("cfStmt").getDescription();
        assertTrue(stmtDesc.toLowerCase().contains("bank statement"), stmtDesc);
        assertTrue(stmtDesc.toLowerCase().contains("bare"), stmtDesc);
        final String typeDesc = CreditDecisionCatalogue.find("cfType").getDescription();
        assertTrue(typeDesc.contains("idea-stage"), typeDesc);
        assertTrue(typeDesc.contains("business start date"), typeDesc);
    }

    private long code(final String value) {
        return jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = ?", Long.class, value);
    }

    @Test
    void applicantKycAndKybFieldsComeFromIdentifiersImagesAndLoanEvidence() {
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('National ID'), ('ID Front')");
        final long nationalId = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'National ID'", Long.class);
        final long loanId = applicant("A-KYC");
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);

        jdbc.update("INSERT INTO m_image (location) VALUES ('clients/face.jpg'), ('owners/owner.jpg')");
        jdbc.update("UPDATE m_client SET image_id = 1 WHERE id = ?", clientId);
        // Prefer ClientIdentifierStatus.ACTIVE on active; a newer inactive row must not win
        final int active = ClientIdentifierStatus.ACTIVE.getValue();
        final int inactive = ClientIdentifierStatus.INACTIVE.getValue();
        jdbc.update("INSERT INTO m_client_identifier (client_id, document_type_id, document_key, status, active) VALUES "
                + "(?, ?, '12345678', ?, ?), (?, ?, '99999999', ?, NULL)", clientId, nationalId, active, active, clientId, nationalId,
                inactive);
        final long identifierId = jdbc.queryForObject(
                "SELECT id FROM m_client_identifier WHERE client_id = ? AND document_key = '12345678'", Long.class, clientId);
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location, document_type_cv_id) "
                + "VALUES ('client_identifiers', ?, 'National ID front', 'id-front.jpg', 'ids/front.jpg', "
                + "(SELECT id FROM m_code_value WHERE code_value = 'ID Front'))", identifierId);
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location) "
                + "VALUES ('client_identifiers', ?, 'National ID back', 'id-back.jpg', 'ids/back.jpg')", identifierId);
        // Later client-level "front" must not override the identifier attachment
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location) "
                + "VALUES ('clients', ?, 'Other front scan', 'other-front.jpg', 'clients/other-front.jpg')", clientId);
        jdbc.update("UPDATE m_loan SET description = 'Retail shop in Kigali' WHERE id = ?", loanId);
        jdbc.update("INSERT INTO m_document (parent_entity_type, parent_entity_id, name, file_name, location, is_kiva_profile_image) "
                + "VALUES ('loans', ?, 'Shop photo', 'shop.jpg', 'loans/shop.jpg', 1)", loanId);
        // Inactive owner with higher ownership must not win the owner photo
        jdbc.update("INSERT INTO m_image (location) VALUES ('owners/inactive.jpg')");
        jdbc.update("INSERT INTO m_business_owners (client_id, ownership, image_id, is_active) VALUES (?, 90.00, 3, 0), (?, 60.00, 2, 1)",
                clientId, clientId);

        final Map<String, Object> values = facts.resolve(loanId,
                List.of("idType", "idNo", "idFront", "idBack", "face", "bizDesc", "bizPhoto", "ownerPhoto"), TODAY);

        assertEquals("National ID", values.get("idType"));
        assertEquals("12345678", values.get("idNo"));
        assertEquals("Retail shop in Kigali", values.get("bizDesc"));
        @SuppressWarnings("unchecked")
        final Map<String, Object> front = (Map<String, Object>) values.get("idFront");
        assertEquals("ids/front.jpg", front.get("location"));
        @SuppressWarnings("unchecked")
        final Map<String, Object> back = (Map<String, Object>) values.get("idBack");
        assertEquals("ids/back.jpg", back.get("location"));
        @SuppressWarnings("unchecked")
        final Map<String, Object> face = (Map<String, Object>) values.get("face");
        assertEquals("clients/face.jpg", face.get("location"));
        @SuppressWarnings("unchecked")
        final Map<String, Object> bizPhoto = (Map<String, Object>) values.get("bizPhoto");
        assertEquals("loans/shop.jpg", bizPhoto.get("location"));
        @SuppressWarnings("unchecked")
        final Map<String, Object> ownerPhoto = (Map<String, Object>) values.get("ownerPhoto");
        assertEquals("owners/owner.jpg", ownerPhoto.get("location"));
    }


    @Test
    void anInactiveIdentifierIsNotSentAndOtherInfoNationalIdIsUsedWhenThereIsNoActiveOne() {
        // CGLT-879 D-02: inactive identifiers are never current. D-01: real clients keep the national ID on Other Info.
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Drivers Licence')");
        final long licence = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Drivers Licence'", Long.class);
        final long loanId = applicant("A-INACTIVE-ID");
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        final int inactive = ClientIdentifierStatus.INACTIVE.getValue();
        jdbc.update("INSERT INTO m_client_identifier (client_id, document_type_id, document_key, status, active) VALUES (?, ?, 'DL-999', ?, ?)",
                clientId, licence, inactive, inactive);
        jdbc.update("INSERT INTO m_client_other_info (client_id, national_identification_number) VALUES (?, '11998877665544')", clientId);

        final Map<String, Object> values = facts.resolve(loanId, List.of("idType", "idNo", "idFront", "idBack"), TODAY);
        assertEquals("National ID", values.get("idType"));
        assertEquals("11998877665544", values.get("idNo"));
        assertFalse(values.containsKey("idFront"), "photos stay on the active identifier; Other Info has none");
        assertFalse(values.containsKey("idBack"));
    }

    @Test
    void onlyAnInactiveIdentifierWithNoOtherInfoLeavesIdFieldsOut() {
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Passport')");
        final long passport = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Passport'", Long.class);
        final long loanId = applicant("A-ONLY-INACTIVE");
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        final int inactive = ClientIdentifierStatus.INACTIVE.getValue();
        jdbc.update("INSERT INTO m_client_identifier (client_id, document_type_id, document_key, status, active) VALUES (?, ?, 'P-1', ?, NULL)",
                clientId, passport, inactive);

        final Map<String, Object> values = facts.resolve(loanId, List.of("idType", "idNo"), TODAY);
        assertFalse(values.containsKey("idType"));
        assertFalse(values.containsKey("idNo"));
    }

    @Test
    void missingKycKybEvidenceIsOmittedRatherThanInvented() {
        final long loanId = applicant("A-NO-KYC");
        final Map<String, Object> values = facts.resolve(loanId,
                List.of("idType", "idNo", "idFront", "idBack", "face", "bizDesc", "bizPhoto", "ownerPhoto"), TODAY);
        for (final String missing : List.of("idType", "idNo", "idFront", "idBack", "face", "bizDesc", "bizPhoto", "ownerPhoto")) {
            assertFalse(values.containsKey(missing), missing + " should be omitted when CBS has no source");
        }
    }

    @Test
    void applicationRuleSelectionFieldsFollowCbsSourcesAndDoNotInventImsValues() {
        assertEquals("applicationChannel", CreditDecisionCatalogue.find("channel").getDefaultField());
        assertEquals("customerCategory", CreditDecisionCatalogue.find("custCat").getDefaultField());
        assertEquals("businessStage", CreditDecisionCatalogue.find("bizStage").getDefaultField());
        assertEquals("loanCycle", CreditDecisionCatalogue.find("loanCycle").getDefaultField());
        assertEquals("completedLoanCycles", CreditDecisionCatalogue.find("doneCycles").getDefaultField());
        assertEquals("trancheNumber", CreditDecisionCatalogue.find("tranche").getDefaultField());
        assertEquals("selectedLoanLimit", CreditDecisionCatalogue.find("selLimit").getDefaultField());
        assertEquals("monthlyRepaymentAmount", CreditDecisionCatalogue.find("monthlyRepay").getDefaultField());

        final long loanId = applicant("A-APP");
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        jdbc.update("INSERT INTO m_code_value (code_value) VALUES ('Refugee')");
        final long refugee = jdbc.queryForObject("SELECT id FROM m_code_value WHERE code_value = 'Refugee'", Long.class);
        jdbc.update("INSERT INTO m_client_other_info (client_id, strata_cv_id) VALUES (?, ?)", clientId, refugee);
        jdbc.update("INSERT INTO m_loan_decision (loan_id, is_idea_client) VALUES (?, 1)", loanId);
        jdbc.update("UPDATE m_loan SET loan_counter = 3, generic_loan_counter = 9, approved_principal = 25000, "
                + "fixed_emi_amount = 2100.50 WHERE id = ?", loanId);
        jdbc.update("INSERT INTO m_loan_disbursement_detail (loan_id, expected_disburse_date, disbursedon_date, principal) "
                + "VALUES (?, '2026-01-01', '2026-01-02', 10000), (?, '2026-06-01', NULL, 15000)", loanId, loanId);
        jdbc.update("UPDATE m_loan SET loan_status_id = 200 WHERE id = ?", loanId); // approved: the limit is now a selected limit
        loan("A-APP-OLD", clientId, product, 600, "10000");

        final Map<String, Object> values = facts.resolve(loanId,
                List.of("custCat", "bizStage", "loanCycle", "doneCycles", "tranche", "selLimit", "monthlyRepay", "channel"), TODAY);

        assertEquals("Refugee", values.get("custCat"));
        assertEquals("Idea", values.get("bizStage"));
        assertEquals(3, values.get("loanCycle"));
        assertEquals(1L, values.get("doneCycles"));
        assertEquals(2, values.get("tranche"));
        assertEquals(0, new BigDecimal("25000").compareTo((BigDecimal) values.get("selLimit")));
        assertEquals(0, new BigDecimal("2100.5").compareTo((BigDecimal) values.get("monthlyRepay")));
        assertFalse(values.containsKey("channel"), "application channel stays missing until an IMS/CBS source exists");
    }

    @Test
    void pendingApplicationDerivesCycleStageAndRepaymentWithoutCopyingTheRequestedAmount() {
        // repeat client with two completed loans and a pending application: nothing is disbursed yet, so no loan_counter
        final long loanId = applicant("A-PEND");
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        loan("A-PEND-1", clientId, product, 600, "10000");
        loan("A-PEND-2", clientId, product, 700, "12000");
        // CBS fills approved_principal with the requested amount at submission
        jdbc.update("UPDATE m_loan SET approved_principal = 40000 WHERE id = ?", loanId);
        // no fixed EMI: the schedule's first instalment is the monthly repayment
        jdbc.update("INSERT INTO m_loan_repayment_schedule (loan_id, installment, principal_amount, interest_amount) VALUES "
                + "(?, 0, 0, 0), (?, 1, 3000, 400.50), (?, 2, 3100, 300)", loanId, loanId, loanId);
        // a Running business that started in the past; Due Diligence has not captured the idea flag yet
        jdbc.update("INSERT INTO m_business_detail (client_id, business_creation_date) VALUES (?, '2024-05-20')", clientId);

        final List<String> keys = List.of("bizStage", "loanCycle", "doneCycles", "selLimit", "monthlyRepay");
        final Map<String, Object> values = facts.resolve(loanId, keys, TODAY);
        assertEquals("Running", values.get("bizStage"));
        assertEquals(3, values.get("loanCycle"), "two completed cycles, so this application is cycle 3");
        assertEquals(2L, values.get("doneCycles"));
        assertFalse(values.containsKey("selLimit"), "an unapproved application has no selected limit");
        assertEquals(0, new BigDecimal("3400.5").compareTo((BigDecimal) values.get("monthlyRepay")));

        // a business that has not started yet is an Idea-stage business
        jdbc.update("INSERT INTO m_business_detail (client_id, business_creation_date) VALUES (?, '2099-01-01')", clientId);
        jdbc.update("DELETE FROM m_business_detail WHERE business_creation_date < '2099-01-01'");
        assertEquals("Idea", facts.resolve(loanId, keys, TODAY).get("bizStage"));

        // the Due Diligence flag wins once it has been captured
        jdbc.update("INSERT INTO m_loan_decision (loan_id, is_idea_client) VALUES (?, 0)", loanId);
        assertEquals("Running", facts.resolve(loanId, keys, TODAY).get("bizStage"));

        // first-cycle client without any business record: cycle 1, stage omitted rather than invented
        final long first = applicant("A-FIRST");
        final Map<String, Object> firstValues = facts.resolve(first, keys, TODAY);
        assertEquals(1, firstValues.get("loanCycle"));
        assertEquals(0L, firstValues.get("doneCycles"));
        assertFalse(firstValues.containsKey("bizStage"));
        assertFalse(firstValues.containsKey("monthlyRepay"));
    }

    @Test
    void aRepeatClientsCycleFollowsTheHighestCycleTheyAlreadyHaveActiveLoansIncluded() {
        final long loanId = applicant("A-CYC");
        final Long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        final long done = loan("A-CYC-1", clientId, product, 600, "10000");
        final long active = loan("A-CYC-2", clientId, product, 300, "12000");
        jdbc.update("UPDATE m_loan SET loan_counter = 1 WHERE id = ?", done);
        jdbc.update("UPDATE m_loan SET loan_counter = 2 WHERE id = ?", active);

        // one loan completed, one active in cycle 2: CBS would number this application cycle 3, not completed + 1 = 2
        assertEquals(3, facts.resolve(loanId, List.of("loanCycle"), TODAY).get("loanCycle"));
        assertEquals(1L, facts.resolve(loanId, List.of("doneCycles"), TODAY).get("doneCycles"));
    }

    @Test
    void theMonthlyRepaymentIsTheRegularInstalmentNotTheFirstOne() {
        final long loanId = applicant("A-REG");
        // a smaller first instalment, then the regular one, then a smaller closing instalment
        jdbc.update("INSERT INTO m_loan_repayment_schedule (loan_id, installment, principal_amount, interest_amount) VALUES "
                + "(?, 0, 0, 0), (?, 1, 45000, 5000), (?, 2, 60000, 4000), (?, 3, 60000, 4000), (?, 4, 60000, 4000), "
                + "(?, 5, 20000, 1000)", loanId, loanId, loanId, loanId, loanId, loanId);
        assertEquals(0, new BigDecimal("64000").compareTo((BigDecimal) facts.resolve(loanId, List.of("monthlyRepay"), TODAY).get("monthlyRepay")));

        // a loan that repays every three months has no monthly repayment amount, fixed EMI or not
        jdbc.update("UPDATE m_loan SET repay_every = 3, repayment_period_frequency_enum = 2 WHERE id = ?", loanId);
        assertFalse(facts.resolve(loanId, List.of("monthlyRepay"), TODAY).containsKey("monthlyRepay"));
        jdbc.update("UPDATE m_loan SET fixed_emi_amount = 9000 WHERE id = ?", loanId);
        assertFalse(facts.resolve(loanId, List.of("monthlyRepay"), TODAY).containsKey("monthlyRepay"));

        // every one month is monthly
        jdbc.update("UPDATE m_loan SET repay_every = 1 WHERE id = ?", loanId);
        assertEquals(0, new BigDecimal("9000").compareTo((BigDecimal) facts.resolve(loanId, List.of("monthlyRepay"), TODAY).get("monthlyRepay")));
    }

    @Test
    void cashflowRepaymentUsesTheSameRegularInstalmentAsTheApplicationField() {
        // CGLT-880 D-03: cfRepay must reach the engine; reuse the regular instalment (not fixed EMI only)
        final long loanId = applicant("A-CF");
        jdbc.update("INSERT INTO m_loan_repayment_schedule (loan_id, installment, principal_amount, interest_amount) VALUES (?, 1, 3000, 400)",
                loanId);
        final Map<String, Object> values = facts.resolve(loanId, List.of("monthlyRepay", "cfRepay"), TODAY);
        assertEquals(0, new BigDecimal("3400").compareTo((BigDecimal) values.get("monthlyRepay")));
        assertEquals(0, new BigDecimal("3400").compareTo((BigDecimal) values.get("cfRepay")));
    }

    @Test
    void anOverpaidLoanWithNoClosedOnDateIsPickedByItsLastRepayment() {
        // QA (CGLT-882 D-01): overpaid loans have no closed-on date, so they were never the most recent paid-off loan
        final long clientId = client("C-OVER");
        final long older = loan("L-OLD-PAID", clientId, product, 600, "15000");
        jdbc.update("UPDATE m_loan SET closedon_date = '2024-07-05', expected_maturedon_date = '2024-07-10' WHERE id = ?", older);
        final long overpaid = loan("L-OVERPAID", clientId, product, 700, "18000");
        jdbc.update("UPDATE m_loan SET approved_principal = 18000, expected_maturedon_date = '2026-01-15', closedon_date = NULL WHERE id = ?",
                overpaid);
        jdbc.update("INSERT INTO m_loan_transaction (loan_id, transaction_type_enum, transaction_date, is_reversed) VALUES "
                + "(?, 2, '2025-11-01', 0), (?, 2, '2026-01-09', 0), (?, 2, '2026-02-20', 1)", overpaid, overpaid, overpaid);
        final long current = loan("L-NOW-OVER", clientId, product, 100, "40000");

        final Map<String, Object> values = facts.resolve(current, List.of("prevId", "prevPay", "prevLate", "prevOnTime"), TODAY);
        assertEquals(overpaid, values.get("prevId"), "9 January 2026 is later than the 2024 loan's payoff");
        assertEquals("2026-01-09", values.get("prevPay"), "a reversed repayment is not a payoff");
        assertEquals(0L, values.get("prevLate"));
        assertEquals("Yes", values.get("prevOnTime"));
    }

    @Test
    void aMigratedLoansPayoffIsItsLastRepaymentNotTheClosedOnDateFromTheMigration() {
        // QA (CGLT-882 D-02): loan 397446 shows closed 2 May 2022 but was finished 19 Sep 2022, after its maturity
        final long clientId = client("C-MIG");
        final long migrated = loan("L-MIGRATED", clientId, product, 600, "12000");
        jdbc.update("UPDATE m_loan SET closedon_date = '2022-05-02', expected_maturedon_date = '2022-06-30', "
                + "disbursedon_date = '2021-12-30' WHERE id = ?", migrated);
        jdbc.update("INSERT INTO m_loan_transaction (loan_id, transaction_type_enum, transaction_date, is_reversed) VALUES (?, 2, '2022-09-19', 0)",
                migrated);
        // a loan closed on 1 August 2022 is still earlier than the 19 September payoff of the migrated loan
        final long other = loan("L-OTHER-AUG", clientId, product, 600, "9000");
        jdbc.update("UPDATE m_loan SET closedon_date = '2022-08-01', expected_maturedon_date = '2022-08-01' WHERE id = ?", other);
        final long current = loan("L-NOW-MIG", clientId, product, 100, "40000");

        final Map<String, Object> values = facts.resolve(current, List.of("prevId", "prevPay", "prevLate", "prevOnTime"), TODAY);
        assertEquals(migrated, values.get("prevId"));
        assertEquals("2022-09-19", values.get("prevPay"));
        assertEquals(2L, values.get("prevLate"), "30 June to 19 September is two whole months late");
        assertEquals("No", values.get("prevOnTime"));
    }

    @Test
    void aLoanWithNoRepaymentOnRecordFallsBackToItsClosedOnDate() {
        final long clientId = client("C-FALL");
        final long closed = loan("L-NOREPAY", clientId, product, 600, "9000");
        jdbc.update("UPDATE m_loan SET closedon_date = '2023-03-03', expected_maturedon_date = '2023-04-01' WHERE id = ?", closed);
        final long current = loan("L-NOW-FALL", clientId, product, 100, "40000");

        final Map<String, Object> values = facts.resolve(current, List.of("prevId", "prevPay", "prevOnTime"), TODAY);
        assertEquals(closed, values.get("prevId"));
        assertEquals("2023-03-03", values.get("prevPay"));
        assertEquals("Yes", values.get("prevOnTime"));
    }

    @Test
    void aFirstTimeCustomerHasNoHistoryRatherThanAPerfectOne() {
        final long current = applicant("A-9");
        final Map<String, Object> values = facts.resolve(current, List.of("cycles", "activeInt", "arrears", "prev", "wo", "dpd", "late", "bscore",
                "blist", "ddDone", "ddRes", "purpose", "sector", "benq", "bfraud", "resid", "bizMonths", "prevId", "prevAmt", "prevLate",
                "prevOnTime", "prevMult"), TODAY);

        assertEquals(0L, values.get("cycles"));
        assertEquals(0L, values.get("activeInt"));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) values.get("arrears")));
        assertEquals("NONE", values.get("prev"));
        assertEquals("No", values.get("wo"));
        for (final String missing : List.of("dpd", "late", "bscore", "blist", "ddDone", "ddRes", "purpose", "sector", "benq", "bfraud", "resid",
                "bizMonths", "prevId", "prevAmt", "prevLate", "prevOnTime", "prevMult")) {
            assertFalse(values.containsKey(missing), missing + " should be missing");
        }
    }

    @Test
    void mostRecentPaidOffLoanDetailsPreferLatestClosedOnDateAndExcludeWrittenOff() {
        assertEquals("completedLoanCycles", CreditDecisionCatalogue.find("cycles").getDefaultField());
        assertEquals("activeInternalLoanCount", CreditDecisionCatalogue.find("activeInt").getDefaultField());
        assertEquals("previousLoanId", CreditDecisionCatalogue.find("prevId").getDefaultField());
        assertEquals("previousMonthsLate", CreditDecisionCatalogue.find("prevLate").getDefaultField());
        assertEquals("requestedAmountMultiplier", CreditDecisionCatalogue.find("prevMult").getDefaultField());

        final long clientId = client("C-PAID");
        final long older = loan("L-OLD", clientId, product, 600, "15000");
        jdbc.update("UPDATE m_loan SET approved_principal = 15000, term_frequency = 6, term_period_frequency_enum = 2, currency_code = 'KES', "
                + "disbursedon_date = '2024-01-10', expected_maturedon_date = '2024-07-10', closedon_date = '2024-07-05' WHERE id = ?", older);
        final long recentLate = loan("L-LATE", clientId, product, 600, "25000");
        jdbc.update("UPDATE m_loan SET approved_principal = 25000, term_frequency = 12, term_period_frequency_enum = 2, currency_code = 'UGX', "
                + "disbursedon_date = '2025-01-15', expected_maturedon_date = '2026-01-15', closedon_date = '2026-04-20' WHERE id = ?",
                recentLate);
        final long overpaidEarlier = loan("L-OVER", clientId, product, 700, "18000");
        jdbc.update("UPDATE m_loan SET approved_principal = 18000, closedon_date = '2025-12-01', expected_maturedon_date = '2025-12-01' WHERE id = ?",
                overpaidEarlier);
        final long writtenOff = loan("L-WO", clientId, product, 601, "9000");
        jdbc.update("UPDATE m_loan SET writtenoffon_date = '2026-05-01', closedon_date = '2026-05-01' WHERE id = ?", writtenOff);

        final long current = loan("L-NOW", clientId, product, 100, "40000");
        final Map<String, Object> values = facts.resolve(current, List.of("cycles", "activeInt", "prevId", "prevAmt", "prevTerm", "prevDisb",
                "prevMat", "prevPay", "prevLate", "prevOnTime", "prevCur", "prevMult"), TODAY);

        assertEquals(3L, values.get("cycles")); // older + recentLate + overpaid; written-off is not a completed cycle
        assertEquals(0L, values.get("activeInt"));
        assertEquals(recentLate, values.get("prevId"));
        assertEquals(0, new BigDecimal("25000").compareTo((BigDecimal) values.get("prevAmt")));
        assertEquals(12L, values.get("prevTerm"));
        assertEquals("2025-01-15", values.get("prevDisb"));
        assertEquals("2026-01-15", values.get("prevMat"));
        assertEquals("2026-04-20", values.get("prevPay"));
        assertEquals(3L, values.get("prevLate"));
        assertEquals("No", values.get("prevOnTime"));
        assertEquals("UGX", values.get("prevCur"));
        assertFalse(values.containsKey("prevMult"), "multiplier formula is not confirmed yet");
    }

    @Test
    void termsGivenInDaysWeeksOrYearsAreSentAsMonths() {
        final long current = applicant("A-8");
        final Map<String, Integer[]> cases = Map.of("days", new Integer[] { 90, 0, 3 }, "weeks", new Integer[] { 52, 1, 12 }, "years",
                new Integer[] { 2, 3, 24 }, "months", new Integer[] { 18, 2, 18 });
        for (final Map.Entry<String, Integer[]> c : cases.entrySet()) {
            jdbc.update("UPDATE m_loan SET term_frequency = ?, term_period_frequency_enum = ? WHERE id = ?", c.getValue()[0], c.getValue()[1],
                    current);
            assertEquals((long) c.getValue()[2], facts.resolve(current, List.of("term"), TODAY).get("term"), c.getKey());
        }
    }

    @Test
    void aCleanBureauReportSaysNoFraudAndAnEntityIsTimedFromItsInBusinessSinceDate() {
        final long loanId = applicant("A-5");
        final long clientId = jdbc.queryForObject("SELECT client_id FROM m_loan WHERE id = ?", Long.class, loanId);
        bureau(loanId, "700", 0);
        jdbc.update("UPDATE m_transunion_crb_summary SET fc_all_sectors = 0");
        jdbc.update("INSERT INTO m_client_non_person (client_id, in_business_since) VALUES (?, '2026-05-09')", clientId);
        jdbc.update("INSERT INTO m_address (country_id) VALUES (NULL)");
        jdbc.update("INSERT INTO m_client_address (client_id, address_id, is_active) VALUES (?, 1, 1)", clientId);

        final Map<String, Object> values = facts.resolve(loanId, List.of("bfraud", "benq", "bizMonths", "resid"), TODAY);

        assertEquals("No", values.get("bfraud"));
        assertEquals(6L, values.get("bizMonths"));
        assertFalse(values.containsKey("benq"), "a report without a reference sends none");
        assertFalse(values.containsKey("resid"), "an address that names no country says nothing about residence");
    }

    // ---------------------------------------------------------------- one send at a time, and the request identifier

    private long claimedLoan() {
        final long loanId = readyApplication();
        jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem()), loanId);
        return loanId;
    }

    @Test
    void aSecondSendIsRefusedWhileOneIsUnderWay() {
        final long loanId = claimedLoan();

        assertTrue(service.status(loanId).getBlockers().contains(CreditDecisionLoanData.BLOCKER_SEND_IN_PROGRESS));
        final GeneralPlatformDomainRuleException e = assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));
        assertEquals("error.msg.creditdecision.loan.send.in.progress", e.getGlobalisationMessageCode());
        assertTrue(engine.bodies.isEmpty());
        assertNotNull(jdbc.queryForObject("SELECT send_started_on FROM m_loan_credit_decision WHERE loan_id = ?", java.sql.Timestamp.class,
                loanId), "the send that is under way keeps its claim");
    }

    @Test
    void theClaimIsAtomicSoTwoSendsThatBothPassedTheChecksCannotBothRun() {
        final long loanId = readyApplication();
        // both have passed the checks, one of them claims first: the other finds the claim and is told so
        final int first = jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = NOW() WHERE loan_id = ? "
                + "AND (send_started_on IS NULL OR send_started_on < NOW() - INTERVAL 5 MINUTE)", loanId);
        final int second = jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = NOW() WHERE loan_id = ? "
                + "AND (send_started_on IS NULL OR send_started_on < NOW() - INTERVAL 5 MINUTE)", loanId);
        assertEquals(1, first);
        assertEquals(0, second);
    }

    @Test
    void aClaimLeftByASendThatDiedStopsHoldingAnythingBack() {
        final long loanId = readyApplication();
        jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem().minusHours(1)), loanId);

        assertFalse(service.status(loanId).getBlockers().contains(CreditDecisionLoanData.BLOCKER_SEND_IN_PROGRESS));
        assertEquals(CreditDecisionLoanData.DECIDED, service.send(loanId).getRequestStatus());
    }

    @Test
    void theClaimIsReleasedWhateverBecomesOfTheSend() {
        final long loanId = readyApplication();
        engine.script.add(new IOException("connection refused"));
        service.send(loanId);
        assertNull(jdbc.queryForObject("SELECT send_started_on FROM m_loan_credit_decision WHERE loan_id = ?", java.sql.Timestamp.class,
                loanId));
        service.send(loanId);
        assertNull(jdbc.queryForObject("SELECT send_started_on FROM m_loan_credit_decision WHERE loan_id = ?", java.sql.Timestamp.class,
                loanId));

        // a send that is held back for missing details releases it too
        final long held = applicant("A-2"); // no bureau report, which the profile needs
        service.setRequired(held, true);
        service.verify(held, null);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(held));
        assertNull(jdbc.queryForObject("SELECT send_started_on FROM m_loan_credit_decision WHERE loan_id = ?", java.sql.Timestamp.class, held));
    }

    @Test
    void aSendThatIsRunningIsNotJoinedByAnother() throws Exception {
        final long loanId = readyApplication();
        final java.util.concurrent.CountDownLatch inEngine = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final CreditDecisionLoanService slow = new CreditDecisionLoanService(jdbc, context, profiles, facts,
                (url, body, timeout, token) -> {
                    inEngine.countDown();
                    try {
                        release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return reply(complete("{\"recommendation\":\"AUTO_APPROVE\"}", body));
                }, published::add, CreditDecisionCircuitBreaker.disabled(), CreditDecisionBackoff.none(), killSwitch, transactions);

        final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            final java.util.concurrent.Future<LoanDecisionData> running = pool.submit(() -> slow.send(loanId));
            assertTrue(inEngine.await(20, java.util.concurrent.TimeUnit.SECONDS));

            assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(loanId));
            assertTrue(engine.bodies.isEmpty(), "the second send never reached the engine");

            release.countDown();
            assertEquals(CreditDecisionLoanData.DECIDED, running.get(20, java.util.concurrent.TimeUnit.SECONDS).getRequestStatus());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void theRequestIdentifierIsKeptAndSharedWithTheLog() {
        final long loanId = readyApplication();
        final LoanDecisionData sent = service.send(loanId);

        assertNotNull(sent.getRequestId());
        assertTrue(sent.getRequestId().startsWith("req_"));
        assertTrue(sent.getRequestJson().contains("\"requestId\":\"" + sent.getRequestId() + "\""));
        assertEquals(sent.getRequestId(), jdbc.queryForObject("SELECT request_id FROM m_credit_decision_log", String.class));
    }

    @Test
    void aFailedSendIsAskedAgainWithTheSameIdentifierWhileNothingInItHasChanged() {
        final long loanId = readyApplication();
        engine.script.add(new IOException("connection refused"));
        final String first = service.send(loanId).getRequestId();
        service.send(loanId); // answered, the engine's default reply is usable

        assertEquals(2, engine.bodies.size());
        assertTrue(engine.bodies.get(1).contains(first), "the retry carries the identifier of the request that failed");
        assertEquals(first, service.status(loanId).getRequestId());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM m_credit_decision_log WHERE request_id = ?", Integer.class, first));
    }

    @Test
    void aRequestWhoseContentChangedGetsANewIdentifier() {
        final long loanId = readyApplication();
        engine.script.add(new IOException("connection refused"));
        final String first = service.send(loanId).getRequestId();
        jdbc.update("UPDATE m_loan SET principal_amount_proposed = 55000 WHERE id = ?", loanId);

        final String second = service.send(loanId).getRequestId();

        assertFalse(first.equals(second), "different details are a different request");
    }

    @Test
    void askingAgainAfterAnOutcomeIsANewRequest() {
        final long loanId = readyApplication();
        engine.script.add(reply("{\"recommendation\":\"IC_REVIEW_REQUIRED\"}"));
        final String first = service.send(loanId).getRequestId();
        final String second = service.send(loanId).getRequestId();

        assertFalse(first.equals(second));
    }

    // ---------------------------------------------------------------- failed scoring: retries, queue and alert

    private List<CreditDecisionScoringFailed> alerts() {
        final List<CreditDecisionScoringFailed> out = new ArrayList<>();
        for (final Object event : published) {
            if (event instanceof CreditDecisionScoringFailed) {
                out.add((CreditDecisionScoringFailed) event);
            }
        }
        return out;
    }

    private void fail(final long loanId) {
        engine.script.add(new IOException("connection refused"));
        service.send(loanId);
    }

    @Test
    void theFirstFailureIsRetriedLaterAndNobodyIsAlertedYet() {
        final long loanId = readyApplication();
        final java.time.LocalDateTime before = org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem();

        fail(loanId);

        final LoanDecisionData status = service.status(loanId);
        assertEquals(1, status.getFailureCount());
        final java.time.LocalDateTime next = java.time.LocalDateTime.parse(status.getNextRetryOn());
        assertTrue(next.isAfter(before.plusMinutes(4)) && next.isBefore(before.plusMinutes(6)), "the first retry is in 5 minutes: " + next);
        assertNull(status.getAlertedOn());
        assertTrue(alerts().isEmpty());
    }

    @Test
    void theRetriesBackOffAndTheCreditTeamIsAlertedWhenTheyRunOut() {
        final long loanId = readyApplication();
        final int[] expectedMinutes = { 5, 15, 60, 240 };
        for (int failure = 1; failure <= 4; failure++) {
            fail(loanId);
            final java.sql.Timestamp attempted = jdbc.queryForObject("SELECT last_attempt_on FROM m_loan_credit_decision WHERE loan_id = ?",
                    java.sql.Timestamp.class, loanId);
            final java.sql.Timestamp next = jdbc.queryForObject("SELECT next_retry_on FROM m_loan_credit_decision WHERE loan_id = ?",
                    java.sql.Timestamp.class, loanId);
            assertEquals(expectedMinutes[failure - 1], java.time.Duration.between(attempted.toLocalDateTime(), next.toLocalDateTime()).toMinutes());
            assertTrue(alerts().isEmpty(), "no alert while there are retries left");
        }

        fail(loanId);

        final LoanDecisionData status = service.status(loanId);
        assertEquals(5, status.getFailureCount());
        assertNull(status.getNextRetryOn(), "nothing more is tried by itself");
        assertNotNull(status.getAlertedOn());
        assertEquals(1, alerts().size());
        assertEquals(loanId, (long) alerts().get(0).getLoanId());
        assertEquals("A-1", alerts().get(0).getApplicationRef());
        assertEquals(5, alerts().get(0).getFailures());
        assertTrue(alerts().get(0).isRetriesExhausted());
        assertTrue(alerts().get(0).getMessage().contains("could not be reached"));

        // a person can still send it, and the failures stay counted until it succeeds
        fail(loanId);
        assertEquals(6, service.status(loanId).getFailureCount());
        assertEquals(CreditDecisionLoanData.DECIDED, service.send(loanId).getRequestStatus());
        final LoanDecisionData decided = service.status(loanId);
        assertEquals(0, decided.getFailureCount());
        assertNull(decided.getNextRetryOn());
        assertNull(decided.getAlertedOn());
    }

    @Test
    void whenTheConnectionSaysAlertTheTeamIsToldAtOnceAndNothingIsRetried() {
        final long loanId = readyApplication();
        jdbc.update("UPDATE m_credit_decision_connection SET on_no_reply = 'ALERT' WHERE id = 1");

        fail(loanId);

        assertNull(service.status(loanId).getNextRetryOn());
        assertEquals(1, alerts().size());
        assertFalse(alerts().get(0).isRetriesExhausted());
        assertEquals(0, service.retryDue());
    }

    @Test
    void nextRetryFollowsTheBackOffAndEndsWithIt() {
        final java.sql.Timestamp from = java.sql.Timestamp.valueOf("2026-11-09 10:00:00");
        assertNull(CreditDecisionLoanService.nextRetry(from, 0));
        assertEquals(java.sql.Timestamp.valueOf("2026-11-09 10:05:00"), CreditDecisionLoanService.nextRetry(from, 1));
        assertEquals(java.sql.Timestamp.valueOf("2026-11-09 14:00:00"), CreditDecisionLoanService.nextRetry(from, 4));
        assertNull(CreditDecisionLoanService.nextRetry(from, 5));
    }

    @Test
    void theJobSendsOnlyWhatIsDueAndTheReplyClearsTheFailure() {
        final long loanId = readyApplication();
        fail(loanId);
        assertEquals(0, service.retryDue(), "the retry is not due yet");
        assertEquals(1, engine.bodies.size());

        jdbc.update("UPDATE m_loan_credit_decision SET next_retry_on = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem().minusMinutes(1)), loanId);
        assertEquals(1, service.retryDue());

        assertEquals(2, engine.bodies.size());
        final LoanDecisionData status = service.status(loanId);
        assertEquals(CreditDecisionLoanData.DECIDED, status.getRequestStatus());
        assertEquals(0, status.getFailureCount());
        assertEquals(0, service.retryDue(), "an application with an outcome is not picked up again");
    }

    @Test
    void theJobStopsAskingForAnApplicationThatCanNoLongerBeScored() {
        final long loanId = readyApplication();
        fail(loanId);
        jdbc.update("UPDATE m_loan_credit_decision SET next_retry_on = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem().minusMinutes(1)), loanId);
        jdbc.update("UPDATE m_loan SET loan_status_id = 200 WHERE id = ?", loanId); // approved meanwhile

        assertEquals(0, service.retryDue());

        assertNull(service.status(loanId).getNextRetryOn());
        assertTrue(service.history(loanId).get(0).getDetail().startsWith("Automatic retry stopped"));
        assertEquals(1, engine.bodies.size());
    }

    @Test
    void theJobLeavesAnApplicationAloneWhileASendIsUnderWay() {
        final long loanId = readyApplication();
        fail(loanId);
        jdbc.update("UPDATE m_loan_credit_decision SET next_retry_on = ?, send_started_on = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem().minusMinutes(1)),
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem()), loanId);

        assertEquals(0, service.retryDue());

        assertNotNull(service.status(loanId).getNextRetryOn(), "it is tried again at the next turn");
    }

    @Test
    void theExceptionQueueListsWhatNeedsSomebodyOldestFirst() {
        profile("LIVE", "amount", "bscore");
        connectEngine();

        // failed
        final long failed = applicant("A-1");
        bureau(failed, "688", 0);
        service.setRequired(failed, true);
        service.verify(failed, null);
        fail(failed);
        // held, for the bureau score it has not got
        final long held = applicant("A-2");
        service.setRequired(held, true);
        service.verify(held, null);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.send(held));
        // a send that began and never finished
        final long stuck = applicant("A-3");
        bureau(stuck, "688", 0);
        service.setRequired(stuck, true);
        service.verify(stuck, null);
        jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = ? WHERE loan_id = ?",
                java.sql.Timestamp.valueOf(org.apache.fineract.infrastructure.core.service.DateUtils.getLocalDateTimeOfSystem().minusHours(2)), stuck);
        // fine: decided, and not flagged
        final long decided = applicant("A-4");
        bureau(decided, "688", 0);
        service.setRequired(decided, true);
        service.verify(decided, null);
        service.send(decided);
        applicant("A-5");

        final List<CreditDecisionLoanData.ExceptionData> queue = service.exceptions();

        assertEquals(3, queue.size());
        final Map<Long, CreditDecisionLoanData.ExceptionData> byLoan = new java.util.HashMap<>();
        queue.forEach(x -> byLoan.put(x.getLoanId(), x));
        assertEquals(CreditDecisionLoanData.EXCEPTION_FAILED, byLoan.get(failed).getKind());
        assertEquals(1, byLoan.get(failed).getFailureCount());
        assertNotNull(byLoan.get(failed).getNextRetryOn());
        assertNotNull(byLoan.get(failed).getRequestId());
        assertTrue(byLoan.get(failed).getMessage().contains("could not be reached"));
        assertEquals("A-1", byLoan.get(failed).getApplicationRef());
        assertEquals("C-A-1", byLoan.get(failed).getCustomerRef());
        assertEquals(CreditDecisionLoanData.EXCEPTION_HELD, byLoan.get(held).getKind());
        assertTrue(byLoan.get(held).getMessage().contains("Bureau score"), byLoan.get(held).getMessage());
        assertEquals(CreditDecisionLoanData.EXCEPTION_STUCK, byLoan.get(stuck).getKind());
        assertEquals(stuck, queue.get(0).getLoanId(), "the send that began two hours ago is the oldest");

        // one that is approved meanwhile leaves the queue, and so does one whose details were completed and sent
        jdbc.update("UPDATE m_loan SET loan_status_id = 200 WHERE id = ?", failed);
        bureau(held, "640", 0);
        service.send(held);
        jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = NULL WHERE loan_id = ?", stuck);
        assertEquals(0, service.exceptions().size());
    }

    @Test
    void reopeningTheVerificationClearsWhatWasKeptAboutTheFailures() {
        final long loanId = readyApplication();
        fail(loanId);
        service.unverify(loanId);

        final LoanDecisionData status = service.status(loanId);
        assertEquals(0, status.getFailureCount());
        assertNull(status.getNextRetryOn());
        assertNull(status.getRequestId());
        assertTrue(service.exceptions().isEmpty());
    }

    @Test
    void theRetryJobIsScheduledEveryFiveMinutes() {
        assertEquals("0 */5 * * * ?", jdbc.queryForObject("SELECT cron_expression FROM job WHERE name = 'Retry Failed Credit Decisions'",
                String.class));
        assertEquals(1, jdbc.queryForObject("SELECT is_active FROM job WHERE name = 'Retry Failed Credit Decisions'", Integer.class));
    }

    // ---------------------------------------------------------------- the alert

    @Test
    void theAlertGoesToEveryEnabledUserWhoCanSendARequest() {
        jdbc.update("INSERT INTO m_permission (code) VALUES ('ALL_FUNCTIONS'), ('READ_LOAN')");
        final long all = jdbc.queryForObject("SELECT id FROM m_permission WHERE code = 'ALL_FUNCTIONS'", Long.class);
        final long send = jdbc.queryForObject("SELECT id FROM m_permission WHERE code = 'SEND_CREDITDECISIONLOAN'", Long.class);
        final long read = jdbc.queryForObject("SELECT id FROM m_permission WHERE code = 'READ_LOAN'", Long.class);
        jdbc.update("INSERT INTO m_role (name) VALUES ('Admin'), ('Credit'), ('Reader')");
        final long admin = jdbc.queryForObject("SELECT id FROM m_role WHERE name = 'Admin'", Long.class);
        final long credit = jdbc.queryForObject("SELECT id FROM m_role WHERE name = 'Credit'", Long.class);
        final long reader = jdbc.queryForObject("SELECT id FROM m_role WHERE name = 'Reader'", Long.class);
        jdbc.update("INSERT INTO m_role_permission (role_id, permission_id) VALUES (?, ?), (?, ?), (?, ?)", admin, all, credit, send, reader, read);
        jdbc.update("INSERT INTO m_appuser (username, is_deleted, enabled) VALUES ('admin', 0, 1), ('analyst', 0, 1), ('reader', 0, 1), "
                + "('gone', 1, 1), ('off', 0, 0)");
        final Map<String, Long> users = new java.util.HashMap<>();
        for (final String name : List.of("admin", "analyst", "reader", "gone", "off")) {
            users.put(name, jdbc.queryForObject("SELECT id FROM m_appuser WHERE username = ?", Long.class, name));
        }
        jdbc.update("INSERT INTO m_appuser_role (appuser_id, role_id) VALUES (?, ?), (?, ?), (?, ?), (?, ?), (?, ?)", users.get("admin"), admin,
                users.get("analyst"), credit, users.get("reader"), reader, users.get("gone"), credit, users.get("off"), credit);
        final org.apache.fineract.notification.service.NotificationWritePlatformService notifications = mock(
                org.apache.fineract.notification.service.NotificationWritePlatformService.class);
        final CreditDecisionAlertListener listener = new CreditDecisionAlertListener(jdbc, notifications);

        listener.onScoringFailed(new CreditDecisionScoringFailed(77L, "A-77", "The decision engine could not be reached", 5, true));

        org.mockito.Mockito.verify(notifications).notify(org.mockito.ArgumentMatchers.eq(List.of(users.get("admin"), users.get("analyst"))),
                org.mockito.ArgumentMatchers.eq("CREDIT_DECISION"), org.mockito.ArgumentMatchers.eq(77L),
                org.mockito.ArgumentMatchers.eq("SCORING_FAILED"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.contains("A-77 after 5 attempts and will not be retried automatically"),
                org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void anAlertThatCannotBeDeliveredNeverBreaksTheSend() {
        final org.apache.fineract.notification.service.NotificationWritePlatformService notifications = mock(
                org.apache.fineract.notification.service.NotificationWritePlatformService.class);
        final CreditDecisionAlertListener listener = new CreditDecisionAlertListener(jdbc, notifications);

        // nobody holds the permission: only logged
        listener.onScoringFailed(new CreditDecisionScoringFailed(1L, "A-1", "x", 1, false));
        org.mockito.Mockito.verifyNoInteractions(notifications);

        // the notification service fails: swallowed
        jdbc.update("INSERT INTO m_permission (code) VALUES ('ALL_FUNCTIONS')");
        jdbc.update("INSERT INTO m_role (name) VALUES ('Admin2')");
        jdbc.update("INSERT INTO m_role_permission (role_id, permission_id) SELECT r.id, p.id FROM m_role r, m_permission p "
                + "WHERE r.name = 'Admin2' AND p.code = 'ALL_FUNCTIONS'");
        jdbc.update("INSERT INTO m_appuser (username) VALUES ('boss')");
        jdbc.update("INSERT INTO m_appuser_role (appuser_id, role_id) SELECT u.id, r.id FROM m_appuser u, m_role r "
                + "WHERE u.username = 'boss' AND r.name = 'Admin2'");
        when(notifications.notify(org.mockito.ArgumentMatchers.<java.util.Collection<Long>>any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyBoolean())).thenThrow(new IllegalStateException("down"));
        listener.onScoringFailed(new CreditDecisionScoringFailed(1L, "A-1", "x", 1, false));
    }
}
