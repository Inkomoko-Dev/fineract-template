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

import java.io.IOException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CrbDuplicateRequestGuard {

    private static final Logger LOG = LoggerFactory.getLogger(CrbDuplicateRequestGuard.class);

    public static final String WINDOW_SECONDS_PROPERTY = "fineract.integrations.crb.duplicateRequestWindowSeconds";
    private static final long DEFAULT_WINDOW_SECONDS = 60L;
    private static final int MARIADB_RECORD_CHANGED = 1020;
    private static final int MAX_SNAPSHOT_RETRIES = 3;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate newTransaction;
    private final Environment env;

    public CrbDuplicateRequestGuard(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager, Environment env) {
        this.jdbcTemplate = jdbcTemplate;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.env = env;
    }

    public Optional<Long> acquire(CrbRequestType type, Long loanId) {
        ensureGuardRow(type, loanId);
        final Map<String, Object> guard;
        try {
            guard = jdbcTemplate.queryForMap(
                    "SELECT last_report_id, last_completed_on_utc FROM m_crb_request_guard WHERE request_type = ? AND loan_id = ? FOR UPDATE",
                    type.name(), loanId);
        } catch (DataAccessException e) {
            // MariaDB may reject a locking read when another transaction created or updated the guard after the command's snapshot.
            if (e.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode() == MARIADB_RECORD_CHANGED) {
                throw new StaleGuardSnapshotException(e);
            }
            throw e;
        }
        Long lastReportId = guard.get("last_report_id") == null ? null : ((Number) guard.get("last_report_id")).longValue();
        LocalDateTime lastCompletedOn = toLocalDateTime(guard.get("last_completed_on_utc"));
        long windowSeconds = windowSeconds();
        if (lastReportId != null && lastCompletedOn != null && !lastCompletedOn.plusSeconds(windowSeconds).isBefore(now())) {
            LOG.info("CRB {} request for loan {} not sent: report {} completed at {} UTC is within the {}s duplicate window", type, loanId,
                    lastReportId, lastCompletedOn, windowSeconds);
            return Optional.of(lastReportId);
        }
        // While holding the guard lock, read committed attempts from a fresh transaction. The waiting command's snapshot
        // may predate the previous attempt, and its completion callback may still be turning PENDING into a failure.
        LocalDateTime previousUnsuccessfulAttempt = newTransaction.execute(status -> DataAccessUtils.singleResult(jdbcTemplate.query("""
                SELECT CASE WHEN status <> 'SUCCEEDED' THEN COALESCE(finished_on_utc, deadline_on_utc) END
                FROM m_crb_verification_attempt
                WHERE request_type = ? AND loan_id = ?
                ORDER BY started_on_utc DESC, id DESC LIMIT 1
                """, (rs, row) -> toLocalDateTime(rs.getTimestamp(1)), type.name(), loanId)));
        if (previousUnsuccessfulAttempt != null && !previousUnsuccessfulAttempt.plusSeconds(windowSeconds).isBefore(now())) {
            LOG.info("CRB {} request for loan {} not sent: a recent attempt has no confirmed result", type, loanId);
            throw new GeneralPlatformDomainRuleException("error.msg.crb.verification.retry.too.soon",
                    "A recent CRB verification has no confirmed result. Wait before trying again.");
        }
        LOG.info("CRB {} request for loan {} sent to the bureau", type, loanId);
        return Optional.empty();
    }

    /**
     * Retries a command when its guard read conflicts before any bureau request. Each invocation must open its own command transaction.
     */
    public static <T> T retryOnStaleSnapshot(Supplier<T> command) {
        for (int retry = 0;; retry++) {
            try {
                return command.get();
            } catch (StaleGuardSnapshotException e) {
                if (retry == MAX_SNAPSHOT_RETRIES || TransactionSynchronizationManager.isActualTransactionActive()) {
                    throw e;
                }
                LOG.debug("Retrying CRB verification with a fresh database snapshot after a guard conflict");
            }
        }
    }

    public Map<String, Object> changes(Long reportId, boolean reused) {
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("reportId", reportId);
        changes.put("reused", reused);
        return changes;
    }

    public static String failureMessage(CrbRequestType type, String attemptId, Throwable cause) {
        String detail = cause instanceof IOException && cause.getMessage() != null && !cause.getMessage().isBlank()
                ? " (" + cause.getMessage() + ")"
                : "";
        return "The " + type.getLabel() + " could not be completed" + detail + ". Reference: " + attemptId;
    }

    public void complete(CrbRequestType type, Long loanId, Long reportId) {
        jdbcTemplate.update("UPDATE m_crb_request_guard SET last_report_id = ?, last_completed_on_utc = ? WHERE request_type = ? AND loan_id = ?",
                reportId, now(), type.name(), loanId);
        LOG.info("CRB {} request for loan {} completed with report {}", type, loanId, reportId);
    }

    private void ensureGuardRow(CrbRequestType type, Long loanId) {
        try {
            newTransaction.executeWithoutResult(status -> {
                Integer existing = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM m_crb_request_guard WHERE request_type = ? AND loan_id = ?", Integer.class, type.name(), loanId);
                if (existing == null || existing == 0) {
                    jdbcTemplate.update("INSERT INTO m_crb_request_guard (request_type, loan_id) VALUES (?, ?)", type.name(), loanId);
                }
            });
        } catch (DataIntegrityViolationException e) {
            LOG.debug("CRB {} guard row for loan {} was created by a concurrent request", type, loanId);
        }
    }

    private long windowSeconds() {
        return env.getProperty(WINDOW_SECONDS_PROPERTY, Long.class, DEFAULT_WINDOW_SECONDS);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof Timestamp) {
            return ((Timestamp) value).toLocalDateTime();
        }
        if (value instanceof LocalDateTime) {
            return (LocalDateTime) value;
        }
        return null;
    }

    public static final class StaleGuardSnapshotException extends TransientDataAccessException {

        private static final long serialVersionUID = 1L;

        private StaleGuardSnapshotException(DataAccessException cause) {
            super("CRB request guard changed after the command transaction started", cause);
        }
    }
}
