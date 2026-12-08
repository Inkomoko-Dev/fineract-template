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
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CrbDuplicateRequestGuard {

    private static final Logger LOG = LoggerFactory.getLogger(CrbDuplicateRequestGuard.class);

    public static final String WINDOW_SECONDS_PROPERTY = "fineract.integrations.crb.duplicateRequestWindowSeconds";
    public static final String OUTCOME_IN_FLIGHT = "IN_FLIGHT";
    public static final String OUTCOME_SUCCEEDED = "SUCCEEDED";
    public static final String OUTCOME_NO_REPORT = "NO_REPORT";
    public static final String OUTCOME_REJECTED = "REJECTED";
    public static final String OUTCOME_NOT_SENT = "NOT_SENT";
    public static final String OUTCOME_NO_ANSWER = "NO_ANSWER";
    public static final String OUTCOME_ANSWER_NOT_SAVED = "ANSWER_NOT_SAVED";
    private static final long DEFAULT_WINDOW_SECONDS = 60L;
    static final long UNANSWERED_HOLD_SECONDS = 300L;
    private static final int DETAIL_LENGTH = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate newTransaction;
    private final Environment env;
    private final PlatformSecurityContext context;

    public CrbDuplicateRequestGuard(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager, Environment env,
            PlatformSecurityContext context) {
        this.jdbcTemplate = jdbcTemplate;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.env = env;
        this.context = context;
    }

    public Optional<Long> acquire(CrbRequestType type, Long loanId) {
        ensureGuardRow(type, loanId);
        Map<String, Object> guard = jdbcTemplate.queryForMap(
                "SELECT last_report_id, last_completed_on_utc FROM m_crb_request_guard WHERE request_type = ? AND loan_id = ? FOR UPDATE",
                type.name(), loanId);
        Long lastReportId = guard.get("last_report_id") == null ? null : ((Number) guard.get("last_report_id")).longValue();
        LocalDateTime lastCompletedOn = toLocalDateTime(guard.get("last_completed_on_utc"));
        long windowSeconds = windowSeconds();
        if (lastReportId != null && lastCompletedOn != null && !lastCompletedOn.plusSeconds(windowSeconds).isBefore(now())) {
            LOG.info("CRB {} request for loan {} not sent: report {} completed at {} UTC is within the {}s duplicate window", type, loanId,
                    lastReportId, lastCompletedOn, windowSeconds);
            return Optional.of(lastReportId);
        }
        holdIfLastAttemptWentUnanswered(type, loanId);
        return Optional.empty();
    }

    public void complete(CrbRequestType type, Long loanId, Long reportId) {
        jdbcTemplate.update(
                "UPDATE m_crb_request_guard SET last_report_id = ?, last_completed_on_utc = ? WHERE request_type = ? AND loan_id = ?",
                reportId, now(), type.name(), loanId);
        LOG.info("CRB {} request for loan {} completed with report {}", type, loanId, reportId);
    }

    public CrbBureauAttempt newAttempt(CrbRequestType type, Long loanId, Long clientId) {
        return new CrbBureauAttempt(type, loanId, clientId);
    }

    public String send(CrbBureauAttempt attempt, OkHttpClient httpClient, Request request) {
        Long userId = currentUserId();
        attempt.sent(newTransaction.execute(status -> insertAttempt(attempt, userId)));
        LOG.info("CRB {} request for loan {} sent to the bureau (attempt {})", attempt.getType(), attempt.getLoanId(), attempt.getId());
        try (Response response = httpClient.newCall(request).execute()) {
            ResponseBody responseBody = response.body();
            String body = responseBody == null ? "" : responseBody.string();
            if (!response.isSuccessful()) {
                finish(attempt, OUTCOME_REJECTED, response.code(), response.code() + " " + response.message() + " " + body);
                String reason = body.isBlank() ? response.message() : body.replaceAll("\\s+", " ").trim();
                throw new GeneralPlatformDomainRuleException("error.msg.crb.request.rejected", "The bureau refused the "
                        + attempt.getType().getLabel() + " (HTTP " + response.code() + "): " + excerpt(reason, 300));
            }
            attempt.answered();
            newTransaction.executeWithoutResult(status -> jdbcTemplate
                    .update("UPDATE m_crb_request_attempt SET http_status = ? WHERE id = ?", response.code(), attempt.getId()));
            return body;
        } catch (IOException e) {
            if (e instanceof ConnectException || e instanceof UnknownHostException || e instanceof NoRouteToHostException) {
                finish(attempt, OUTCOME_NOT_SENT, null, e.toString());
                throw new GeneralPlatformDomainRuleException("error.msg.crb.request.bureau.unreachable",
                        "Could not reach the bureau for the " + attempt.getType().getLabel() + " (" + reason(e)
                                + "). Nothing was sent, so it is safe to try again.");
            }
            finish(attempt, OUTCOME_NO_ANSWER, null, e.toString());
            throw new GeneralPlatformDomainRuleException("error.msg.crb.request.no.answer",
                    "The " + attempt.getType().getLabel() + " was sent to the bureau but no answer came back (" + reason(e)
                            + "). The bureau may already have charged for it, so it can be sent again in about "
                            + minutes(UNANSWERED_HOLD_SECONDS) + ".");
        }
    }

    public void succeeded(CrbBureauAttempt attempt, Long reportId) {
        complete(attempt.getType(), attempt.getLoanId(), reportId);
        jdbcTemplate.update("UPDATE m_crb_request_attempt SET outcome = ?, report_id = ?, finished_on_utc = ? WHERE id = ?",
                OUTCOME_SUCCEEDED, reportId, now(), attempt.getId());
        attempt.finished();
    }

    public GeneralPlatformDomainRuleException noReport(CrbBureauAttempt attempt) {
        finish(attempt, OUTCOME_NO_REPORT, null, "The bureau answered without a report");
        return new GeneralPlatformDomainRuleException("error.msg.crb.request.no.report",
                "The bureau answered the " + attempt.getType().getLabel() + " but returned no report for this client.");
    }

    public void failed(CrbBureauAttempt attempt, Throwable cause) {
        if (attempt == null || !attempt.isSent() || attempt.isFinished()) {
            return;
        }
        String outcome = attempt.isAnswered() ? OUTCOME_ANSWER_NOT_SAVED : OUTCOME_NO_ANSWER;
        finish(attempt, outcome, null, cause == null ? null : cause.toString());
        LOG.warn("CRB {} request for loan {} ended as {} (attempt {}): {}", attempt.getType(), attempt.getLoanId(), outcome,
                attempt.getId(), cause);
    }

    public Map<String, Object> changes(Long reportId, boolean reused) {
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("reportId", reportId);
        changes.put("reused", reused);
        return changes;
    }

    public static String reason(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private void holdIfLastAttemptWentUnanswered(CrbRequestType type, Long loanId) {
        long holdSeconds = UNANSWERED_HOLD_SECONDS;
        List<Map<String, Object>> rows = newTransaction.execute(status -> jdbcTemplate.queryForList(
                "SELECT id, outcome, started_on_utc, finished_on_utc FROM m_crb_request_attempt WHERE request_type = ? AND loan_id = ?"
                        + " ORDER BY id DESC LIMIT 1",
                type.name(), loanId));
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Map<String, Object> last = rows.get(0);
        String outcome = (String) last.get("outcome");
        if (!OUTCOME_NO_ANSWER.equals(outcome) && !OUTCOME_ANSWER_NOT_SAVED.equals(outcome) && !OUTCOME_IN_FLIGHT.equals(outcome)) {
            return;
        }
        LocalDateTime finishedOn = toLocalDateTime(last.get("finished_on_utc"));
        LocalDateTime since = finishedOn != null ? finishedOn : toLocalDateTime(last.get("started_on_utc"));
        if (since == null || !since.plusSeconds(holdSeconds).isAfter(now())) {
            return;
        }
        long remaining = Math.max(1, Duration.between(now(), since.plusSeconds(holdSeconds)).getSeconds());
        LOG.info("CRB {} request for loan {} not sent: attempt {} ended as {} at {} UTC and may have been charged", type, loanId,
                last.get("id"), outcome, since);
        throw new GeneralPlatformDomainRuleException("error.msg.crb.request.held.previous.unanswered",
                "The previous " + type.getLabel() + " for this loan reached the bureau but its answer was not received or not saved,"
                        + " so the bureau may already have charged for it. It was not sent again. Please try again in about "
                        + minutes(remaining) + ".");
    }

    private Long insertAttempt(CrbBureauAttempt attempt, Long userId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        Timestamp startedOn = Timestamp.valueOf(now());
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO m_crb_request_attempt (request_type, loan_id, client_id, requested_by, outcome, started_on_utc)"
                            + " VALUES (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, attempt.getType().name());
            statement.setLong(2, attempt.getLoanId());
            statement.setObject(3, attempt.getClientId());
            statement.setObject(4, userId);
            statement.setString(5, OUTCOME_IN_FLIGHT);
            statement.setTimestamp(6, startedOn);
            return statement;
        }, keyHolder);
        return keyHolder.getKey() == null ? null : keyHolder.getKey().longValue();
    }

    private void finish(CrbBureauAttempt attempt, String outcome, Integer httpStatus, String detail) {
        newTransaction.executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE m_crb_request_attempt SET outcome = ?, http_status = COALESCE(?, http_status), finished_on_utc = ?, detail = ?"
                        + " WHERE id = ?",
                outcome, httpStatus, now(), excerpt(detail, DETAIL_LENGTH), attempt.getId()));
        attempt.finished();
    }

    private void ensureGuardRow(CrbRequestType type, Long loanId) {
        try {
            newTransaction.executeWithoutResult(status -> {
                Integer existing = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM m_crb_request_guard WHERE request_type = ? AND loan_id = ?", Integer.class, type.name(),
                        loanId);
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

    private Long currentUserId() {
        if (context == null) {
            return null;
        }
        try {
            AppUser user = context.getAuthenticatedUserIfPresent();
            return user == null ? null : user.getId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String minutes(long seconds) {
        long minutes = Math.max(1, (seconds + 59) / 60);
        return minutes == 1 ? "1 minute" : minutes + " minutes";
    }

    private static String excerpt(String text, int length) {
        if (text == null) {
            return null;
        }
        return text.length() <= length ? text : text.substring(0, length);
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
}
