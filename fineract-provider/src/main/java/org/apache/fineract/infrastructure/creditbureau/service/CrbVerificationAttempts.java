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

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Tracks verification independently of the browser and of an uncommitted bureau report. */
@Component
public class CrbVerificationAttempts {

    private static final Logger LOG = LoggerFactory.getLogger(CrbVerificationAttempts.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate independentTransaction;
    private final PlatformSecurityContext context;
    private final OkHttpClient providerClient;
    private final long timeoutSeconds;

    public CrbVerificationAttempts(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, PlatformSecurityContext context,
            @Value("${fineract.integrations.crb.requestTimeoutSeconds:60}") long timeoutSeconds) {
        this.jdbc = jdbc;
        this.context = context;
        this.timeoutSeconds = timeoutSeconds;
        this.independentTransaction = new TransactionTemplate(transactionManager);
        this.independentTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.providerClient = new OkHttpClient.Builder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build();
    }

    OkHttpClient providerClient() {
        return providerClient;
    }

    /** Publishes pending state while the caller holds the duplicate guard's transaction lock. */
    public String start(Loan loan, CrbRequestType type, JsonCommand command) {
        String id = UUID.randomUUID().toString();
        LocalDateTime started = now();
        Long userId = context.authenticatedUser().getId();
        independentTransaction.executeWithoutResult(status -> jdbc.update("""
                INSERT INTO m_crb_verification_attempt
                    (id, loan_id, client_id, office_id, request_type, command_id, user_id, status, started_on_utc, deadline_on_utc)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)
                """, id, loan.getId(), loan.getClientId(), loan.getOfficeId(), type.name(), command.commandId(), userId, started,
                started.plusSeconds(timeoutSeconds)));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    finalizeAttempt(id, () -> {
                        LocalDateTime finished = now();
                        jdbc.update("""
                                UPDATE m_crb_verification_attempt
                                SET status = CASE WHEN deadline_on_utc <= ? THEN 'TIMED_OUT' ELSE 'FAILED' END,
                                    finished_on_utc = ?
                                WHERE id = ? AND status = 'PENDING'
                                """, finished, finished, id);
                    });
                }
            }
        });
        return id;
    }

    public void complete(String id, long reportId) {
        // The pending row was committed independently after the command snapshot started. Update it only after the report commits.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    finalizeAttempt(id, () -> jdbc.update("""
                            UPDATE m_crb_verification_attempt
                            SET status = 'SUCCEEDED', report_id = ?, finished_on_utc = ?
                            WHERE id = ? AND status = 'PENDING'
                            """, reportId, now(), id));
                }
            }
        });
    }

    private void finalizeAttempt(String id, Runnable update) {
        try {
            independentTransaction.executeWithoutResult(transaction -> update.run());
        } catch (RuntimeException e) {
            LOG.warn("Could not finalize CRB attempt {} ({})", id, e.getClass().getSimpleName());
        }
    }

    /** Associates a report reused by a deliberate verification with the requesting application. */
    public void recordReuse(Loan loan, JsonCommand command, long reportId) {
        LocalDateTime recorded = now();
        jdbc.update("""
                INSERT INTO m_crb_verification_attempt
                    (id, loan_id, client_id, office_id, request_type, command_id, user_id, status,
                     started_on_utc, deadline_on_utc, finished_on_utc, report_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'SUCCEEDED', ?, ?, ?, ?)
                """, UUID.randomUUID().toString(), loan.getId(), loan.getClientId(), loan.getOfficeId(),
                CrbRequestType.TRANSUNION_RWANDA.name(), command.commandId(), context.authenticatedUser().getId(), recorded, recorded,
                recorded, reportId);
    }

    public List<AttemptStatus> latest(long loanId, long clientId, long officeId, boolean rwanda) {
        return jdbc.query("""
                SELECT id, request_type,
                    CASE WHEN status = 'PENDING' AND deadline_on_utc <= ? THEN 'TIMED_OUT' ELSE status END AS effective_status
                FROM (
                    SELECT id, request_type, status, deadline_on_utc,
                        ROW_NUMBER() OVER (PARTITION BY request_type ORDER BY started_on_utc DESC, id DESC) AS attempt_rank
                    FROM m_crb_verification_attempt
                    WHERE loan_id = ? AND client_id = ? AND office_id = ?
                ) attempts
                WHERE attempt_rank = 1
                """, (rs, row) -> new AttemptStatus(rs.getString("id"), CrbRequestType.valueOf(rs.getString("request_type")),
                rs.getString("effective_status")), now(), loanId, clientId, officeId)
                .stream().filter(attempt -> (attempt.type() == CrbRequestType.TRANSUNION_RWANDA) == rwanda).toList();
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record AttemptStatus(String id, CrbRequestType type, String status) {}
}
