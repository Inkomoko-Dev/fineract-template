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
package org.apache.fineract.accounting.journalentry.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * CGLT-797: the "Check Loan GL Reversal Integrity" job only records reversals that do not net to zero per office and GL
 * account, over a configurable look-back. It never posts or changes anything.
 */
class LoanGlReversalIntegrityCheckServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 19, 5, 30);

    private JdbcTemplate jdbcTemplate;
    private LoanGlReversalIntegrityCheckService service;

    @BeforeEach
    void setUp() {
        this.jdbcTemplate = mock(JdbcTemplate.class);
        this.service = new LoanGlReversalIntegrityCheckService(this.jdbcTemplate);
    }

    @Test
    void defaultLookBackIsThreeDays() {
        this.service.checkReversalsSince(NOW);

        verify(this.jdbcTemplate).update(LoanGlReversalIntegrityCheckService.REVERSED_SQL, NOW, NOW.minusDays(3));
        verify(this.jdbcTemplate).update(LoanGlReversalIntegrityCheckService.REVERSAL_PAIR_SQL, NOW, NOW.minusDays(3));
    }

    @Test
    void configuredLookBackIsUsed() {
        ReflectionTestUtils.setField(this.service, "lookbackDays", 10);

        this.service.checkReversalsSince(NOW);

        verify(this.jdbcTemplate).update(LoanGlReversalIntegrityCheckService.REVERSED_SQL, NOW, NOW.minusDays(10));
        verify(this.jdbcTemplate).update(LoanGlReversalIntegrityCheckService.REVERSAL_PAIR_SQL, NOW, NOW.minusDays(10));
    }

    @Test
    void lookBackBelowOneDayFallsBackToTheDefault() {
        ReflectionTestUtils.setField(this.service, "lookbackDays", 0);
        assertEquals(3, this.service.effectiveLookbackDays());
        ReflectionTestUtils.setField(this.service, "lookbackDays", -5);
        assertEquals(3, this.service.effectiveLookbackDays());
    }

    @Test
    void jobOnlyWritesItsOwnExceptionTable() {
        when(this.jdbcTemplate.update(any(String.class), any(Object[].class))).thenReturn(0);

        this.service.checkReversalsSince(NOW);

        for (final String sql : new String[] { LoanGlReversalIntegrityCheckService.REVERSED_SQL,
                LoanGlReversalIntegrityCheckService.REVERSAL_PAIR_SQL }) {
            assertTrue(sql.startsWith("insert ignore into m_gl_reversal_integrity_exception"), sql);
            // Half a cent of rounding is not a finding.
            assertTrue(sql.contains("> 0.005"), sql);
        }
        verify(this.jdbcTemplate, never()).execute(any(String.class));
    }

    @Test
    void reversedTransactionsAreCheckedOnTheirOwnEntriesAndReversalsWithTheirOriginal() {
        assertTrue(LoanGlReversalIntegrityCheckService.REVERSED_SQL.contains("j.loan_transaction_id = t.id"));
        assertTrue(LoanGlReversalIntegrityCheckService.REVERSED_SQL.contains("t.is_reversed = 1"));
        assertTrue(LoanGlReversalIntegrityCheckService.REVERSAL_PAIR_SQL
                .contains("j.loan_transaction_id in (t.id, t.original_transaction_id)"));
        assertTrue(LoanGlReversalIntegrityCheckService.REVERSAL_PAIR_SQL.contains("t.is_reversal = 1 and t.is_reversed = 0"));
    }

    @Test
    void undoneWriteOffThatBalancesIsNotFlagged() {
        final JdbcTemplate db = database();
        writeOff(db, "100.00");

        new LoanGlReversalIntegrityCheckService(db).checkReversalsSince(NOW);

        assertEquals(0, findings(db, 1L) + findings(db, 2L), "the write-off and its reversal cancel each other");
    }

    @Test
    void undoneWriteOffThatDoesNotBalanceIsFlaggedOnceOnTheReversal() {
        final JdbcTemplate db = database();
        writeOff(db, "60.00");

        new LoanGlReversalIntegrityCheckService(db).checkReversalsSince(NOW);

        assertEquals(0, findings(db, 1L));
        assertEquals(2, findings(db, 2L), "one row per GL account");
    }

    @Test
    void reversedTransactionLeftInTheGlIsStillFlagged() {
        final JdbcTemplate db = database();
        db.update("insert into m_loan_transaction values (3, 10, null, true, false, ?, ?)", NOW.minusDays(30), NOW.minusHours(1));
        entry(db, 3L, 1L, 1, "40.00");
        entry(db, 3L, 2L, 2, "40.00");

        new LoanGlReversalIntegrityCheckService(db).checkReversalsSince(NOW);

        assertEquals(2, findings(db, 3L));
    }

    /** Write-off 1 of 100, undone by reversal transaction 2, which books {@code reversedAmount} the other way round. */
    private static void writeOff(final JdbcTemplate db, final String reversedAmount) {
        db.update("insert into m_loan_transaction values (1, 10, null, true, false, ?, ?)", NOW.minusDays(30), NOW.minusHours(1));
        db.update("insert into m_loan_transaction values (2, 10, 1, false, true, ?, ?)", NOW.minusHours(1), NOW.minusHours(1));
        entry(db, 1L, 1L, 2, "100.00");
        entry(db, 1L, 2L, 1, "100.00");
        entry(db, 2L, 1L, 1, reversedAmount);
        entry(db, 2L, 2L, 2, reversedAmount);
    }

    private static void entry(final JdbcTemplate db, final long transactionId, final long accountId, final int type,
            final String amount) {
        db.update("insert into acc_gl_journal_entry values (?, 3, ?, ?, ?)", transactionId, accountId, type, new BigDecimal(amount));
    }

    private static int findings(final JdbcTemplate db, final long transactionId) {
        return db.queryForObject("select count(*) from m_gl_reversal_integrity_exception where loan_transaction_id = ?", Integer.class,
                transactionId);
    }

    private static JdbcTemplate database() {
        final DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:glcheck" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        final JdbcTemplate db = new JdbcTemplate(dataSource);
        db.execute("create table m_loan_transaction (id bigint primary key, loan_id bigint, original_transaction_id bigint,"
                + " is_reversed boolean, is_reversal boolean, created_on_utc timestamp, last_modified_on_utc timestamp)");
        db.execute("create table acc_gl_journal_entry (loan_transaction_id bigint, office_id bigint, account_id bigint,"
                + " type_enum int, amount decimal(19,6))");
        db.execute("create table m_gl_reversal_integrity_exception (id bigint auto_increment primary key, loan_transaction_id bigint,"
                + " loan_id bigint, office_id bigint, account_id bigint, net_amount decimal(19,6), detected_on_utc timestamp,"
                + " unique (loan_transaction_id, office_id, account_id))");
        return db;
    }
}
