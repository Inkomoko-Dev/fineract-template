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

import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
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
}
