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

import java.sql.Timestamp;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Starts the automated credit decision for an application after the transaction that accepted its review has committed.
 * CGLT-877: the intent is first written to {@code m_credit_decision_auto_start} in the same transaction, so a process
 * restart cannot lose the work; a worker thread still runs after commit for low latency, and the retry job drains any
 * rows left PENDING.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CreditDecisionAutoStart {

    static final String PENDING = "PENDING";
    static final String PROCESSING = "PROCESSING";
    static final String DONE = "DONE";
    private static final int DRAIN_LIMIT = 50;
    /** Cap on how many times the drain job will try a row before giving up and marking DONE (CGLT-877 D-04). */
    private static final int MAX_ATTEMPTS = 5;

    private final CreditDecisionLoanService service;
    private final JdbcTemplate jdbc;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        final Thread thread = new Thread(runnable, "credit-decision-auto-start");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Persists a PENDING outbox row (same TX as the caller when one is open), then runs once the surrounding transaction
     * has committed — or at once when there is none.
     */
    public void schedule(final Long loanId) {
        enqueue(loanId);
        final FineractContext fineractContext = ThreadLocalContextUtil.getContext();
        final SecurityContext securityContext = SecurityContextHolder.getContext();
        final Runnable task = () -> run(loanId, fineractContext, securityContext);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

                @Override
                public void afterCommit() {
                    executor.execute(task);
                }
            });
        } else {
            executor.execute(task);
        }
    }

    /**
     * CGLT-877: when a loan was held for missing profile details and those details may now be on file (e.g. a bureau
     * pull just completed), enqueue another automatic start. No-ops when the loan is not in that HELD state.
     */
    public void scheduleIfHeld(final Long loanId) {
        if (loanId == null || !service.isHeldForMissingData(loanId)) {
            return;
        }
        schedule(loanId);
    }

    /**
     * CGLT-877 TC-09: after CBS stores corrected client or loan data (not only a bureau pull), re-queue every held
     * scoring application for that client.
     */
    public void scheduleHeldForClient(final Long clientId) {
        if (clientId == null) {
            return;
        }
        final List<Long> loanIds = jdbc.queryForList(
                "SELECT d.loan_id FROM m_loan_credit_decision d INNER JOIN m_loan l ON l.id = d.loan_id "
                        + "WHERE l.client_id = ? AND d.required = TRUE AND d.request_status = ? AND d.error_message IS NOT NULL",
                Long.class, clientId, CreditDecisionLoanData.NOT_SENT);
        for (final Long loanId : loanIds) {
            scheduleIfHeld(loanId);
        }
    }

    /** Writes or refreshes a PENDING outbox row for this loan. Safe to call from the review-accept transaction. */
    public void enqueue(final Long loanId) {
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        jdbc.update(
                "INSERT INTO m_credit_decision_auto_start (loan_id, status, enqueued_on, attempt_count) VALUES (?, ?, ?, 0) "
                        + "ON DUPLICATE KEY UPDATE status = ?, enqueued_on = ?, processed_on = NULL, last_error = NULL, attempt_count = 0",
                loanId, PENDING, now, PENDING, now);
    }

    /**
     * Processes PENDING outbox rows (oldest first). Used by the retry job after a restart when the in-memory worker never
     * ran. Returns how many loans were attempted.
     */
    public int drainPending() {
        final List<Long> due = jdbc.queryForList(
                "SELECT loan_id FROM m_credit_decision_auto_start WHERE status = ? AND attempt_count < ? "
                        + "ORDER BY enqueued_on ASC LIMIT " + DRAIN_LIMIT,
                Long.class, PENDING, MAX_ATTEMPTS);
        int attempted = 0;
        for (final Long loanId : due) {
            if (!claim(loanId)) {
                continue; // another worker already claimed it
            }
            try {
                processClaimed(loanId);
                attempted++;
            } catch (final RuntimeException e) {
                log.warn("Automatic credit decision outbox drain for loan {} failed: {}", loanId, e.getMessage());
            }
        }
        return attempted;
    }

    /**
     * Claims a PENDING row for this worker. Returns false when another worker got there first, so only one send runs.
     */
    private boolean claim(final Long loanId) {
        final int updated = jdbc.update(
                "UPDATE m_credit_decision_auto_start SET status = ?, attempt_count = attempt_count + 1 WHERE loan_id = ? AND status = ? "
                        + "AND attempt_count < ?",
                PROCESSING, loanId, PENDING, MAX_ATTEMPTS);
        return updated == 1;
    }

    void run(final Long loanId, final FineractContext fineractContext, final SecurityContext securityContext) {
        try {
            ThreadLocalContextUtil.init(fineractContext);
            SecurityContextHolder.setContext(securityContext);
            process(loanId);
        } catch (final RuntimeException e) {
            log.warn("Automatic credit decision for loan {} did not start: {}", loanId, e.getMessage());
        } finally {
            SecurityContextHolder.clearContext();
            ThreadLocalContextUtil.clear();
        }
    }

    /** Runs {@link CreditDecisionLoanService#autoStart(Long)} after claiming the outbox row when it is still PENDING. */
    void process(final Long loanId) {
        if (!claim(loanId)) {
            // already claimed or drained; nothing to do
            return;
        }
        processClaimed(loanId);
    }

    /** Runs after a successful claim (status is PROCESSING). */
    void processClaimed(final Long loanId) {
        try {
            service.autoStart(loanId);
            markDone(loanId, null);
        } catch (final RuntimeException e) {
            markFailed(loanId, e.getMessage());
            throw e;
        }
    }

    private void markDone(final Long loanId, final String error) {
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        jdbc.update("UPDATE m_credit_decision_auto_start SET status = ?, processed_on = ?, last_error = ? WHERE loan_id = ? AND status = ?",
                DONE, now, error == null ? null : truncate(error), loanId, PROCESSING);
    }

    /**
     * On failure: leave PENDING for another try, or mark DONE when the attempt limit is reached so the row does not
     * drain forever (CGLT-877 D-04).
     */
    private void markFailed(final Long loanId, final String error) {
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        final List<Integer> attempts = jdbc.queryForList(
                "SELECT attempt_count FROM m_credit_decision_auto_start WHERE loan_id = ?", Integer.class, loanId);
        final int count = attempts.isEmpty() || attempts.get(0) == null ? 0 : attempts.get(0);
        if (count >= MAX_ATTEMPTS) {
            jdbc.update(
                    "UPDATE m_credit_decision_auto_start SET status = ?, processed_on = ?, last_error = ? WHERE loan_id = ? AND status = ?",
                    DONE, now, truncate("Gave up after " + count + " attempts: " + error), loanId, PROCESSING);
            return;
        }
        jdbc.update("UPDATE m_credit_decision_auto_start SET status = ?, last_error = ? WHERE loan_id = ? AND status = ?", PENDING,
                truncate(error), loanId, PROCESSING);
    }

    private static String truncate(final String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 500 ? value : value.substring(0, 500);
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
    }
}
