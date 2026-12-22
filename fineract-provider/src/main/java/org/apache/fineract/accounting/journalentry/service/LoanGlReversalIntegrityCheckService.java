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

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * GL reversal review: flags loan transactions reversed recently whose GL does not net to zero per office and GL
 * account. A reversed transaction is checked on its own entries, unless a reversal transaction (e.g. a write-off reversal)
 * undoes it; that one is checked together with its original. Findings go to {@code m_gl_reversal_integrity_exception} for Finance; nothing
 * is posted or changed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoanGlReversalIntegrityCheckService {

    /** Default look-back: covers a missed or late run of a daily schedule. */
    static final int DEFAULT_LOOKBACK_DAYS = 3;

    private static final String NET = "sum(case when j.type_enum = 2 then j.amount else -j.amount end)";

    static final String REVERSED_SQL = "insert ignore into m_gl_reversal_integrity_exception"
            + " (loan_transaction_id, loan_id, office_id, account_id, net_amount, detected_on_utc)"
            + " select t.id, t.loan_id, j.office_id, j.account_id, " + NET + ", ?"
            + " from m_loan_transaction t join acc_gl_journal_entry j on j.loan_transaction_id = t.id"
            + " where t.is_reversed = 1 and t.last_modified_on_utc >= ?"
            // An undone write-off keeps its entries; the opposite ones sit on the reversal transaction. The pair is
            // checked by REVERSAL_PAIR_SQL, so checking the original alone would always be a false alarm.
            + " and not exists (select 1 from m_loan_transaction r where r.loan_id = t.loan_id"
            + " and r.original_transaction_id = t.id and r.is_reversal = 1 and r.is_reversed = 0)"
            + " group by t.id, t.loan_id, j.office_id, j.account_id having abs(" + NET + ") > 0.005";

    static final String REVERSAL_PAIR_SQL = "insert ignore into m_gl_reversal_integrity_exception"
            + " (loan_transaction_id, loan_id, office_id, account_id, net_amount, detected_on_utc)"
            + " select t.id, t.loan_id, j.office_id, j.account_id, " + NET + ", ?"
            + " from m_loan_transaction t join acc_gl_journal_entry j"
            + " on j.loan_transaction_id in (t.id, t.original_transaction_id)"
            + " where t.is_reversal = 1 and t.is_reversed = 0 and t.original_transaction_id is not null"
            + " and t.created_on_utc >= ?"
            + " group by t.id, t.loan_id, j.office_id, j.account_id having abs(" + NET + ") > 0.005";

    private final JdbcTemplate jdbcTemplate;

    /** {@code fineract.loan.gl-reversal-check.lookback-days}; values below 1 fall back to the default. */
    @Value("${fineract.loan.gl-reversal-check.lookback-days:" + DEFAULT_LOOKBACK_DAYS + "}")
    private int lookbackDays = DEFAULT_LOOKBACK_DAYS;

    @CronTarget(jobName = JobName.CHECK_LOAN_GL_REVERSAL_INTEGRITY)
    @Transactional
    public void checkRecentReversals() {
        checkReversalsSince(LocalDateTime.now(ZoneOffset.UTC));
    }

    /** Checks reversals from {@code now} minus the look-back; package-private for tests. */
    void checkReversalsSince(final LocalDateTime now) {
        final LocalDateTime since = now.minusDays(effectiveLookbackDays());
        final int reversed = this.jdbcTemplate.update(REVERSED_SQL, now, since);
        final int pairs = this.jdbcTemplate.update(REVERSAL_PAIR_SQL, now, since);
        if (reversed + pairs > 0) {
            log.warn("Loan GL reversal check: {} new office/account rows that do not net to zero since {} (see"
                    + " m_gl_reversal_integrity_exception)", reversed + pairs, since);
        } else {
            log.info("Loan GL reversal check: every loan reversal since {} nets to zero per office and account", since);
        }
    }

    int effectiveLookbackDays() {
        return this.lookbackDays >= 1 ? this.lookbackDays : DEFAULT_LOOKBACK_DAYS;
    }
}
