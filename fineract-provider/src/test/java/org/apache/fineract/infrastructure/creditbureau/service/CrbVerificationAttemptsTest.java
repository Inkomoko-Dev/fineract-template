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
package org.apache.fineract.infrastructure.creditbureau.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.service.TransUnionCrbConsumerVerificationReadPlatformServiceImpl;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class CrbVerificationAttemptsTest {

    private JdbcTemplate jdbc;
    private CrbVerificationAttempts attempts;
    private DataSourceTransactionManager manager;
    private TransactionTemplate commandTransaction;
    private TransactionTemplate independentRead;
    private Loan loan;
    private JsonCommand command;

    @BeforeEach
    void setUp() throws Exception {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", "");
        try (Connection connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            var changes = new FileSystemResourceAccessor(new File("src/main/resources/db/changelog/tenant/custom-changelog"));
            new Liquibase("CGLT-862_crb_verification_attempt.xml", changes, database).update("");
        }
        jdbc = new JdbcTemplate(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        commandTransaction = new TransactionTemplate(manager);
        independentRead = new TransactionTemplate(manager);
        independentRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var context = mock(PlatformSecurityContext.class);
        var user = mock(AppUser.class);
        when(user.getId()).thenReturn(4L);
        when(context.authenticatedUser()).thenReturn(user);
        attempts = new CrbVerificationAttempts(jdbc, manager, context, 60);
        loan = mock(Loan.class);
        when(loan.getId()).thenReturn(1L);
        when(loan.getClientId()).thenReturn(2L);
        when(loan.getOfficeId()).thenReturn(3L);
        command = JsonCommand.fromExistingCommand(5L, "{}", null, null, "LOAN", 1L, null, null, null, null, null);
    }

    @Test
    void pendingIsVisibleOutsideTheCommandAndSuccessAppearsOnlyAfterCommit() {
        String attemptId = commandTransaction.execute(transaction -> {
            String id = attempts.start(loan, CrbRequestType.TRANSUNION_RWANDA, command);
            assertEquals("PENDING", independentRead.execute(read -> latestStatus()));
            attempts.complete(id, 6L);
            assertEquals("PENDING", independentRead.execute(read -> latestStatus()));
            return id;
        });
        assertEquals("SUCCEEDED", latestStatus());
        assertEquals(6L, jdbc.queryForObject("SELECT report_id FROM m_crb_verification_attempt WHERE id = ?", Long.class, attemptId));
        assertTrue(attempts.latest(1L, 20L, 3L, true).isEmpty());
        assertTrue(attempts.latest(10L, 2L, 3L, true).isEmpty());
        assertTrue(attempts.latest(1L, 2L, 30L, true).isEmpty());
        assertTrue(attempts.latest(1L, 2L, 3L, false).isEmpty());
    }

    @Test
    void aRolledBackAttemptLeavesThePreviousReportReferenceIntact() {
        commandTransaction.executeWithoutResult(transaction -> attempts.recordReuse(loan, command, 6L));
        commandTransaction.executeWithoutResult(transaction -> {
            String id = attempts.start(loan, CrbRequestType.TRANSUNION_RWANDA, command);
            attempts.complete(id, 7L);
            transaction.setRollbackOnly();
        });
        assertEquals("FAILED", latestStatus());
        assertEquals(6L, jdbc.queryForObject("SELECT report_id FROM m_crb_verification_attempt WHERE status = 'SUCCEEDED'", Long.class));
    }

    @Test
    void expiredPendingAttemptReadsAsTimedOutWithoutWritingDuringRetrieval() {
        commandTransaction.executeWithoutResult(transaction -> {
            String id = attempts.start(loan, CrbRequestType.TRANSUNION_RWANDA, command);
            independentRead.executeWithoutResult(read -> jdbc.update(
                    "UPDATE m_crb_verification_attempt SET deadline_on_utc = ? WHERE id = ?",
                    LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1), id));
            assertEquals("TIMED_OUT", independentRead.execute(read -> latestStatus()));
            assertEquals("PENDING", independentRead.execute(read -> jdbc.queryForObject(
                    "SELECT status FROM m_crb_verification_attempt WHERE id = ?", String.class, id)));
        });
        assertEquals("TIMED_OUT", latestStatus());
    }

    @Test
    void historicalReportsRequireTheSameApplicationOrAnExplicitReuseReference() {
        jdbc.execute("CREATE TABLE m_client (id BIGINT PRIMARY KEY, office_id BIGINT, legal_form_enum INTEGER)");
        jdbc.execute("CREATE TABLE m_loan (id BIGINT PRIMARY KEY, client_id BIGINT, office_id BIGINT, currency_code VARCHAR(3))");
        jdbc.execute("""
                CREATE TABLE m_transunion_crb_header (id BIGINT PRIMARY KEY, loan_id BIGINT, client_id BIGINT, crb_name VARCHAR(64),
                    pdf_id VARCHAR(30), product_display_name VARCHAR(64), report_date VARCHAR(30), report_type VARCHAR(30),
                    request_no VARCHAR(30), requester VARCHAR(40), created_on_utc TIMESTAMP)
                """);
        jdbc.execute("""
                CREATE TABLE m_transunion_crb_corporate_profile (header_id BIGINT, crn VARCHAR(30), company_reg_no VARCHAR(30),
                    company_name VARCHAR(60), company_reg_date VARCHAR(30))
                """);
        jdbc.execute("""
                CREATE TABLE m_transunion_crb_personal_profile (header_id BIGINT, crn VARCHAR(30), date_of_birth VARCHAR(30),
                    full_name VARCHAR(60), gender VARCHAR(12), health_insurance_no VARCHAR(30), marital_status VARCHAR(30),
                    national_id VARCHAR(30), other_names VARCHAR(60), salutation VARCHAR(20), surname VARCHAR(60))
                """);
        jdbc.execute("""
                CREATE TABLE m_transunion_crb_score_output (header_id BIGINT, grade VARCHAR(20), positive_score VARCHAR(20),
                    possibility VARCHAR(20), reason_code_aarc1 VARCHAR(20), reason_code_aarc2 VARCHAR(20),
                    reason_code_aarc3 VARCHAR(20), reason_code_aarc4 VARCHAR(20))
                """);
        jdbc.update("INSERT INTO m_client VALUES (2, 3, 1), (8, 3, 1)");
        jdbc.update("INSERT INTO m_loan VALUES (1, 2, 3, 'RWF'), (9, 2, 3, 'RWF'), (12, 2, 4, 'RWF')");
        jdbc.update("""
                INSERT INTO m_transunion_crb_header (id, loan_id, client_id, crb_name, request_no, created_on_utc)
                VALUES (6, 9, 2, 'TransUnion', 'TU-6', '2026-02-03 04:05:06'),
                    (7, 9, 8, 'TransUnion', 'Wrong client', '2026-02-04 04:05:06'),
                    (8, 12, 2, 'TransUnion', 'Wrong entity', '2026-02-04 04:05:06')
                """);
        jdbc.update("INSERT INTO m_transunion_crb_score_output (header_id, positive_score) VALUES (6, '0')");
        var reports = new TransUnionCrbConsumerVerificationReadPlatformServiceImpl(jdbc);

        var historical = reports.fetchSavedReport(9L, 2L, 3L);
        assertEquals("TU-6", historical.getRequestNo());
        assertEquals("0", historical.getPositiveScore());
        assertEquals("2026-02-03T04:05:06Z", historical.getCreatedOnUtc());
        assertNull(reports.fetchSavedReport(1L, 2L, 3L));
        commandTransaction.executeWithoutResult(transaction -> attempts.recordReuse(loan, command, 6L));
        assertEquals(historical, reports.fetchSavedReport(1L, 2L, 3L));
        assertNull(reports.fetchSavedReport(1L, 2L, 4L));
        assertNull(reports.fetchSavedReport(1L, 8L, 3L));
    }

    @Test
    void concurrentVerificationUsesTheGuardAndReadRequestsNeverCallTheProvider() throws Exception {
        jdbc.execute("""
                CREATE TABLE m_crb_request_guard (request_type VARCHAR(50), loan_id BIGINT, last_report_id BIGINT,
                    last_completed_on_utc TIMESTAMP, PRIMARY KEY (request_type, loan_id))
                """);
        var guard = new CrbDuplicateRequestGuard(jdbc, manager, new MockEnvironment());
        var providerCalls = new AtomicInteger();
        var pending = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        var type = CrbRequestType.TRANSUNION_RWANDA;
        try {
            var first = pool.submit(() -> commandTransaction.execute(transaction -> guard.acquire(type, 1L).orElseGet(() -> {
                var id = attempts.start(loan, type, command);
                providerCalls.incrementAndGet();
                pending.countDown();
                try {
                    assertTrue(finish.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                attempts.complete(id, 6L);
                guard.complete(type, 1L, 6L);
                return 6L;
            })));
            assertTrue(pending.await(10, TimeUnit.SECONDS));
            assertEquals("PENDING", latestStatus());
            assertEquals("PENDING", latestStatus());
            var duplicate = pool.submit(() -> commandTransaction.execute(transaction -> guard.acquire(type, 1L).orElseGet(() -> {
                providerCalls.incrementAndGet();
                return 7L;
            })));
            finish.countDown();
            assertEquals(6L, first.get(10, TimeUnit.SECONDS));
            assertEquals(6L, duplicate.get(10, TimeUnit.SECONDS));
            assertEquals("SUCCEEDED", latestStatus());
            assertEquals(1, providerCalls.get());
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
    }

    private String latestStatus() {
        return attempts.latest(1L, 2L, 3L, true).get(0).status();
    }
}
