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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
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

    private static final List<String> OWN_TABLES = List.of("m_crb_request_attempt", "m_crb_request_guard", "crb_bureau_report", "m_loan",
            "DATABASECHANGELOG", "DATABASECHANGELOGLOCK");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private TransactionTemplate commandTransaction;
    private MockEnvironment env;
    private CrbDuplicateRequestGuard guard;
    private ExecutorService pool;
    private HttpServer bureau;
    private OkHttpClient httpClient;
    private final AtomicInteger bureauHits = new AtomicInteger();
    private final AtomicLong bureauLatencyMs = new AtomicLong(1500);
    private final AtomicInteger bureauStatus = new AtomicInteger(200);
    private final AtomicReference<String> bureauBody = new AtomicReference<>("{\"ok\":true}");

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new DriverManagerDataSource(System.getenv("CRB_GUARD_TEST_JDBC_URL"),
                System.getenv().getOrDefault("CRB_GUARD_TEST_JDBC_USER", "root"),
                System.getenv().getOrDefault("CRB_GUARD_TEST_JDBC_PASSWORD", ""));
        jdbc = new JdbcTemplate(dataSource);
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        if (schema == null || !schema.toLowerCase().contains("test")) {
            fail("CRB_GUARD_TEST_JDBC_URL must point at a scratch schema whose name contains 'test', not " + schema);
        }
        dropOwnTables();
        jdbc.execute("CREATE TABLE m_loan (id BIGINT AUTO_INCREMENT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE crb_bureau_report (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT NOT NULL)");
        jdbc.update("INSERT INTO m_loan (id) VALUES (1), (2)");

        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            FileSystemResourceAccessor files = new FileSystemResourceAccessor(
                    new File("src/main/resources/db/changelog/tenant/custom-changelog"));
            new Liquibase("CGLT-647_crb_request_guard.xml", files, database).update("");
            new Liquibase("CGLT-647_v2_crb_request_attempt.xml", files, database).update("");
        }

        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        commandTransaction = new TransactionTemplate(transactionManager);
        env = new MockEnvironment();
        guard = new CrbDuplicateRequestGuard(jdbc, transactionManager, env, null);
        pool = Executors.newFixedThreadPool(8);

        bureau = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        bureau.setExecutor(Executors.newCachedThreadPool());
        bureau.createContext("/", exchange -> {
            bureauHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            sleep(bureauLatencyMs.get());
            byte[] body = bureauBody.get().getBytes(StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(bureauStatus.get(), body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } catch (java.io.IOException clientGaveUp) {
                exchange.close();
            }
        });
        bureau.start();
        httpClient = new OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false).build();
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
        bureau.stop(0);
        dropOwnTables();
    }

    private void dropOwnTables() {
        jdbc.execute("SET FOREIGN_KEY_CHECKS = 0");
        for (String table : OWN_TABLES) {
            jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
        }
        jdbc.execute("SET FOREIGN_KEY_CHECKS = 1");
    }

    private Request bureauRequest() {
        return new Request.Builder().url("http://127.0.0.1:" + bureau.getAddress().getPort() + "/verify")
                .post(RequestBody.create(MediaType.parse("application/json"), "{}")).build();
    }

    private Long verify(CrbRequestType type, long loanId) {
        return verify(type, loanId, bureauRequest(), false);
    }

    private Long verify(CrbRequestType type, long loanId, Request request, boolean failWhileSaving) {
        return verify(type, loanId, request, failWhileSaving, () -> {});
    }

    private Long verify(CrbRequestType type, long loanId, Request request, boolean failWhileSaving, Runnable afterLoanRead) {
        return commandTransaction.execute(status -> {
            jdbc.queryForObject("SELECT COUNT(*) FROM crb_bureau_report", Integer.class);
            afterLoanRead.run();
            Long reused = guard.acquire(type, loanId).orElse(null);
            if (reused != null) {
                return reused;
            }
            CrbBureauAttempt attempt = guard.newAttempt(type, loanId, 99L);
            try {
                guard.send(attempt, httpClient, request);
                if (failWhileSaving) {
                    throw new IllegalStateException("could not read the bureau answer");
                }
                jdbc.update("INSERT INTO crb_bureau_report (loan_id) VALUES (?)", loanId);
                Long reportId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                guard.succeeded(attempt, reportId);
                return reportId;
            } catch (RuntimeException e) {
                guard.failed(attempt, e);
                throw e;
            }
        });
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

    private int attempts(String outcome) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM m_crb_request_attempt WHERE outcome = ?", Integer.class, outcome);
    }

    private int allAttempts() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM m_crb_request_attempt", Integer.class);
    }

    @Test
    void simultaneousClicksOnTheSameLoanMakeOneBureauCall() throws Exception {
        List<Long> reportIds = clickAtOnce(5, CrbRequestType.TRANSUNION_RWANDA, 1L);

        assertEquals(1, bureauHits.get());
        assertEquals(1, new HashSet<>(reportIds).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crb_bureau_report", Integer.class));
        assertEquals(1, allAttempts());
        assertEquals(1, attempts(CrbDuplicateRequestGuard.OUTCOME_SUCCEEDED));
    }

    @Test
    void everyMetropolReportIsGuardedSeparately() throws Exception {
        for (CrbRequestType type : List.of(CrbRequestType.METROPOL_IDENTITY, CrbRequestType.METROPOL_CREDIT_INFO_ENHANCED,
                CrbRequestType.METROPOL_REPORT_JSON)) {
            clickAtOnce(3, type, 1L);
        }

        assertEquals(3, bureauHits.get());
        assertEquals(3, allAttempts());
    }

    @Test
    void aClickWithinTheWindowReusesTheReportAndRecordsNoNewAttempt() {
        Long first = verify(CrbRequestType.METROPOL_IDENTITY, 1L);
        Long second = verify(CrbRequestType.METROPOL_IDENTITY, 1L);

        assertEquals(1, bureauHits.get());
        assertEquals(first, second);
        assertEquals(1, allAttempts());
    }

    @Test
    void aClickAfterTheWindowCallsTheBureauAgain() {
        env.setProperty(CrbDuplicateRequestGuard.WINDOW_SECONDS_PROPERTY, "1");
        bureauLatencyMs.set(100);

        Long first = verify(CrbRequestType.METROPOL_REPORT_JSON, 1L);
        sleep(2500);
        Long second = verify(CrbRequestType.METROPOL_REPORT_JSON, 1L);

        assertEquals(2, bureauHits.get());
        assertNotEquals(first, second);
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

        assertEquals(2, bureauHits.get());
        assertTrue(System.currentTimeMillis() - began < 2 * bureauLatencyMs.get());
    }

    @Test
    void aCallThatReachedTheBureauButGotNoAnswerHoldsTheRetry() {
        bureauLatencyMs.set(4000);
        GeneralPlatformDomainRuleException noAnswer = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> verify(CrbRequestType.METROPOL_IDENTITY, 1L));
        assertEquals("error.msg.crb.request.no.answer", noAnswer.getGlobalisationMessageCode());

        bureauLatencyMs.set(100);
        GeneralPlatformDomainRuleException held = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> verify(CrbRequestType.METROPOL_IDENTITY, 1L));

        assertEquals("error.msg.crb.request.held.previous.unanswered", held.getGlobalisationMessageCode());
        assertEquals(1, bureauHits.get());
        assertEquals(1, attempts(CrbDuplicateRequestGuard.OUTCOME_NO_ANSWER));
    }

    @Test
    void aRetryThatStartedBeforeTheFirstCallIsHeldWhenTheFirstCallGetsNoAnswer() throws Exception {
        bureauLatencyMs.set(4000);
        CountDownLatch retryHasReadTheLoan = new CountDownLatch(1);
        CountDownLatch firstCallSent = new CountDownLatch(1);
        Future<Long> retry = pool.submit(() -> verify(CrbRequestType.TRANSUNION_RWANDA, 1L, bureauRequest(), false, () -> {
            retryHasReadTheLoan.countDown();
            await(firstCallSent);
            sleep(500);
        }));
        await(retryHasReadTheLoan);
        Future<Long> first = pool
                .submit(() -> verify(CrbRequestType.TRANSUNION_RWANDA, 1L, bureauRequest(), false, firstCallSent::countDown));

        Exception firstFailure = assertThrows(Exception.class, () -> first.get(60, TimeUnit.SECONDS));
        Exception retryFailure = assertThrows(Exception.class, () -> retry.get(60, TimeUnit.SECONDS));

        assertEquals("error.msg.crb.request.no.answer",
                ((GeneralPlatformDomainRuleException) firstFailure.getCause()).getGlobalisationMessageCode());
        assertEquals("error.msg.crb.request.held.previous.unanswered",
                ((GeneralPlatformDomainRuleException) retryFailure.getCause()).getGlobalisationMessageCode());
        assertEquals(1, bureauHits.get());
    }

    @Test
    void anAnswerThatCouldNotBeSavedHoldsTheRetry() {
        bureauLatencyMs.set(100);
        assertThrows(IllegalStateException.class, () -> verify(CrbRequestType.METROPOL_REPORT_JSON, 1L, bureauRequest(), true));

        assertThrows(GeneralPlatformDomainRuleException.class, () -> verify(CrbRequestType.METROPOL_REPORT_JSON, 1L));

        assertEquals(1, bureauHits.get());
        assertEquals(1, attempts(CrbDuplicateRequestGuard.OUTCOME_ANSWER_NOT_SAVED));
    }

    @Test
    void theHoldEndsAfterFiveMinutes() {
        bureauLatencyMs.set(4000);
        assertThrows(GeneralPlatformDomainRuleException.class, () -> verify(CrbRequestType.METROPOL_IDENTITY, 1L));
        jdbc.update(
                "UPDATE m_crb_request_attempt SET started_on_utc = started_on_utc - INTERVAL ? SECOND,"
                        + " finished_on_utc = finished_on_utc - INTERVAL ? SECOND",
                CrbDuplicateRequestGuard.UNANSWERED_HOLD_SECONDS + 1, CrbDuplicateRequestGuard.UNANSWERED_HOLD_SECONDS + 1);

        bureauLatencyMs.set(100);
        verify(CrbRequestType.METROPOL_IDENTITY, 1L);

        assertEquals(2, bureauHits.get());
    }

    @Test
    void aBureauThatCannotBeReachedDoesNotHoldTheRetry() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        Request unreachable = new Request.Builder().url("http://127.0.0.1:" + closedPort + "/verify")
                .post(RequestBody.create(MediaType.parse("application/json"), "{}")).build();

        GeneralPlatformDomainRuleException notSent = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> verify(CrbRequestType.TRANSUNION_RWANDA, 1L, unreachable, false));
        assertEquals("error.msg.crb.request.bureau.unreachable", notSent.getGlobalisationMessageCode());

        bureauLatencyMs.set(100);
        verify(CrbRequestType.TRANSUNION_RWANDA, 1L);

        assertEquals(1, bureauHits.get());
        assertEquals(1, attempts(CrbDuplicateRequestGuard.OUTCOME_NOT_SENT));
    }

    @Test
    void aRefusalShowsTheBureauReasonUnderTheRightReportNameAndDoesNotHoldTheRetry() {
        bureauLatencyMs.set(100);
        bureauStatus.set(400);
        bureauBody.set("{\"api_code_description\":\"Invalid identity number\"}");

        GeneralPlatformDomainRuleException refused = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> verify(CrbRequestType.METROPOL_IDENTITY, 1L));
        assertTrue(refused.getDefaultUserMessage().contains("Invalid identity number"));
        assertTrue(refused.getDefaultUserMessage().contains("Metropol identity verification"));
        assertFalse(refused.getDefaultUserMessage().contains("Credit Info Enhanced"));

        bureauStatus.set(200);
        verify(CrbRequestType.METROPOL_IDENTITY, 1L);

        assertEquals(2, bureauHits.get());
        assertEquals(1, attempts(CrbDuplicateRequestGuard.OUTCOME_REJECTED));
    }

    @Test
    void theAttemptTableCountsExactlyTheBureauCalls() throws Exception {
        bureauLatencyMs.set(100);
        clickAtOnce(4, CrbRequestType.METROPOL_IDENTITY, 1L);
        verify(CrbRequestType.METROPOL_IDENTITY, 2L);
        verify(CrbRequestType.METROPOL_IDENTITY, 2L);

        assertEquals(bureauHits.get(), allAttempts());
        assertEquals(2, allAttempts());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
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
