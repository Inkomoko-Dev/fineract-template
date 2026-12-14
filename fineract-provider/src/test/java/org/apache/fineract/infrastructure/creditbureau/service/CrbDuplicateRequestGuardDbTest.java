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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "CRB_GUARD_TEST_JDBC_URL", matches = ".+")
class CrbDuplicateRequestGuardDbTest {

    private static final long BUREAU_LATENCY_MS = 1500;

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private TransactionTemplate commandTransaction;
    private MockEnvironment env;
    private CrbDuplicateRequestGuard guard;
    private AtomicInteger bureauCalls;
    private ExecutorService pool;

    @BeforeEach
    void freshSchema() throws Exception {
        dataSource = new DriverManagerDataSource(System.getenv("CRB_GUARD_TEST_JDBC_URL"),
                System.getenv().getOrDefault("CRB_GUARD_TEST_JDBC_USER", "root"),
                System.getenv().getOrDefault("CRB_GUARD_TEST_JDBC_PASSWORD", ""));
        jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        commandTransaction = new TransactionTemplate(transactionManager);
        commandTransaction.executeWithoutResult(status -> {
            jdbc.execute("SET FOREIGN_KEY_CHECKS = 0");
            try {
                for (String table : jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()",
                        String.class)) {
                    jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
                }
            } finally {
                jdbc.execute("SET FOREIGN_KEY_CHECKS = 1");
            }
        });
        jdbc.execute("CREATE TABLE m_loan (id BIGINT AUTO_INCREMENT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE crb_bureau_report (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT NOT NULL)");
        jdbc.update("INSERT INTO m_loan (id) VALUES (1), (2)");

        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            FileSystemResourceAccessor files = new FileSystemResourceAccessor(
                    new File("src/main/resources/db/changelog/tenant/custom-changelog"));
            new Liquibase("CGLT-647_crb_request_guard.xml", files, database).update("");
            new Liquibase("CGLT-862_crb_verification_attempt.xml", files, database).update("");
        }

        env = new MockEnvironment();
        guard = new CrbDuplicateRequestGuard(jdbc, transactionManager, env);
        bureauCalls = new AtomicInteger();
        pool = Executors.newFixedThreadPool(8);
    }

    @AfterEach
    void shutdown() {
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    @Test
    void loadsTheLatestVerificationAttemptOnMariaDb() throws Exception {
        jdbc.update("""
                INSERT INTO m_crb_verification_attempt
                    (id, loan_id, client_id, office_id, request_type, user_id, status, started_on_utc, deadline_on_utc)
                VALUES ('earlier', 1, 2, 3, 'TRANSUNION_RWANDA', 1, 'FAILED', '2026-01-01 00:00:00', '2026-01-01 00:01:00'),
                       ('latest', 1, 2, 3, 'TRANSUNION_RWANDA', 1, 'SUCCEEDED', '2026-01-01 00:02:00', '2026-01-01 00:03:00')
                """);
        var attempts = new CrbVerificationAttempts(jdbc, commandTransaction.getTransactionManager(), mock(PlatformSecurityContext.class),
                60L);
        assertEquals(List.of(new CrbVerificationAttempts.AttemptStatus("latest", CrbRequestType.TRANSUNION_RWANDA, "SUCCEEDED")),
                attempts.latest(1L, 2L, 3L, true));
    }

    @Test
    void completesAnAttemptCreatedAfterTheMariaDbReportSnapshot() throws Exception {
        var loan = mock(Loan.class);
        when(loan.getId()).thenReturn(1L);
        when(loan.getClientId()).thenReturn(2L);
        when(loan.getOfficeId()).thenReturn(3L);
        var user = mock(AppUser.class);
        when(user.getId()).thenReturn(1L);
        var context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);
        var attempts = new CrbVerificationAttempts(jdbc, commandTransaction.getTransactionManager(), context, 60L);
        var command = JsonCommand.fromExistingCommand(5L, "{}", null, null, "LOAN", 1L, null, null, null, null, null);

        var attemptId = commandTransaction.execute(status -> {
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM m_crb_verification_attempt", Integer.class));
            var id = attempts.start(loan, CrbRequestType.TRANSUNION_RWANDA, command);
            jdbc.update("INSERT INTO crb_bureau_report (id, loan_id) VALUES (7, 1)");
            attempts.complete(id, 7L);
            return id;
        });

        assertEquals(List.of(new CrbVerificationAttempts.AttemptStatus(attemptId, CrbRequestType.TRANSUNION_RWANDA, "SUCCEEDED")),
                attempts.latest(1L, 2L, 3L, true));
        assertEquals(7L, jdbc.queryForObject("SELECT report_id FROM m_crb_verification_attempt WHERE id = ?", Long.class, attemptId));
    }

    private Long verify(CrbRequestType type, long loanId) {
        return CrbDuplicateRequestGuard.retryOnStaleSnapshot(() -> commandTransaction.execute(status -> {
            jdbc.queryForObject("SELECT COUNT(*) FROM crb_bureau_report", Integer.class);
            return guard.acquire(type, loanId).orElseGet(() -> callBureau(type, loanId));
        }));
    }

    private Long callBureau(CrbRequestType type, long loanId) {
        bureauCalls.incrementAndGet();
        sleep(BUREAU_LATENCY_MS);
        jdbc.update("INSERT INTO crb_bureau_report (loan_id) VALUES (?)", loanId);
        Long reportId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        guard.complete(type, loanId, reportId);
        return reportId;
    }

    private List<Long> clickAtOnce(int clicks, CrbRequestType type, long loanId) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> results = new ArrayList<>();
        for (int i = 0; i < clicks; i++) {
            Callable<Long> click = () -> {
                start.await();
                return verify(type, loanId);
            };
            results.add(pool.submit(click));
        }
        start.countDown();
        List<Long> reportIds = new ArrayList<>();
        for (Future<Long> result : results) {
            reportIds.add(result.get(60, TimeUnit.SECONDS));
        }
        return reportIds;
    }

    @Test
    void simultaneousClicksOnTheSameLoanMakeOneBureauCall() throws Exception {
        List<Long> reportIds = clickAtOnce(5, CrbRequestType.TRANSUNION_RWANDA, 1L);

        assertEquals(1, bureauCalls.get());
        assertEquals(1, new HashSet<>(reportIds).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crb_bureau_report", Integer.class));
    }

    @Test
    void everyMetropolReportIsGuarded() throws Exception {
        for (CrbRequestType type : List.of(CrbRequestType.METROPOL_IDENTITY, CrbRequestType.METROPOL_CREDIT_INFO_ENHANCED,
                CrbRequestType.METROPOL_REPORT_JSON)) {
            clickAtOnce(3, type, 1L);
        }

        assertEquals(3, bureauCalls.get());
    }

    @Test
    void aClickAfterTheWindowCallsTheBureauAgain() {
        env.setProperty(CrbDuplicateRequestGuard.WINDOW_SECONDS_PROPERTY, "1");

        Long first = verify(CrbRequestType.METROPOL_REPORT_JSON, 1L);
        sleep(2500);
        Long second = verify(CrbRequestType.METROPOL_REPORT_JSON, 1L);

        assertEquals(2, bureauCalls.get());
        assertNotEquals(first, second);
    }

    @Test
    void aClickWithinTheWindowReusesTheReport() {
        Long first = verify(CrbRequestType.METROPOL_IDENTITY, 1L);
        Long second = verify(CrbRequestType.METROPOL_IDENTITY, 1L);

        assertEquals(1, bureauCalls.get());
        assertEquals(first, second);
    }

    @Test
    void failedBureauCallSuppressesAnOverlappingSubmissionUntilTheWindowExpires() throws Exception {
        var type = CrbRequestType.TRANSUNION_RWANDA;
        var loan = mock(Loan.class);
        when(loan.getId()).thenReturn(1L);
        when(loan.getClientId()).thenReturn(2L);
        when(loan.getOfficeId()).thenReturn(3L);
        var user = mock(AppUser.class);
        when(user.getId()).thenReturn(1L);
        var context = mock(PlatformSecurityContext.class);
        when(context.authenticatedUser()).thenReturn(user);
        var attempts = new CrbVerificationAttempts(jdbc, commandTransaction.getTransactionManager(), context, 60L);
        var command = JsonCommand.fromExistingCommand(5L, "{}", null, null, "LOAN", 1L, null, null, null, null, null);
        var called = new CountDownLatch(1);
        var fail = new CountDownLatch(1);

        var first = pool.submit(() -> assertThrows(IllegalStateException.class,
                () -> CrbDuplicateRequestGuard.retryOnStaleSnapshot(() -> commandTransaction.execute(status -> {
                    jdbc.queryForObject("SELECT COUNT(*) FROM crb_bureau_report", Integer.class);
                    guard.acquire(type, 1L);
                    attempts.start(loan, type, command);
                    bureauCalls.incrementAndGet();
                    called.countDown();
                    await(fail);
                    throw new IllegalStateException("bureau unavailable");
                }))));
        try {
            assertTrue(called.await(10, TimeUnit.SECONDS));
            var duplicate = pool.submit(() -> assertThrows(GeneralPlatformDomainRuleException.class, () -> verify(type, 1L)));
            fail.countDown();
            first.get(10, TimeUnit.SECONDS);
            duplicate.get(10, TimeUnit.SECONDS);
        } finally {
            fail.countDown();
        }
        assertEquals(1, bureauCalls.get());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM m_crb_verification_attempt", Integer.class));

        jdbc.update("UPDATE m_crb_verification_attempt SET finished_on_utc = ? WHERE loan_id = 1",
                LocalDateTime.now(ZoneOffset.UTC).minusMinutes(2));
        verify(type, 1L);
        assertEquals(2, bureauCalls.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void differentLoansAreNotHeldUpByEachOther() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        long began = System.currentTimeMillis();
        Future<Long> first = pool.submit(() -> {
            start.await();
            return verify(CrbRequestType.TRANSUNION_RWANDA, 1L);
        });
        Future<Long> second = pool.submit(() -> {
            start.await();
            return verify(CrbRequestType.TRANSUNION_RWANDA, 2L);
        });
        start.countDown();
        first.get(60, TimeUnit.SECONDS);
        second.get(60, TimeUnit.SECONDS);

        assertEquals(2, bureauCalls.get());
        assertTrue(System.currentTimeMillis() - began < 2 * BUREAU_LATENCY_MS);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
