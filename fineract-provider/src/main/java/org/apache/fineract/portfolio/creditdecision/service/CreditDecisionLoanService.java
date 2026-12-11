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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.apache.fineract.organisation.office.domain.OfficeAccessPredicate;
import org.apache.fineract.organisation.office.domain.OfficeAccessScope;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionCatalogue;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.ActiveProfileData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.CatalogueItem;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.ConnectionData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.EffectiveRuleData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogEntryData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.ParamData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.EventData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.ExceptionData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.LoanDecisionData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.PriorAssessmentData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.ProductProfileData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionPolicy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionState;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Per loan application: whether it needs an automated credit decision, whether someone checked its details, sending the
 * request to the decision engine and keeping what it replied. Fineract only builds the request from the profile and
 * stores the reply. The engine makes the decision.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreditDecisionLoanService {

    /** The engine credential is never stored in the database. It is read from the environment when a request is sent. */
    static final String API_KEY_ENV = "CREDIT_DECISION_ENGINE_API_KEY";
    /** With this switched on, an application goes through Review Application, Due Diligence, IC review and so on. */
    private static final String EXTENDED_LIFECYCLE = "Add-More-Stages-To-A-Loan-Life-Cycle";
    private static final java.util.Set<String> BUREAU_KEYS = java.util.Set.of("bscore", "blist", "bactive", "bdate", "benq", "bfraud",
            "bmaxLate", "bextOut", "bextMth");
    /**
     * How long after the n-th failed send in a row the next automatic retry is due. When the list runs out the credit team is
     * alerted and the application waits in the exception queue for somebody to send it again.
     */
    static final int[] RETRY_DELAY_MINUTES = { 5, 15, 60, 240 };
    /** A send that has not finished after its own time limit plus this many seconds is taken to have died. */
    private static final int STALE_CLAIM_GRACE_SECONDS = 60;
    private static final int MAX_EXCEPTIONS = 200;
    private static final String ON_NO_REPLY_ALERT = "ALERT";
    private static final String SEND_IN_PROGRESS_CODE = "error.msg.creditdecision.loan.send.in.progress";
    private static final int MAX_NOTE = 500;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    /**
     * Exception-queue match for a revalidation hold: AUTO_APPROVE was withdrawn to NOT_SENT with a REVALIDATION_* reason.
     * Kept as one fragment so {@link #isOnExceptionQueue} and {@link #exceptions} stay aligned.
     */
    private static final String REVALIDATION_HOLD_SQL = "d.request_status = ? AND d.error_message IS NOT NULL AND ("
            + "d.reason_codes LIKE '%" + CreditDecisionReasonCodes.REVALIDATION_CONCURRENT_LOANS + "%' OR "
            + "d.reason_codes LIKE '%" + CreditDecisionReasonCodes.REVALIDATION_ARREARS + "%' OR "
            + "d.reason_codes LIKE '%" + CreditDecisionReasonCodes.REVALIDATION_STATUS_CHANGED + "%')";

    private final JdbcTemplate jdbc;
    private final PlatformSecurityContext context;
    private final CreditDecisionService profiles;
    private final CreditDecisionLoanFacts facts;
    private final CreditDecisionEngineTransport transport;
    private final ApplicationEventPublisher events;
    private final CreditDecisionCircuitBreaker breaker;
    private final CreditDecisionBackoff backoff;
    private final CreditDecisionKillSwitch killSwitch;
    /** Used so a revalidation hold commits even when the calling command transaction rolls back on the refusal. */
    private final PlatformTransactionManager transactionManager;

    // ------------------------------------------------------------------ read

    /**
     * The decision of an application, for a user who may see it. Refused when the application's office is outside the
     * user's offices, or when it has no office at all.
     */
    @Transactional(readOnly = true)
    public LoanDecisionData read(final Long loanId) {
        assertAccess(loanId);
        return status(loanId);
    }

    /** Refuses a user whose offices do not cover this application. Fails closed: no office on the loan means no access. */
    @Transactional(readOnly = true)
    public void assertAccess(final Long loanId) {
        enforceBranchAccess(loan(loanId));
    }

    @Transactional(readOnly = true)
    public LoanDecisionData status(final Long loanId) {
        final LoanRow loan = loan(loanId);
        final ProductProfileData profile = profiles.profileForProduct(loan.productId);
        final DecisionRow row = decision(loanId);
        final boolean required = row != null && row.required;
        final String attemptState = attemptState(row);
        final List<String> blockers = required ? blockers(loan, profile, row) : List.of(CreditDecisionLoanData.BLOCKER_NOT_REQUIRED);
        // the amounts come from the snapshot taken when the request was sent, never from the loan as it is now
        final PriorAssessmentData priorCompleted = (row != null && required && !CreditDecisionLoanData.ATTEMPT_CURRENT.equals(attemptState))
                ? latestCompletedAssessment(loanId)
                : null;
        final boolean decided = row != null && CreditDecisionLoanData.DECIDED.equals(row.requestStatus);
        return LoanDecisionData.builder().loanId(loanId).productId(loan.productId).productName(loan.productName).eligible(profile != null)
                .profileName(profile == null ? null : profile.getProfileName()).profileMode(profile == null ? null : profile.getMode())
                .activeVersionNo(profile == null ? null : profile.getActiveVersionNo()).required(required)
                .canChangeFlag(profile != null && flagStageOpen(loan) && !decided).reviewStageOpen(reviewStageOpen(loan)).sendStageOpen(sendStageOpen(loan))
                .verificationStatus(row == null ? CreditDecisionLoanData.PENDING_VERIFICATION : row.verificationStatus)
                .verifiedBy(row == null ? null : row.verifiedBy).verifiedOn(row == null ? null : row.verifiedOn)
                .verificationNote(row == null ? null : row.verificationNote)
                .requestStatus(row == null ? CreditDecisionLoanData.NOT_SENT : row.requestStatus)
                .requestedBy(row == null ? null : row.requestedBy).requestedOn(row == null ? null : row.requestedOn)
                .decision(row == null ? null : row.decision).engineDecision(engineDecisionOf(row)).score(row == null ? null : row.score)
                .riskTier(row == null ? null : row.riskTier).maxExposure(row == null ? null : row.maxExposure)
                .modelVersion(row == null ? null : row.modelVersion).reasonCodes(row == null ? null : row.reasonCodes).replyMs(row == null ? null : row.replyMs)
                .errorMessage(row == null ? null : row.errorMessage).requestId(row == null ? null : row.requestId)
                .failureCount(row == null ? 0 : row.failureCount).nextRetryOn(row == null ? null : iso(row.nextRetryOn))
                .alertedOn(row == null ? null : iso(row.alertedOn)).provider(profiles.connection().getProvider())
                .requestedProfileName(row == null ? null : row.profileName).requestedVersionNo(row == null ? null : row.versionNo)
                .requestJson(row == null ? null : row.requestJson).replyJson(row == null ? null : row.replyJson).blockers(blockers)
                .blocksApproval(required && !decided && live(profile))
                .blocksContract(required && live(profile) && !(decided && contractOpen(row.decision, loan.nextDecisionState)))
                .blocksIcReview(required && live(profile) && !(decided && icReviewOpen(row.decision)))
                .decisionId(row == null ? null : row.decisionId)
                .decisionScenario(row == null ? null : row.decisionScenario)
                .trancheNumber(row == null ? null : row.trancheNumber)
                .recommendedAction(row == null ? null : row.recommendedAction)
                .failedRulesJson(row == null ? null : row.failedRulesJson)
                .passedRulesJson(row == null ? null : row.passedRulesJson)
                .notApplicableRulesJson(row == null ? null : row.notApplicableRulesJson)
                .deferredRulesJson(row == null ? null : row.deferredRulesJson)
                .failureReasonsJson(row == null ? null : row.failureReasonsJson)
                .missingFieldsJson(row == null ? null : row.missingFieldsJson)
                .policyVersion(row == null ? null : row.policyVersion)
                .decisionTimestamp(row == null ? null : row.decisionTimestamp)
                .assessmentStatus(row == null ? null : row.assessmentStatus)
                .workflowState(row == null ? null : row.workflowState)
                .currencyCode(row == null ? null : row.assessedCurrencyCode)
                .requestedAmount(row == null ? null : row.assessedRequestedAmount)
                .previousLoanAmount(row == null ? null : row.assessedPreviousLoanAmount)
                .attemptState(attemptState)
                .priorCompleted(priorCompleted)
                .build();
    }

    /** The engine's own recommendation from the stored reply (CGLT-884 D-01); the routed decision can be a hold for IC. */
    private static String engineDecisionOf(final DecisionRow row) {
        if (row == null || row.replyJson == null) {
            return null;
        }
        return CreditDecisionEngineReply.parse(row.replyJson).getDecision();
    }

    /**
     * Which assessment the tab is showing. The stored outcome is current only when the last send completed and no held
     * send came after it; otherwise the reason is named, so a superseded outcome is never presented as current.
     */
    private static String attemptState(final DecisionRow row) {
        if (row == null || !row.required) {
            return CreditDecisionLoanData.ATTEMPT_NONE;
        }
        if (CreditDecisionLoanData.DECIDED.equals(row.requestStatus)) {
            return row.errorMessage == null ? CreditDecisionLoanData.ATTEMPT_CURRENT
                    : CreditDecisionLoanData.ATTEMPT_HELD_AFTER_DECISION;
        }
        if (CreditDecisionLoanData.FAILED.equals(row.requestStatus)) {
            return CreditDecisionLoanData.ATTEMPT_FAILED;
        }
        if (CreditDecisionLoanData.SENT.equals(row.requestStatus)) {
            return CreditDecisionLoanData.ATTEMPT_SENT;
        }
        // NOT_SENT: a held send leaves its missing-details note; a send never made, or one reopened, does not
        return row.errorMessage == null ? CreditDecisionLoanData.ATTEMPT_NOT_SENT : CreditDecisionLoanData.ATTEMPT_HELD;
    }

    // ------------------------------------------------------------------ flag and verify

    /** Says whether this application needs an automated credit decision. Only while it waits for approval. */
    @Transactional
    public LoanDecisionData setRequired(final Long loanId, final boolean required) {
        final LoanRow loan = loan(loanId);
        requireFlagStageOpen(loan);
        if (!required && outcomeGiven(loanId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.already.decided",
                    "The decision engine has already given its outcome for this application, so the requirement cannot be removed. "
                            + "Re-open the verification first, which clears the outcome.");
        }
        if (required && profiles.profileForProduct(loan.productId) == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.product.not.in.profile",
                    "'" + loan.productName + "' is not part of a credit decision profile, so its applications cannot ask for a decision.");
        }
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        final DecisionRow row = decision(loanId);
        if (row == null) {
            if (required) {
                jdbc.update("INSERT INTO m_loan_credit_decision (loan_id, required, flagged_by, flagged_on, verification_status, "
                        + "request_status) VALUES (?, TRUE, ?, ?, ?, ?)", loanId, username(), now,
                        CreditDecisionLoanData.PENDING_VERIFICATION, CreditDecisionLoanData.NOT_SENT);
            }
        } else if (row.required != required) {
            jdbc.update("UPDATE m_loan_credit_decision SET required = ?, flagged_by = ?, flagged_on = ? WHERE loan_id = ?", required,
                    username(), now, loanId);
        }
        if (row == null ? required : row.required != required) {
            event(loanId, required ? CreditDecisionLoanData.EVENT_FLAGGED : CreditDecisionLoanData.EVENT_UNFLAGGED, null, null, null, null);
        }
        return status(loanId);
    }

    /** Confirms the details of the application were checked, and corrected where needed. */
    @Transactional
    public LoanDecisionData verify(final Long loanId, final String note) {
        final LoanRow loan = loan(loanId);
        requireReviewStage(loan);
        requireFlagged(loanId);
        jdbc.update("UPDATE m_loan_credit_decision SET verification_status = ?, verified_by = ?, verified_on = ?, verification_note = ? "
                + "WHERE loan_id = ?", CreditDecisionLoanData.VERIFIED, username(), Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem()),
                note == null || note.isBlank() ? null : truncate(note.trim(), MAX_NOTE), loanId);
        event(loanId, CreditDecisionLoanData.EVENT_VERIFIED, note == null || note.isBlank() ? null : note.trim(), null, null, null);
        return status(loanId);
    }

    /**
     * Puts the application back to pending verification, for when its details need correcting again. The assessment made
     * on the earlier details no longer applies: its outcome, rules, reasons, workflow state and amounts are all cleared, so
     * the tab cannot show it as current. It stays in the decision log, and the tab shows it as superseded.
     */
    @Transactional
    public LoanDecisionData unverify(final Long loanId) {
        final LoanRow loan = loan(loanId);
        requireReviewStage(loan);
        requireFlagged(loanId);
        final DecisionRow before = decision(loanId);
        jdbc.update("UPDATE m_loan_credit_decision SET verification_status = ?, verified_by = NULL, verified_on = NULL, "
                + "verification_note = NULL, request_status = ?, decision = NULL, score = NULL, reason_codes = NULL, risk_tier = NULL, max_exposure = NULL, model_version = NULL, "
                + "reply_ms = NULL, error_message = NULL, request_json = NULL, reply_json = NULL, request_id = NULL, last_attempt_on = NULL, "
                + "failure_count = 0, next_retry_on = NULL, alerted_on = NULL, "
                + "decision_id = NULL, decision_scenario = NULL, tranche_number = NULL, recommended_action = NULL, "
                + "failed_rules_json = NULL, passed_rules_json = NULL, not_applicable_rules_json = NULL, deferred_rules_json = NULL, "
                + "failure_reasons_json = NULL, missing_fields_json = NULL, policy_version = NULL, decision_timestamp = NULL, "
                + "assessment_status = NULL, workflow_state = NULL, assessed_currency_code = NULL, assessed_requested_amount = NULL, "
                + "assessed_previous_loan_amount = NULL WHERE loan_id = ?",
                CreditDecisionLoanData.PENDING_VERIFICATION, CreditDecisionLoanData.NOT_SENT, loanId);
        final boolean cleared = before != null && CreditDecisionLoanData.DECIDED.equals(before.requestStatus);
        event(loanId, CreditDecisionLoanData.EVENT_REOPENED, cleared ? "Cleared the earlier outcome: " + before.decision : null, null, null,
                null);
        return status(loanId);
    }

    // ------------------------------------------------------------------ send

    /**
     * Builds the request from the profile, sends it to the decision engine and keeps the reply. A reply that cannot be
     * used is kept as FAILED, with the reason, so the person can see it and try again. Only one send per application runs at
     * a time: a second one is refused while the first is under way.
     */
    public LoanDecisionData send(final Long loanId) {
        final LoanDecisionData before = status(loanId);
        if (!before.getBlockers().isEmpty()) {
            throw refused(before.getBlockers().get(0));
        }
        claim(loanId);
        try {
            // somebody may have finished a send between the check above and the claim, so look again with the claim held
            final LoanRow loan = loan(loanId);
            final List<String> blockers = blockers(loan, profiles.profileForProduct(loan.productId), decision(loanId), true);
            if (!blockers.isEmpty()) {
                throw refused(blockers.get(0));
            }
            return sendClaimed(loanId, loan);
        } finally {
            release(loanId);
        }
    }

    /** Takes the right to send for this application, or says another send is under way. Stands in for a lock across servers. */
    private void claim(final Long loanId) {
        final ConnectionData connection = profiles.connection();
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        final int claimed = jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = ? WHERE loan_id = ? AND required = TRUE "
                + "AND (send_started_on IS NULL OR send_started_on < ?)", now, loanId, staleBefore(connection, now));
        if (claimed == 0) {
            throw refused(CreditDecisionLoanData.BLOCKER_SEND_IN_PROGRESS);
        }
    }

    private static GeneralPlatformDomainRuleException refused(final String blocker) {
        return new GeneralPlatformDomainRuleException(CreditDecisionLoanData.BLOCKER_SEND_IN_PROGRESS.equals(blocker) ? SEND_IN_PROGRESS_CODE
                : "error.msg.creditdecision.loan.send.blocked", describe(blocker));
    }

    private void release(final Long loanId) {
        jdbc.update("UPDATE m_loan_credit_decision SET send_started_on = NULL WHERE loan_id = ?", loanId);
    }

    /** A claim older than this was left by a send that died, so it no longer holds anything. */
    private static Timestamp staleBefore(final ConnectionData connection, final Timestamp now) {
        final long seconds = (long) Math.max(1, connection.getTimeoutSeconds()) * (1 + Math.max(0, connection.getRetries()))
                + STALE_CLAIM_GRACE_SECONDS;
        return Timestamp.valueOf(now.toLocalDateTime().minusSeconds(seconds));
    }

    private LoanDecisionData sendClaimed(final Long loanId, final LoanRow loan) {
        final ActiveProfileData profile = profiles.activeForProduct(loan.productId);
        final ConnectionData connection = profiles.connection();
        final DecisionRow earlier = decision(loanId);
        final String profileLabel = profile.getProfileName() + " v" + profile.getVersionNo();

        final List<String> keys = profile.getParams().stream().filter(ParamData::isEnabled).map(ParamData::getKey)
                .collect(Collectors.toList());
        final CreditDecisionRequestBuilder.Built built = CreditDecisionRequestBuilder.build(profile.getParams(),
                facts.resolve(loanId, keys));

        // CGLT-877 TC-15: reuse the prior requestId when the scoring content is unchanged (manual or automatic resend);
        // a material change gets a new id so changed data is distinguishable from a duplicate event.
        final String requestId = resolveRequestId(earlier, loan, profileLabel, built);
        final String requestJson = payload(requestId, loan, profileLabel, built);

        final String entityMismatch = entityContextMismatch(loan);
        if (entityMismatch != null) {
            final LogEntryData heldEntry = entry(loan, profile, "HELD", null, null, null, null, entityMismatch, requestJson, null);
            heldEntry.setRequestId(requestId);
            final Long heldLog = profiles.recordLog(heldEntry);
            final Timestamp heldOn = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
            jdbc.update(
                    "UPDATE m_loan_credit_decision SET error_message = ?, last_attempt_on = ?, request_id = ?, request_json = ? WHERE loan_id = ?",
                    truncate(entityMismatch, MAX_NOTE), heldOn, requestId, requestJson, loanId);
            event(loanId, CreditDecisionLoanData.EVENT_HELD, truncate(entityMismatch, MAX_NOTE), null, null, heldLog);
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.send.entity.mismatch", entityMismatch);
        }

        if (!built.getHeld().isEmpty()) {
            String missing = built.getHeld().stream().map(CreditDecisionLoanService::label).collect(Collectors.joining(", "));
            if (built.getHeld().stream().anyMatch(BUREAU_KEYS::contains)) {
                final String stale = facts.staleBureauNote(loanId);
                if (stale != null) {
                    missing = missing + ". " + stale.replaceAll("\\.$", "");
                }
            }
            // next_step is a short log hint; full missing list goes on the loan event / error_message (MAX_NOTE).
            final LogEntryData heldEntry = entry(loan, profile, "HELD", null, null, null, null,
                    "Complete the missing details (" + built.getHeld().size() + ")", requestJson, null);
            heldEntry.setRequestId(requestId);
            final Long heldLog = profiles.recordLog(heldEntry);
            final Timestamp heldOn = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
            jdbc.update(
                    "UPDATE m_loan_credit_decision SET error_message = ?, last_attempt_on = ?, request_id = ?, request_json = ? WHERE loan_id = ?",
                    truncate("Missing details: " + missing, MAX_NOTE), heldOn, requestId, requestJson, loanId);
            event(loanId, CreditDecisionLoanData.EVENT_HELD, truncate("Not sent, missing: " + missing, MAX_NOTE), null, null, heldLog);
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.send.data.missing",
                    "The request was not sent because the profile needs these details and the application has none: " + missing
                            + ". Complete them on the application, then send again.");
        }

        // what the assessment is made on: kept with the assessment, so it does not move when the loan changes afterwards
        final BigDecimal assessedPreviousLoanAmount = previousLoanAmount(loan.clientId, loanId);

        final long started = System.currentTimeMillis();
        String replyJson = null;
        String failure = null;
        CreditDecisionEngineReply reply = null;
        Integer httpStatus = null;
        final int attempts = 1 + Math.max(0, connection.getRetries());
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (!breaker.tryAcquire()) {
                failure = "The decision engine is temporarily unavailable after repeated failures and is not being called for another "
                        + breaker.secondsUntilRetry() + " seconds. The request will be sent again automatically.";
                break;
            }
            try {
                final CreditDecisionEngineTransport.Response response = transport.post(connection.getEndpointUrl(), requestJson,
                        connection.getTimeoutSeconds(), System.getenv(API_KEY_ENV));
                replyJson = response.getBody();
                httpStatus = response.getStatus();
                if (response.getStatus() >= 500) {
                    breaker.failure();
                    failure = "The decision engine answered HTTP " + response.getStatus();
                } else if (response.getStatus() >= 400) {
                    breaker.success(); // it is up, it just refused this request
                    failure = "The decision engine refused the request with HTTP " + response.getStatus();
                    break; // asking again will not change a refusal
                } else {
                    breaker.success();
                    if (response.getBody() != null && !response.getBody().isBlank()) {
                        reply = CreditDecisionEngineReply.parse(response.getBody());
                        failure = reply.usable() ? null : reply.getProblem();
                    } else {
                        // HTTP 2xx with an empty body: accepted for processing, waiting for a decision callback.
                        failure = "Waiting for the decision engine to return a scoring decision";
                    }
                    break; // the engine answered, so there is nothing to retry
                }
            } catch (final IOException e) {
                final String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                // Invalid scheme (not http/https) is a configuration error, not a temporary outage — do not retry it.
                if (detail.toLowerCase(Locale.ROOT).contains("must start with http")) {
                    breaker.success();
                    failure = "The decision engine address must start with http:// or https://. Update the connection settings; this request will not be sent again automatically.";
                    break;
                }
                breaker.failure();
                failure = "The decision engine could not be reached: " + detail;
            } catch (final RuntimeException e) {
                breaker.success(); // not a failure of the engine; release a trial call if this was one
                throw e;
            }
            if (attempt < attempts && !backoff.pause(attempt)) {
                break;
            }
        }
        final int replyMs = (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - started);

        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        if (failure == null && reply != null && !requestId.equals(reply.getRequestId())) {
            // a reply that does not answer this request is kept for investigation but is not used for this application
            failure = "The decision engine's reply does not answer this request, so it is not used for this application";
            reply = null;
        }
        final boolean dispatchedOk = httpStatus != null && httpStatus >= 200 && httpStatus < 300;
        if (failure == null) {
            final boolean liveMode = "LIVE".equals(profile.getMode());
            // Only the engine's GO with proceed, or NO-GO with reject, is automated; everything else is routed to manual review.
            final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(reply.getDecision(), reply.getRecommendedAction());
            String decision = routing.getDirective();
            String reasonCodes = joinCodes(reply.getReasonCodes(), routing.getHoldReason());
            // Kill stops LIVE auto-approval and routes to manual IC Level 1 (CGLT-849 TC-05/06). SHADOW stays observational.
            // Held/conflict GO replies are also forced to a clear IC path so the application is not left looking blocked.
            final CreditDecisionKillSwitch.KillHit kill = killSwitch.evaluate(loan.currencyCode, loan.productId);
            String killNote = null;
            boolean killForcedIc = false;
            // A NO-GO from the engine is never promoted to IC Level 1, even when its recommended action was missing or
            // contradicted it and the application was therefore held (CGLT-849 D-11).
            if (liveMode && kill.isKilled() && !CreditDecisionOutcome.INELIGIBLE.equals(decision)
                    && !CreditDecisionOutcome.INELIGIBLE.equals(reply.getDecision())) {
                killForcedIc = true;
                killNote = "Kill switch " + kill.getScope() + "/" + kill.getScopeKey() + " forced manual IC Level 1"
                        + (CreditDecisionOutcome.AUTO_APPROVE.equals(decision) ? " instead of AUTO_APPROVE" : "")
                        + (kill.getReason() == null || kill.getReason().isBlank() ? "" : ": " + kill.getReason());
                decision = CreditDecisionOutcome.IC_REVIEW_REQUIRED;
                reasonCodes = joinCodes(reasonCodes, CreditDecisionReasonCodes.KILL_SWITCH);
            }
            final String workflowState = !liveMode ? "SHADOW_ONLY"
                    : (routing.isHeld() && !killForcedIc) ? "HELD_FOR_REVIEW" : "HANDED_OFF";
            final String stepHint = killForcedIc
                    ? "Goes to IC Level 1 (kill switch " + kill.getScope() + "/" + kill.getScopeKey() + ")"
                    : nextStep(decision, liveMode);

            // CGLT-877 TC-16: mark SENT (dispatch accepted) before applying DECIDED so dispatch ≠ decision in the status model.
            markSentWaiting(loanId, loan, profile, requestId, requestJson, replyJson, replyMs, now, assessedPreviousLoanAmount);

            // The reply is recorded first: a reply already recorded is not acted on twice, and a conflicting one is kept
            // beside the first instead of overwriting it.
            final LogEntryData logged = entry(loan, profile, "DECIDED", decision, reply.getScore(), reasonCodes, replyMs, stepHint,
                    requestJson, replyJson);
            logged.setRiskTier(reply.getRiskTier());
            logged.setMaxExposure(reply.getMaxExposure());
            logged.setModelVersion(reply.getModelVersion());
            logged.setRequestId(requestId);
            applyReplyContract(logged, reply, workflowState);
            final Long logId = profiles.recordLog(logged);
            if (logged.isDuplicateConflict()) {
                final boolean hadDecided = earlier != null && CreditDecisionLoanData.DECIDED.equals(earlier.requestStatus);
                final String note = hadDecided
                        ? "The engine sent a different reply for decision " + reply.getDecisionId()
                                + " from the one already recorded. Both are kept in the log for investigation, and the first reply still stands."
                        : "The engine sent a conflicting reply for decision " + reply.getDecisionId()
                                + " that is already on file from an earlier attempt. This application has no current decision to keep; send again.";
                // markSentWaiting already flipped the row to SENT — put a prior DECIDED outcome back so the loan is not
                // left "waiting for a decision" with the old decision still attached (CGLT-876 D-11).
                restorePriorDecisionAfterUnusableReply(loanId, earlier, now, note);
                event(loanId, CreditDecisionLoanData.EVENT_ROUTED, truncate(note, MAX_NOTE), null, null, logId);
                if (!hadDecided) {
                    // CGLT-877 D-16: conflict with nothing to restore must surface as a failed send, not a silent wait.
                    events.publishEvent(new CreditDecisionScoringFailed(loanId, loan.accountNo, truncate(note, MAX_NOTE),
                            (earlier == null ? 0 : earlier.failureCount) + 1, true));
                }
                return status(loanId);
            }
            if (logged.isReplay()) {
                // Same reply again: restore DECIDED if markSentWaiting cleared it, and do not announce or act twice.
                restorePriorDecisionAfterUnusableReply(loanId, earlier, now, null);
                event(loanId, CreditDecisionLoanData.EVENT_ROUTED,
                        "The engine's reply for decision " + reply.getDecisionId() + " was already recorded, so nothing was acted on again",
                        null, null, logId);
                return status(loanId);
            }
            jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, profile_id = ?, profile_name = ?, version_no = ?, "
                    + "requested_by = ?, requested_on = ?, decision = ?, score = ?, reason_codes = ?, risk_tier = ?, max_exposure = ?, "
                    + "model_version = ?, reply_ms = ?, error_message = NULL, request_json = ?, reply_json = ?, request_id = ?, "
                    + "last_attempt_on = ?, failure_count = 0, next_retry_on = NULL, alerted_on = NULL, "
                    + "decision_id = ?, decision_scenario = ?, tranche_number = ?, recommended_action = ?, "
                    + "failed_rules_json = ?, passed_rules_json = ?, not_applicable_rules_json = ?, deferred_rules_json = ?, "
                    + "failure_reasons_json = ?, missing_fields_json = ?, policy_version = ?, decision_timestamp = ?, "
                    + "assessment_status = ?, workflow_state = ?, assessed_currency_code = ?, assessed_requested_amount = ?, "
                    + "assessed_previous_loan_amount = ? WHERE loan_id = ?",
                    CreditDecisionLoanData.DECIDED, profile.getProfileId(), profile.getProfileName(), profile.getVersionNo(), username(),
                    now, decision, reply.getScore(), reasonCodes, reply.getRiskTier(), reply.getMaxExposure(),
                    reply.getModelVersion(), replyMs, requestJson, replyJson, requestId, now,
                    reply.getDecisionId(), reply.getDecisionScenario(), reply.getTrancheNumber(), reply.getRecommendedAction(),
                    reply.getFailedRulesJson(), reply.getPassedRulesJson(), reply.getNotApplicableRulesJson(),
                    reply.getDeferredRulesJson(), reply.getFailureReasonsJson(), reply.getMissingFieldsJson(), reply.getPolicyVersion(),
                    reply.getDecisionTimestamp(), reply.getAssessmentStatus(), workflowState, loan.currencyCode, loan.principalAmount,
                    assessedPreviousLoanAmount, loanId);
            if (routing.isHeld() && liveMode && !killForcedIc) {
                event(loanId, CreditDecisionLoanData.EVENT_ROUTED, truncate(CreditDecisionHandoff.holdNote(routing.getHoldReason()), MAX_NOTE),
                        decision, reply.getScore(), logId);
            }
            if (killNote != null) {
                event(loanId, CreditDecisionLoanData.EVENT_ROUTED, truncate(killNote, MAX_NOTE), decision, reply.getScore(), logId);
            }
            event(loanId, CreditDecisionLoanData.EVENT_DECIDED, reasonCodes == null ? null : truncate(reasonCodes, MAX_NOTE),
                    decision, reply.getScore(), logId);
            // CGLT-876: do not preview delegated-authority jumps at reply time — REVIEW always enters IC Level 1 after
            // Due Diligence, and CreditDecisionRoutingListener / applyDueDiligence record the real route then.
            // Held flag keeps ambiguous NO-GO off auto-reject while still never promoting it to IC (D-07).
            // Snapshot tenant/security context: SpringConfig's async ApplicationEventMulticaster drops plain ThreadLocals
            // (CGLT-876 D-01).
            events.publishEvent(new CreditDecisionOutcomeRecorded(loanId, decision, reasonCodes, liveMode,
                    routing.isHeld() && !killForcedIc, publisherFineractContext(), SecurityContextHolder.getContext()));
        } else if (dispatchedOk && awaitingDecision(failure)) {
            // CGLT-877 TC-16: engine accepted the payload but a final decision is not ready yet.
            markSentWaiting(loanId, loan, profile, requestId, requestJson, replyJson, replyMs, now, assessedPreviousLoanAmount);
            final LogEntryData sentEntry = entry(loan, profile, "AWAITING", null, null, null, replyMs,
                    "Sent; waiting for scoring decision", requestJson, replyJson);
            sentEntry.setRequestId(requestId);
            sentEntry.setAssessmentStatus(reply != null ? reply.getAssessmentStatus() : null);
            sentEntry.setWorkflowState("AWAITING_DECISION");
            final Long logId = profiles.recordLog(sentEntry);
            event(loanId, CreditDecisionLoanData.EVENT_ROUTED, "Sent to the decision engine; waiting for a scoring decision", null, null,
                    logId);
        } else {
            final int failures = (earlier == null ? 0 : earlier.failureCount) + 1;
            final boolean alertInstead = ON_NO_REPLY_ALERT.equals(connection.getOnNoReply());
            final Timestamp retryOn = alertInstead ? null : nextRetry(now, failures);
            final boolean alert = retryOn == null;
            // what the engine sent is kept whatever it was, but a reply that did not complete is never acted on
            final String assessmentStatus = reply != null && reply.getAssessmentStatus() != null ? reply.getAssessmentStatus()
                    : CreditDecisionEngineReply.STATUS_FAILED;
            final String workflowState = CreditDecisionEngineReply.STATUS_INCOMPLETE.equalsIgnoreCase(assessmentStatus)
                    ? "BLOCKED_INCOMPLETE" : "BLOCKED_FAILED";
            jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, profile_id = ?, profile_name = ?, version_no = ?, "
                    + "requested_by = ?, requested_on = ?, decision = NULL, score = NULL, reason_codes = ?, risk_tier = ?, "
                    + "max_exposure = ?, model_version = ?, reply_ms = ?, "
                    + "error_message = ?, request_json = ?, reply_json = ?, request_id = ?, last_attempt_on = ?, failure_count = ?, "
                    + "next_retry_on = ?, alerted_on = ?, "
                    + "decision_id = ?, decision_scenario = ?, tranche_number = ?, recommended_action = ?, "
                    + "failed_rules_json = ?, passed_rules_json = ?, not_applicable_rules_json = ?, deferred_rules_json = ?, "
                    + "failure_reasons_json = ?, missing_fields_json = ?, policy_version = ?, decision_timestamp = ?, "
                    + "assessment_status = ?, workflow_state = ?, assessed_currency_code = ?, assessed_requested_amount = ?, "
                    + "assessed_previous_loan_amount = ? WHERE loan_id = ?", CreditDecisionLoanData.FAILED,
                    profile.getProfileId(), profile.getProfileName(), profile.getVersionNo(), username(), now,
                    reply == null ? null : reply.getReasonCodes(), reply == null ? null : reply.getRiskTier(),
                    reply == null ? null : reply.getMaxExposure(), reply == null ? null : reply.getModelVersion(), replyMs,
                    truncate(failure, MAX_NOTE), requestJson, replyJson, requestId, now, failures, retryOn, alert ? now : null,
                    reply == null ? null : reply.getDecisionId(), reply == null ? null : reply.getDecisionScenario(),
                    reply == null ? null : reply.getTrancheNumber(), reply == null ? null : reply.getRecommendedAction(),
                    reply == null ? null : reply.getFailedRulesJson(), reply == null ? null : reply.getPassedRulesJson(),
                    reply == null ? null : reply.getNotApplicableRulesJson(), reply == null ? null : reply.getDeferredRulesJson(),
                    reply == null ? null : reply.getFailureReasonsJson(), reply == null ? null : reply.getMissingFieldsJson(),
                    reply == null ? null : reply.getPolicyVersion(), reply == null ? null : reply.getDecisionTimestamp(),
                    assessmentStatus, workflowState, loan.currencyCode, loan.principalAmount, assessedPreviousLoanAmount, loanId);
            final LogEntryData failedEntry = entry(loan, profile, "AWAITING", null, null,
                    reply == null ? null : reply.getReasonCodes(), replyMs,
                    retryOn == null ? "Send the request again" : "Retried automatically at " + retryOn.toLocalDateTime().withNano(0),
                    requestJson, replyJson);
            failedEntry.setRequestId(requestId);
            if (reply != null) {
                applyReplyContract(failedEntry, reply, workflowState);
            } else {
                failedEntry.setAssessmentStatus(assessmentStatus);
                failedEntry.setWorkflowState(workflowState);
            }
            final Long logId = profiles.recordLog(failedEntry);
            event(loanId, CreditDecisionLoanData.EVENT_FAILED, truncate(failure, MAX_NOTE), null, null, logId);
            if (alert) {
                events.publishEvent(new CreditDecisionScoringFailed(loanId, loan.accountNo, truncate(failure, MAX_NOTE), failures,
                        !alertInstead));
            }
        }
        return status(loanId);
    }

    private static String newRequestId() {
        return "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /**
     * CGLT-877 TC-15: keep the previous requestId when the scoring content fingerprint is unchanged on a retry (FAILED /
     * SENT / NOT_SENT); otherwise issue a new id so changed application data is distinguishable from a duplicate resend.
     * CGLT-876 D-11: after DECIDED, every Send is a new assessment attempt — never reuse the prior requestId (reusing it
     * makes a different stub/engine reply collide on decisionId and leave the loan stuck as SENT).
     * CGLT-877 D-16: after revalidation withdraws DECIDED → NOT_SENT, a leftover decisionId means the prior scoring
     * attempt is finished — mint a new requestId (reusing it collides with the log and every Send fails as conflict).
     */
    private static String resolveRequestId(final DecisionRow earlier, final LoanRow loan, final String profileLabel,
            final CreditDecisionRequestBuilder.Built built) {
        if (earlier == null || earlier.requestId == null || earlier.requestId.isBlank()) {
            return newRequestId();
        }
        if (CreditDecisionLoanData.DECIDED.equals(earlier.requestStatus)) {
            return newRequestId();
        }
        // Withdrawn prior outcome (revalidation / unresolved IC): NOT_SENT but decision_id still set on older rows.
        if (earlier.decisionId != null && !earlier.decisionId.isBlank()
                && CreditDecisionLoanData.NOT_SENT.equals(earlier.requestStatus)) {
            return newRequestId();
        }
        final String candidate = payload(earlier.requestId, loan, profileLabel, built);
        if (earlier.requestJson != null && contentFingerprint(candidate).equals(contentFingerprint(earlier.requestJson))) {
            return earlier.requestId;
        }
        return newRequestId();
    }

    /**
     * After {@link #markSentWaiting} flipped the row to SENT, put a prior DECIDED outcome back when the new reply cannot
     * be applied (conflict or replay). When there is no prior decision to restore, mark FAILED so the loan is not left
     * "waiting for a decision" with retry/alert cleared (CGLT-877 D-14).
     */
    private void restorePriorDecisionAfterUnusableReply(final Long loanId, final DecisionRow earlier, final Timestamp now,
            final String errorMessage) {
        if (earlier == null || !CreditDecisionLoanData.DECIDED.equals(earlier.requestStatus)) {
            final int failures = (earlier == null ? 0 : earlier.failureCount) + 1;
            final String note = errorMessage == null
                    ? "The engine's reply could not be applied, and there was no prior decision to keep"
                    : errorMessage;
            jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, decision = NULL, score = NULL, "
                    + "error_message = ?, last_attempt_on = ?, failure_count = ?, next_retry_on = NULL, alerted_on = ?, "
                    + "assessment_status = ?, workflow_state = ? WHERE loan_id = ?",
                    CreditDecisionLoanData.FAILED, truncate(note, MAX_NOTE), now, failures, now,
                    CreditDecisionEngineReply.STATUS_FAILED, "BLOCKED_CONFLICT", loanId);
            return;
        }
        jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, decision = ?, score = ?, reason_codes = ?, risk_tier = ?, "
                + "max_exposure = ?, model_version = ?, reply_ms = ?, error_message = ?, request_json = ?, reply_json = ?, "
                + "request_id = ?, last_attempt_on = ?, decision_id = ?, decision_scenario = ?, tranche_number = ?, "
                + "recommended_action = ?, failed_rules_json = ?, passed_rules_json = ?, not_applicable_rules_json = ?, "
                + "deferred_rules_json = ?, failure_reasons_json = ?, missing_fields_json = ?, policy_version = ?, "
                + "decision_timestamp = ?, assessment_status = ?, workflow_state = ?, assessed_currency_code = ?, "
                + "assessed_requested_amount = ?, assessed_previous_loan_amount = ? WHERE loan_id = ?",
                CreditDecisionLoanData.DECIDED, earlier.decision, earlier.score, earlier.reasonCodes, earlier.riskTier,
                earlier.maxExposure, earlier.modelVersion, earlier.replyMs,
                errorMessage == null ? null : truncate(errorMessage, MAX_NOTE), earlier.requestJson, earlier.replyJson, earlier.requestId,
                now, earlier.decisionId, earlier.decisionScenario, earlier.trancheNumber, earlier.recommendedAction,
                earlier.failedRulesJson, earlier.passedRulesJson, earlier.notApplicableRulesJson, earlier.deferredRulesJson,
                earlier.failureReasonsJson, earlier.missingFieldsJson, earlier.policyVersion, earlier.decisionTimestamp,
                earlier.assessmentStatus, earlier.workflowState, earlier.assessedCurrencyCode, earlier.assessedRequestedAmount,
                earlier.assessedPreviousLoanAmount, loanId);
    }

    /** Scoring content without the requestId field, so identical payloads compare equal across resends. */
    static String contentFingerprint(final String requestJson) {
        if (requestJson == null || requestJson.isBlank()) {
            return "";
        }
        try {
            final com.google.gson.JsonObject obj = com.google.gson.JsonParser.parseString(requestJson).getAsJsonObject();
            obj.remove("requestId");
            return GSON.toJson(obj);
        } catch (final RuntimeException e) {
            return requestJson;
        }
    }

    /**
     * CGLT-877 TC-16: persist SENT — dispatch succeeded, final scoring decision not yet applied (or about to be).
     */
    private void markSentWaiting(final Long loanId, final LoanRow loan, final ActiveProfileData profile, final String requestId,
            final String requestJson, final String replyJson, final int replyMs, final Timestamp now,
            final BigDecimal assessedPreviousLoanAmount) {
        jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, profile_id = ?, profile_name = ?, version_no = ?, "
                + "requested_by = ?, requested_on = ?, reply_ms = ?, error_message = NULL, request_json = ?, reply_json = ?, "
                + "request_id = ?, last_attempt_on = ?, next_retry_on = NULL, alerted_on = NULL, workflow_state = ?, "
                + "assessed_currency_code = ?, assessed_requested_amount = ?, assessed_previous_loan_amount = ? WHERE loan_id = ?",
                CreditDecisionLoanData.SENT, profile.getProfileId(), profile.getProfileName(), profile.getVersionNo(), username(), now,
                replyMs, requestJson, replyJson, requestId, now, "AWAITING_DECISION", loan.currencyCode, loan.principalAmount,
                assessedPreviousLoanAmount, loanId);
    }

    /**
     * True when the engine accepted the dispatch but a usable final decision is not available yet (empty 2xx body /
     * explicit wait). Wrong-request replies and unusable completed contracts must stay FAILED — treating them as SENT
     * clears error/retry/alert and leaves a silent wait with no way out (CGLT-877 D-14).
     */
    static boolean awaitingDecision(final String failure) {
        return failure != null && failure.toLowerCase(Locale.ROOT).contains("waiting");
    }

    /**
     * CGLT-877 TC-06: refuse to send when the loan's country/currency does not match the office entity context (mapped
     * currency or country inferred from the office name/hierarchy).
     */
    private String entityContextMismatch(final LoanRow loan) {
        if (loan.officeId == null || loan.currencyCode == null || loan.currencyCode.isBlank()) {
            return null;
        }
        try {
            final List<String> mappedCurrencies = jdbc.query(
                    "SELECT currency_code FROM m_external_organization_mapping WHERE office_id = ? AND active = 1 "
                            + "AND currency_code IS NOT NULL AND TRIM(currency_code) <> ''",
                    (rs, i) -> rs.getString(1), loan.officeId);
            for (final String mapped : mappedCurrencies) {
                if (mapped != null && !mapped.equalsIgnoreCase(loan.currencyCode)) {
                    return "The loan currency " + loan.currencyCode + " does not match the office entity currency " + mapped
                            + " (entityId " + loan.officeId + "). Correct the office or product before sending.";
                }
            }
        } catch (final org.springframework.jdbc.BadSqlGrammarException e) {
            // mapping table may be absent in some test schemas
        }
        final String loanCountry = countryCode(loan.currencyCode);
        final String officeCountry = officeCountry(loan.officeId);
        if (loanCountry != null && officeCountry != null && !loanCountry.equals(officeCountry)) {
            return "The loan country " + loanCountry + " (currency " + loan.currencyCode + ") does not match the office country "
                    + officeCountry + " (entityId " + loan.officeId + "). Correct the office before sending.";
        }
        return null;
    }

    /** Best-effort country from the office name and ancestors in the hierarchy (KE/RW/UG/ET/…). */
    private String officeCountry(final Long officeId) {
        try {
            final List<String> names = jdbc.query(
                    "SELECT o.name FROM m_office o JOIN m_office tip ON tip.id = ? "
                            + "WHERE tip.hierarchy LIKE CONCAT(o.hierarchy, '%') OR o.id = tip.id ORDER BY LENGTH(o.hierarchy)",
                    (rs, i) -> rs.getString(1), officeId);
            for (final String name : names) {
                final String code = countryFromLabel(name);
                if (code != null) {
                    return code;
                }
            }
        } catch (final org.springframework.jdbc.BadSqlGrammarException e) {
            // name column absent in stripped test schemas
        }
        return null;
    }

    static String countryFromLabel(final String label) {
        if (label == null || label.isBlank()) {
            return null;
        }
        final String text = label.toLowerCase(Locale.ROOT);
        if (text.contains("kenya") || text.matches("(?i).*\\bke\\b.*")) {
            return "KE";
        }
        if (text.contains("rwanda") || text.matches("(?i).*\\brw\\b.*")) {
            return "RW";
        }
        if (text.contains("uganda") || text.matches("(?i).*\\bug\\b.*")) {
            return "UG";
        }
        if (text.contains("ethiopia") || text.matches("(?i).*\\bet\\b.*")) {
            return "ET";
        }
        if (text.contains("south sudan") || text.contains("southsudan") || text.matches("(?i).*\\bss\\b.*")) {
            return "SS";
        }
        if (text.contains("chad") || text.matches("(?i).*\\btd\\b.*")) {
            return "TD";
        }
        return null;
    }

    private static String payload(final String requestId, final LoanRow loan, final String profileLabel,
            final CreditDecisionRequestBuilder.Built built) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", requestId);
        // CGLT-878: CBS identifiers so Application data sent associates loan, client, country, entity and product
        payload.put("loanId", loan.id);
        if (loan.clientId != null) {
            payload.put("clientId", loan.clientId);
        }
        payload.put("applicationId", loan.accountNo);
        payload.put("customerId", loan.clientAccountNo);
        final String countryCode = countryCode(loan.currencyCode);
        if (countryCode != null) {
            payload.put("countryCode", countryCode);
        }
        if (loan.officeId != null) {
            payload.put("entityId", loan.officeId);
        }
        payload.put("loanProductId", loan.productId);
        payload.put("loanProductName", loan.productName);
        payload.put("product", loan.productName);
        payload.put("profile", profileLabel);
        payload.put("parameters", built.getParameters());
        return GSON.toJson(payload);
    }

    /** ISO-style country for the loan currency; null when the currency is not one of the decision countries. */
    static String countryCode(final String currencyCode) {
        if (currencyCode == null) {
            return null;
        }
        switch (currencyCode) {
            case "RWF":
                return "RW";
            case "KES":
                return "KE";
            case "ETB":
                return "ET";
            case "SSP":
                return "SS";
            case "XAF":
                return "TD";
            default:
                return null;
        }
    }

    /** When the send that has just failed for the {@code failures}-th time in a row is tried again, or null when it is not. */
    static Timestamp nextRetry(final Timestamp from, final int failures) {
        if (failures < 1 || failures > RETRY_DELAY_MINUTES.length) {
            return null;
        }
        return Timestamp.valueOf(from.toLocalDateTime().plusMinutes(RETRY_DELAY_MINUTES[failures - 1]));
    }

    // ------------------------------------------------------------------ automatic start and rejection

    /**
     * Starts the decision without anyone pressing a button, as the process flow asks: every application whose product is in
     * an active decision profile is scored once its review is accepted. An officer who switched the decision off for the
     * application is respected, and so is an outcome that is already in. When the request cannot be sent, for example the
     * engine is down, it stays where an officer can see it and send it again.
     */
    public void autoStart(final Long loanId) {
        final LoanRow loan = loan(loanId);
        if (!reviewStageOpen(loan)) {
            return;
        }
        final ProductProfileData profile = profiles.profileForProduct(loan.productId);
        if (profile == null || "OFF".equals(profile.getMode()) || profile.getActiveVersionNo() == null) {
            return;
        }
        final DecisionRow row = decision(loanId);
        if (row != null && (!row.required || CreditDecisionLoanData.DECIDED.equals(row.requestStatus))) {
            return;
        }
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        if (row == null) {
            jdbc.update("INSERT INTO m_loan_credit_decision (loan_id, required, flagged_by, flagged_on, verification_status, "
                    + "request_status) VALUES (?, TRUE, ?, ?, ?, ?)", loanId, username(), now,
                    CreditDecisionLoanData.PENDING_VERIFICATION, CreditDecisionLoanData.NOT_SENT);
            event(loanId, CreditDecisionLoanData.EVENT_FLAGGED, "Automatically, because '" + loan.productName + "' is in the decision profile '"
                    + profile.getProfileName() + "'", null, null, null);
        }
        if (row == null || !CreditDecisionLoanData.VERIFIED.equals(row.verificationStatus)) {
            final String note = "Verified automatically when the application review was accepted";
            jdbc.update("UPDATE m_loan_credit_decision SET verification_status = ?, verified_by = ?, verified_on = ?, verification_note = ? "
                    + "WHERE loan_id = ?", CreditDecisionLoanData.VERIFIED, username(), now, note, loanId);
            event(loanId, CreditDecisionLoanData.EVENT_VERIFIED, note, null, null, null);
        }
        try {
            send(loanId);
        } catch (final GeneralPlatformDomainRuleException e) {
            // the reason is already on the application's history, or is shown by its blockers
        }
    }

    /** Keeps on the history what became of the rejection an INELIGIBLE outcome asked for. */
    public void recordRejection(final Long loanId, final boolean rejected, final String detail) {
        event(loanId, rejected ? CreditDecisionLoanData.EVENT_REJECTED : CreditDecisionLoanData.EVENT_FAILED,
                detail == null ? null : truncate(detail, MAX_NOTE), CreditDecisionOutcome.INELIGIBLE, null, null);
    }


    /** Keeps on the history where post-score routing sent an application (GO → last applicable IC, REVIEW → IC Level 1). */
    public void recordRouting(final Long loanId, final String detail) {
        recordRouting(loanId, detail, CreditDecisionOutcome.IC_REVIEW_REQUIRED);
    }

    /** Same as {@link #recordRouting(Long, String)} but records the engine decision that drove the route (e.g. AUTO_APPROVE). */
    public void recordRouting(final Long loanId, final String detail, final String decision) {
        final DecisionRow row = decision(loanId);
        final String withId = detail == null ? null
                : (row != null && row.decisionId != null && !detail.contains(row.decisionId)
                        ? detail + " [decisionId=" + row.decisionId + "]"
                        : detail);
        event(loanId, CreditDecisionLoanData.EVENT_ROUTED, withId == null ? null : truncate(withId, MAX_NOTE), decision,
                row == null ? null : row.score, null);
    }

    /** True when the engine's IC_REVIEW_REQUIRED sends this application through the IC levels. Shadow mode never does. */
    @Transactional(readOnly = true)
    public boolean requiresIcReview(final Long loanId) {
        final DecisionRow row = decision(loanId);
        return row != null && row.required && CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                && CreditDecisionOutcome.IC_REVIEW_REQUIRED.equals(row.decision) && live(loanId);
    }

    /**
     * Kill switch or approved MANUAL_IC override: enter at IC Level 1 and skip delegated-authority level jumps.
     */
    @Transactional(readOnly = true)
    public boolean forcesIcLevelOne(final Long loanId) {
        final DecisionRow row = decision(loanId);
        if (row == null) {
            return false;
        }
        return (row.reasonCodes != null && (CreditDecisionReasonCodes.contains(row.reasonCodes, CreditDecisionReasonCodes.KILL_SWITCH)
                || CreditDecisionReasonCodes.contains(row.reasonCodes, CreditDecisionReasonCodes.EXCEPTION_OVERRIDE_MANUAL_IC)))
                || (row.required && CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                        && CreditDecisionOutcome.AUTO_APPROVE.equals(row.decision) && live(loanId) && killSwitchOn(loanId));
    }

    /** True when this loan currently matches the exception-queue criteria (FAILED / HELD / STUCK / revalidation hold). */
    @Transactional(readOnly = true)
    public boolean isOnExceptionQueue(final Long loanId) {
        final Timestamp now = now();
        final Timestamp stale = staleBefore(profiles.connection(), now);
        final Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM m_loan_credit_decision d JOIN m_loan l ON l.id = d.loan_id "
                        + "WHERE d.loan_id = ? AND d.required = TRUE AND ("
                        + "(l.loan_status_id = ? AND (d.request_status = ? OR d.request_status = ? "
                        + "OR (d.request_status = ? AND d.error_message IS NOT NULL) OR d.send_started_on < ?)) OR ("
                        + REVALIDATION_HOLD_SQL + "))",
                Integer.class, loanId, LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue(), CreditDecisionLoanData.FAILED,
                CreditDecisionLoanData.SENT, CreditDecisionLoanData.NOT_SENT, stale, CreditDecisionLoanData.NOT_SENT);
        return count != null && count > 0;
    }

    /**
     * True when scoring was held for missing profile details (NOT_SENT + error_message) and the application is still in
     * Review Application — the state that can be cleared automatically once bureau or other facts arrive.
     */
    @Transactional(readOnly = true)
    public boolean isHeldForMissingData(final Long loanId) {
        final LoanRow loan = loan(loanId);
        if (!reviewStageOpen(loan)) {
            return false;
        }
        final DecisionRow row = decision(loanId);
        return row != null && row.required && CreditDecisionLoanData.NOT_SENT.equals(row.requestStatus)
                && row.errorMessage != null && !row.errorMessage.isBlank();
    }

    /** The risk tier the engine gave this application, null when it gave none or has not decided. */
    @Transactional(readOnly = true)
    public String riskTier(final Long loanId) {
        final DecisionRow row = decision(loanId);
        return row == null ? null : row.riskTier;
    }

    // ------------------------------------------------------------------ failed scoring: retry and exception queue

    /**
     * Outcome of {@link #retryDue()}: how many were resent vs how many still failed in this run.
     */
    public static final class RetryDueResult {
        private final int sent;
        private final int failed;
        private final List<Throwable> errors;

        public RetryDueResult(final int sent, final int failed, final List<Throwable> errors) {
            this.sent = sent;
            this.failed = failed;
            this.errors = errors;
        }

        public int getSent() {
            return sent;
        }

        public int getFailed() {
            return failed;
        }

        public List<Throwable> getErrors() {
            return errors;
        }
    }

    /**
     * Sends again the requests that failed and whose retry time has come. Run by the scheduled job. Each application is
     * handled on its own, so one that cannot be sent does not hold up the others.
     */
    public RetryDueResult retryDue() {
        final List<Long> due = jdbc.queryForList("SELECT d.loan_id FROM m_loan_credit_decision d WHERE d.required = TRUE AND d.request_status = ? "
                + "AND d.next_retry_on IS NOT NULL AND d.next_retry_on <= ? ORDER BY d.next_retry_on LIMIT " + MAX_EXCEPTIONS, Long.class,
                CreditDecisionLoanData.FAILED, now());
        int sent = 0;
        int failed = 0;
        final List<Throwable> errors = new ArrayList<>();
        for (final Long loanId : due) {
            try {
                send(loanId);
                sent++;
            } catch (final GeneralPlatformDomainRuleException e) {
                if (!sendInProgress(e)) {
                    // the application moved on or can no longer be scored, so stop asking for it and leave the reason on its history
                    jdbc.update("UPDATE m_loan_credit_decision SET next_retry_on = NULL WHERE loan_id = ?", loanId);
                    event(loanId, CreditDecisionLoanData.EVENT_FAILED, truncate("Automatic retry stopped: " + e.getDefaultUserMessage(), MAX_NOTE),
                            null, null, null);
                }
            } catch (final RuntimeException e) {
                // keep going with the rest, this one is tried again at its next turn
                failed++;
                errors.add(e);
                log.warn("Automatic retry of the credit decision for loan {} failed", loanId, e);
            }
        }
        return new RetryDueResult(sent, failed, errors);
    }

    private static boolean sendInProgress(final GeneralPlatformDomainRuleException e) {
        return SEND_IN_PROGRESS_CODE.equals(e.getGlobalisationMessageCode());
    }

    /**
     * Applications waiting for approval whose scoring needs somebody: the engine did not give a usable reply, details are
     * missing, or a send began and never finished. The oldest come first.
     */
    @Transactional(readOnly = true)
    public List<ExceptionData> exceptions() {
        return exceptions(null, null, null, null);
    }

    /**
     * The exception queue narrowed by what the user typed (application, customer or request reference, or customer
     * name), the kind (FAILED, HELD, STUCK or SENT), the reason tag (any tag that applies) and the loan product. Blank
     * filters are ignored.
     */
    @Transactional(readOnly = true)
    public List<ExceptionData> exceptions(final String search, final String kind, final String reason, final Long productId) {
        final String wantedKind = kind == null || kind.isBlank() ? null : kind.trim().toUpperCase(java.util.Locale.ROOT);
        if (wantedKind != null && !java.util.Set
                .of(CreditDecisionLoanData.EXCEPTION_FAILED, CreditDecisionLoanData.EXCEPTION_HELD, CreditDecisionLoanData.EXCEPTION_STUCK,
                        CreditDecisionLoanData.EXCEPTION_SENT)
                .contains(wantedKind)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.exception.filter.kind",
                    "The kind must be FAILED, HELD, STUCK or SENT.");
        }
        final String wantedReason = reason == null || reason.isBlank() ? null : reason.trim().toUpperCase(java.util.Locale.ROOT);
        final List<ExceptionData> all = queue(search == null || search.isBlank() ? null : search.trim(), productId);
        return all.stream().filter(e -> wantedKind == null || wantedKind.equals(e.getKind()))
                .filter(e -> wantedReason == null || e.getReasonCodes().contains(wantedReason)).collect(Collectors.toList());
    }

    private List<ExceptionData> queue(final String search, final Long productId) {
        final Timestamp now = now();
        final Timestamp stale = staleBefore(profiles.connection(), now);
        final OfficeAccessScope scope = context.officeAccessScope();
        final StringBuilder sql = new StringBuilder(
                "SELECT d.loan_id, l.account_no, c.account_no AS client_account_no, p.name AS product_name, d.request_status, "
                        + "d.error_message, d.failure_count, d.last_attempt_on, d.next_retry_on, d.alerted_on, d.request_id, d.send_started_on, "
                        + "o.id AS override_id, o.action AS override_action, o.requested_by AS override_by "
                        + "FROM m_loan_credit_decision d JOIN m_loan l ON l.id = d.loan_id JOIN m_product_loan p ON p.id = l.product_id "
                        + "LEFT JOIN m_client c ON c.id = l.client_id "
                        + "LEFT JOIN m_credit_decision_exception_override o ON o.loan_id = d.loan_id AND o.status = 'PENDING' ");
        final List<Object> args = new ArrayList<>();
        args.add(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue());
        args.add(CreditDecisionLoanData.FAILED);
        args.add(CreditDecisionLoanData.SENT);
        args.add(CreditDecisionLoanData.NOT_SENT);
        args.add(stale);
        args.add(CreditDecisionLoanData.NOT_SENT);
        final StringBuilder where = new StringBuilder(
                "WHERE d.required = TRUE AND ("
                        + "(l.loan_status_id = ? AND (d.request_status = ? OR d.request_status = ? "
                        + "OR (d.request_status = ? AND d.error_message IS NOT NULL) OR d.send_started_on < ?)) OR ("
                        + REVALIDATION_HOLD_SQL + ")) ");
        if (!scope.covers(".")) {
            final OfficeAccessPredicate access = scope.predicate("co.hierarchy", "go.hierarchy");
            sql.append("LEFT JOIN m_office co ON co.id = c.office_id LEFT JOIN m_group g ON g.id = l.group_id "
                    + "LEFT JOIN m_office go ON go.id = g.office_id ");
            where.append("AND (").append(access.getSql()).append(") ");
            for (final Object arg : access.getArguments()) {
                args.add(arg);
            }
        }
        if (search != null) {
            final String like = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append("AND (l.account_no LIKE ? OR c.account_no LIKE ? OR c.display_name LIKE ? OR d.request_id LIKE ?) ");
            for (int i = 0; i < 4; i++) {
                args.add(like);
            }
        }
        if (productId != null) {
            where.append("AND l.product_id = ? ");
            args.add(productId);
        }
        sql.append(where).append("ORDER BY COALESCE(d.last_attempt_on, d.send_started_on) ASC, d.loan_id ASC LIMIT ")
                .append(MAX_EXCEPTIONS);
        return jdbc.query(sql.toString(),
                (rs, i) -> {
                    final Timestamp claimed = rs.getTimestamp("send_started_on");
                    final String status = rs.getString("request_status");
                    final String kind;
                    final String message;
                    if (claimed != null && claimed.before(stale)) {
                        kind = CreditDecisionLoanData.EXCEPTION_STUCK;
                        message = "A send began and never finished. It can be sent again.";
                    } else if (CreditDecisionLoanData.FAILED.equals(status)) {
                        kind = CreditDecisionLoanData.EXCEPTION_FAILED;
                        message = rs.getString("error_message");
                    } else if (CreditDecisionLoanData.SENT.equals(status)) {
                        kind = CreditDecisionLoanData.EXCEPTION_SENT;
                        message = "Sent to the decision engine and waiting for a scoring decision.";
                    } else {
                        kind = CreditDecisionLoanData.EXCEPTION_HELD;
                        message = rs.getString("error_message");
                    }
                    return ExceptionData.builder().loanId(rs.getLong("loan_id")).applicationRef(rs.getString("account_no"))
                            .customerRef(rs.getString("client_account_no")).productName(rs.getString("product_name")).kind(kind)
                            .message(message).failureCount(rs.getInt("failure_count")).lastAttemptOn(iso(rs.getTimestamp("last_attempt_on")))
                            .nextRetryOn(iso(rs.getTimestamp("next_retry_on"))).alertedOn(iso(rs.getTimestamp("alerted_on")))
                            .requestId(rs.getString("request_id")).reasonCode(CreditDecisionReasonCodes.forException(kind, message))
                            .reasonCodes(CreditDecisionReasonCodes.allForException(kind, message))
                            .pendingOverrideId((Long) rs.getObject("override_id")).pendingOverrideAction(rs.getString("override_action"))
                            .pendingOverrideBy(rs.getString("override_by")).build();
                },
                args.toArray());
    }

    /**
     * Clears the exception state and records IC_REVIEW_REQUIRED so the application enters manual IC Level 1.
     * Only valid for loans currently on the exception queue; never rewrites a final AUTO_APPROVE / INELIGIBLE outcome.
     */
    @Transactional
    public void forceManualIc(final Long loanId, final String note) {
        if (!isOnExceptionQueue(loanId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.exception.override.not.eligible",
                    "Manual IC can only be applied to applications on the exception queue.");
        }
        final DecisionRow row = decision(loanId);
        if (row != null && CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                && (CreditDecisionOutcome.AUTO_APPROVE.equals(row.decision) || CreditDecisionOutcome.INELIGIBLE.equals(row.decision))) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.exception.override.outcome.final",
                    "This application already has a final credit decision and cannot be forced to manual IC.");
        }
        final Timestamp now = Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
        final String reason = appendReason(row == null ? null : row.reasonCodes, CreditDecisionReasonCodes.EXCEPTION_OVERRIDE_MANUAL_IC);
        jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, decision = ?, reason_codes = ?, "
                + "error_message = NULL, failure_count = 0, next_retry_on = NULL, alerted_on = NULL, send_started_on = NULL, "
                + "last_attempt_on = ? WHERE loan_id = ?",
                CreditDecisionLoanData.DECIDED, CreditDecisionOutcome.IC_REVIEW_REQUIRED, reason, now, loanId);
        event(loanId, CreditDecisionLoanData.EVENT_ROUTED,
                truncate("Exception override MANUAL_IC approved — forced IC Level 1"
                        + (note == null || note.isBlank() ? "" : ": " + note), MAX_NOTE),
                CreditDecisionOutcome.IC_REVIEW_REQUIRED, null, null);
    }

    private static String appendReason(final String existing, final String tag) {
        if (existing == null || existing.isBlank()) {
            return tag;
        }
        if (CreditDecisionReasonCodes.contains(existing, tag)) {
            return existing;
        }
        return existing + "," + tag;
    }

    public void recordOverrideEvent(final Long loanId, final String detail) {
        event(loanId, CreditDecisionLoanData.EVENT_ROUTED, detail == null ? null : truncate(detail, MAX_NOTE), null, null, null);
    }

    // ------------------------------------------------------------------ history

    /** What was done to this application's decision, newest first. */
    @Transactional(readOnly = true)
    public List<EventData> history(final Long loanId) {
        assertAccess(loanId); // not found for an unknown loan, refused outside the user's offices
        return jdbc.query("SELECT id, event_type, actor, occurred_on, detail, decision, score, log_id FROM m_loan_credit_decision_event "
                + "WHERE loan_id = ? ORDER BY occurred_on DESC, id DESC",
                (rs, i) -> EventData.builder().id(rs.getLong("id")).eventType(rs.getString("event_type")).actor(rs.getString("actor"))
                        .occurredOn(iso(rs.getTimestamp("occurred_on"))).detail(rs.getString("detail")).decision(rs.getString("decision"))
                        .score(rs.getBigDecimal("score")).logId((Long) rs.getObject("log_id")).build(),
                loanId);
    }

    private void event(final Long loanId, final String type, final String detail, final String decision, final BigDecimal score,
            final Long logId) {
        jdbc.update("INSERT INTO m_loan_credit_decision_event (loan_id, event_type, actor, occurred_on, detail, decision, score, log_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", loanId, type, username(), Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem()),
                detail, decision, score, logId);
    }

    /**
     * Snapshot for async outcome listeners. Returns null when the publishing thread has no usable tenant/business-date
     * context (unit tests) so send itself does not fail.
     */
    private static org.apache.fineract.infrastructure.core.domain.FineractContext publisherFineractContext() {
        try {
            if (ThreadLocalContextUtil.getTenant() == null) {
                return null;
            }
            return ThreadLocalContextUtil.getContext();
        } catch (final RuntimeException ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ approval

    /**
     * Refuses to approve an application that needs an automated credit decision until the engine has replied. Only a
     * profile in Live mode holds approval back. In Shadow mode the engine is consulted but nothing waits for it.
     */
    @Transactional(readOnly = true)
    public void assertOutcomeReceived(final Long loanId) {
        assertOutcomeReceived(loanId, "approved");
        assertNotIneligible(loanId, "approved");
    }

    /**
     * An INELIGIBLE outcome is the engine's last word in a Live profile: the application can only be rejected, so every step
     * that moves it forward is refused. Shadow mode never holds an application back.
     */
    @Transactional(readOnly = true)
    public void assertNotIneligible(final Long loanId, final String action) {
        final DecisionRow row = decision(loanId);
        if (row == null || !row.required || !CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                || !CreditDecisionOutcome.INELIGIBLE.equals(row.decision) || !live(loanId)) {
            return;
        }
        throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.ineligible",
                "The decision engine found this application INELIGIBLE, so it cannot be " + action + ". The application can only be rejected.");
    }

    /**
     * Prepare and sign contract is reached after IC review for both GO and REVIEW outcomes. An INELIGIBLE application never
     * does. Shadow mode never holds the contract.
     */
    @Transactional
    public void assertContractAllowed(final Long loanId, final String action) {
        if (!revalidateAutomation(loanId)) {
            // holdForRevalidation already committed in REQUIRES_NEW; refuse without relying on assertOutcomeReceived
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.revalidation.held",
                    "Pre-approval revalidation failed for this application, so it cannot be " + action
                            + ". The automated decision was withdrawn onto the exception queue.");
        }
        final DecisionRow row = decision(loanId);
        if (row == null || !row.required || !live(loanId)) {
            return;
        }
        assertOutcomeReceived(loanId, action);
        assertNotIneligible(loanId, action);
        final LoanRow loan = loan(loanId);
        if (!contractOpen(row.decision, loan.nextDecisionState)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.ic.review.required",
                    "This application still needs IC review before it can be " + action + ".");
        }
    }

    /**
     * Before an AUTO_APPROVE outcome is used for GO routing or contract checks, re-check that the application is still
     * waiting for approval, that other open loans stay within the policy concurrent limit, and that arrears on those loans
     * stay within the policy tolerance. On failure the AUTO_APPROVE is withdrawn onto the exception queue so automation
     * stops.
     *
     * @return true when automation may continue (or there is nothing to revalidate); false when the outcome was held
     */
    @Transactional
    public boolean revalidateAutomation(final Long loanId) {
        final DecisionRow row = decision(loanId);
        if (row == null || !row.required || !CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                || !CreditDecisionOutcome.AUTO_APPROVE.equals(row.decision) || !live(loanId)) {
            return true;
        }
        final LoanRow loan = loan(loanId);
        final RevalidationFailure failure = automationFailure(loan);
        if (failure == null) {
            return true;
        }
        holdForRevalidation(loanId, loan, row, failure.code, failure.message);
        return false;
    }

    /**
     * True when LIVE AUTO_APPROVE is still in force after FR-03 revalidation. Used by tests and callers that previously
     * skipped IC; CGLT-876 routes GO to the last IC level via {@link #routesToLastIcReview} instead of skipping IC.
     */
    @Transactional
    public boolean bypassesIcReview(final Long loanId) {
        if (!revalidateAutomation(loanId)) {
            return false;
        }
        final DecisionRow row = decision(loanId);
        return row != null && row.required && CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                && CreditDecisionOutcome.AUTO_APPROVE.equals(row.decision) && live(loanId);
    }

    /**
     * True when a LIVE AUTO_APPROVE (GO) outcome should enter at the last configured IC review level after Due Diligence
     * (CGLT-876). Shadow mode never routes this way. Does not approve the loan — the last IC review remains mandatory.
     * Revalidates first so a failed FR-03 recheck cannot still look like GO routing (CGLT-876 D-11).
     */
    @Transactional
    public boolean routesToLastIcReview(final Long loanId) {
        if (!revalidateAutomation(loanId)) {
            return false;
        }
        final DecisionRow row = decision(loanId);
        return row != null && row.required && CreditDecisionLoanData.DECIDED.equals(row.requestStatus)
                && CreditDecisionOutcome.AUTO_APPROVE.equals(row.decision) && live(loanId) && !killSwitchOn(loanId);
    }

    /**
     * True when a kill switch that covers this loan (global, its currency or its product) is on right now. A GO that
     * was decided before the switch was turned on is not trusted at Due Diligence: it enters IC Level 1 like any other
     * application the switch covers (CGLT-849 D-01).
     */
    private boolean killSwitchOn(final Long loanId) {
        final LoanRow loan = loan(loanId);
        return killSwitch.evaluate(loan.currencyCode, loan.productId).isKilled();
    }

    /** The same hold, worded for the step that is being refused, for example "approved" or "moved to Due Diligence". */
    @Transactional(readOnly = true)
    public void assertOutcomeReceived(final Long loanId, final String action) {
        final List<Boolean> required = jdbc.queryForList(
                "SELECT required FROM m_loan_credit_decision WHERE loan_id = ? AND request_status <> ?", Boolean.class, loanId,
                CreditDecisionLoanData.DECIDED);
        if (required.isEmpty() || !Boolean.TRUE.equals(required.get(0))) {
            return;
        }
        final LoanDecisionData status = status(loanId);
        if (status.isBlocksApproval()) {
            final boolean verified = CreditDecisionLoanData.VERIFIED.equals(status.getVerificationStatus());
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.outcome.required",
                    "This application needs an automated credit decision before it can be " + action + ". "
                            + (verified ? "Send the request to the decision engine and wait for its reply."
                                    : "Verify the application details, then send the request to the decision engine."));
        }
    }

    // ------------------------------------------------------------------ rules the loan stages rely on

    /** Whether this application was set to need an automated credit decision. */
    @Transactional(readOnly = true)
    public boolean isRequired(final Long loanId) {
        final DecisionRow row = decision(loanId);
        return row != null && row.required;
    }

    /**
     * In a Live profile GO (AUTO_APPROVE) and REVIEW (IC_REVIEW_REQUIRED) both go through IC review — last level and Level 1
     * respectively (CGLT-876). An ineligible application can only be rejected.
     */
    @Transactional(readOnly = true)
    public void assertIcReviewAllowed(final Long loanId) {
        final DecisionRow row = decision(loanId);
        if (row == null || !row.required || !live(loanId)) {
            return;
        }
        assertOutcomeReceived(loanId, "put through IC review");
        assertNotIneligible(loanId, "put through IC review");
        if (!icReviewOpen(row.decision)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.ic.review.not.allowed",
                    "IC review is not allowed for this application because the decision engine returned " + row.decision + ".");
        }
    }

    /**
     * Once the engine has given its outcome, the application review cannot be returned: that would throw away the
     * review the outcome was given for. Re-open the verification first, which clears the outcome.
     */
    @Transactional(readOnly = true)
    public void assertReviewCanBeReturned(final Long loanId) {
        final DecisionRow row = decision(loanId);
        if (row != null && row.required && CreditDecisionLoanData.DECIDED.equals(row.requestStatus)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.review.cannot.be.returned",
                    "The decision engine has already given its outcome for this application, so the application review cannot be "
                            + "returned. Re-open the verification first, which clears the outcome.");
        }
    }

    // ------------------------------------------------------------------ helpers

    private List<String> blockers(final LoanRow loan, final ProductProfileData profile, final DecisionRow row) {
        return blockers(loan, profile, row, false);
    }

    /** {@code ownClaim} is true while the caller holds the send claim itself, which then is not a reason to wait. */
    private List<String> blockers(final LoanRow loan, final ProductProfileData profile, final DecisionRow row, final boolean ownClaim) {
        final List<String> out = new ArrayList<>();
        if (!LoanStatus.fromInt(loan.statusId).isSubmittedAndPendingApproval()) {
            out.add(CreditDecisionLoanData.BLOCKER_LOAN_NOT_PENDING);
        } else if (!sendStageOpen(loan)) {
            out.add(CreditDecisionLoanData.BLOCKER_NOT_IN_REVIEW);
        }
        // an application that needs IC review can be asked again while still in review, AUTO_APPROVE and INELIGIBLE are final
        if (CreditDecisionLoanData.DECIDED.equals(row.requestStatus) && !CreditDecisionOutcome.IC_REVIEW_REQUIRED.equals(row.decision)) {
            out.add(CreditDecisionLoanData.BLOCKER_OUTCOME_FINAL);
        }
        if (!CreditDecisionLoanData.VERIFIED.equals(row.verificationStatus)) {
            out.add(CreditDecisionLoanData.BLOCKER_PENDING_VERIFICATION);
        }
        if (profile == null || "OFF".equals(profile.getMode())) {
            out.add(CreditDecisionLoanData.BLOCKER_PROFILE_OFF);
        } else if (profile.getActiveVersionNo() == null) {
            out.add(CreditDecisionLoanData.BLOCKER_NO_ACTIVE_VERSION);
        }
        final ConnectionData connection = profiles.connection();
        if (!connection.isEnabled() || connection.getEndpointUrl() == null || connection.getEndpointUrl().isBlank()) {
            out.add(CreditDecisionLoanData.BLOCKER_ENGINE_NOT_CONNECTED);
        }
        if (!ownClaim && row.sendStartedOn != null && row.sendStartedOn.after(staleBefore(connection, now()))) {
            out.add(CreditDecisionLoanData.BLOCKER_SEND_IN_PROGRESS);
        }
        return out;
    }

    static String describe(final String blocker) {
        switch (blocker) {
            case CreditDecisionLoanData.BLOCKER_NOT_REQUIRED:
                return "This application is not flagged for an automated credit decision.";
            case CreditDecisionLoanData.BLOCKER_LOAN_NOT_PENDING:
                return "The request can only be sent while the application is waiting for approval.";
            case CreditDecisionLoanData.BLOCKER_NOT_IN_REVIEW:
                return "The request can only be sent while the application is in the Review Application stage.";
            case CreditDecisionLoanData.BLOCKER_OUTCOME_FINAL:
                return "The decision engine has given a final outcome for this application. Only IC_REVIEW_REQUIRED can be sent again.";
            case CreditDecisionLoanData.BLOCKER_PENDING_VERIFICATION:
                return "Verify the application details before sending the request.";
            case CreditDecisionLoanData.BLOCKER_PROFILE_OFF:
                return "The decision profile for this product is switched off.";
            case CreditDecisionLoanData.BLOCKER_NO_ACTIVE_VERSION:
                return "The decision profile for this product has no approved version yet.";
            case CreditDecisionLoanData.BLOCKER_ENGINE_NOT_CONNECTED:
                return "The decision engine connection is switched off or has no address.";
            case CreditDecisionLoanData.BLOCKER_SEND_IN_PROGRESS:
                return "A request for this application is already being sent to the decision engine. Wait for its reply.";
            default:
                return "The request cannot be sent right now.";
        }
    }

    private static String label(final String key) {
        final CatalogueItem item = CreditDecisionCatalogue.find(key);
        return item == null ? key : item.getLabel();
    }

    private static LogEntryData entry(final LoanRow loan, final ActiveProfileData profile, final String status,
            final String decision, final BigDecimal score, final String reasonCodes, final Integer replyMs, final String nextStep,
            final String requestJson, final String replyJson) {
        final LogEntryData entry = new LogEntryData();
        entry.setApplicationRef(loan.accountNo);
        entry.setLoanId(loan.id);
        entry.setCustomerRef(loan.clientAccountNo);
        entry.setProfileId(profile.getProfileId());
        entry.setProfileName(profile.getProfileName());
        entry.setVersionNo(profile.getVersionNo());
        entry.setMode(profile.getMode());
        entry.setProvider(profile.getProvider());
        entry.setStatus(status);
        entry.setDecision(decision);
        entry.setScore(score);
        entry.setReasonCodes(reasonCodes);
        entry.setReplyMs(replyMs);
        entry.setNextStep(nextStep);
        entry.setRequestJson(requestJson);
        entry.setReplyJson(replyJson);
        return entry;
    }

    /** Copies the engine's 16-parameter contract and the workflow state onto a log entry. */
    private static void applyReplyContract(final LogEntryData entry, final CreditDecisionEngineReply reply, final String workflowState) {
        entry.setDecisionId(reply.getDecisionId());
        entry.setDecisionScenario(reply.getDecisionScenario());
        entry.setTrancheNumber(reply.getTrancheNumber());
        entry.setRecommendedAction(reply.getRecommendedAction());
        entry.setFailedRulesJson(reply.getFailedRulesJson());
        entry.setPassedRulesJson(reply.getPassedRulesJson());
        entry.setNotApplicableRulesJson(reply.getNotApplicableRulesJson());
        entry.setDeferredRulesJson(reply.getDeferredRulesJson());
        entry.setFailureReasonsJson(reply.getFailureReasonsJson());
        entry.setMissingFieldsJson(reply.getMissingFieldsJson());
        entry.setPolicyVersion(reply.getPolicyVersion());
        entry.setDecisionTimestamp(reply.getDecisionTimestamp());
        entry.setDecisionDate(CreditDecisionEngineReply.decisionDateOf(reply.getDecisionTimestamp()));
        entry.setAssessmentStatus(reply.getAssessmentStatus());
        entry.setWorkflowState(workflowState);
    }

    private static String joinCodes(final String codes, final String extra) {
        if (extra == null) {
            return codes;
        }
        return codes == null || codes.isBlank() ? extra : codes + "," + extra;
    }

    private void requirePendingApproval(final LoanRow loan) {
        if (!LoanStatus.fromInt(loan.statusId).isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.not.pending",
                    "This can only be changed while the application is waiting for approval.");
        }
    }

    /** The flag can be set from the day the application is made until Review Application is done. */
    private void requireFlagStageOpen(final LoanRow loan) {
        requirePendingApproval(loan);
        if (!flagStageOpen(loan)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.review.stage.over",
                    "This can no longer be changed because the application is past the Review Application stage.");
        }
    }

    /** Verifying, re-opening and sending belong to the Review Application stage. */
    private void requireReviewStage(final LoanRow loan) {
        requirePendingApproval(loan);
        if (!reviewStageOpen(loan)) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.not.in.review",
                    "The automated credit decision is handled while the application is in the Review Application stage. "
                            + (loan.decisionState == null ? "Accept the application review first."
                                    : "This application is already past that stage."));
        }
    }

    private boolean outcomeGiven(final Long loanId) {
        final DecisionRow row = decision(loanId);
        return row != null && CreditDecisionLoanData.DECIDED.equals(row.requestStatus);
    }

    private boolean flagStageOpen(final LoanRow loan) {
        return LoanStatus.fromInt(loan.statusId).isSubmittedAndPendingApproval()
                && (!extendedLifecycle() || loan.decisionState == null
                        || LoanDecisionState.fromInt(loan.decisionState).isReviewApplication());
    }

    /** The request is sent from the Review Application stage, because the outcome decides which stage comes next. */
    private boolean sendStageOpen(final LoanRow loan) {
        return reviewStageOpen(loan);
    }

    private boolean reviewStageOpen(final LoanRow loan) {
        return LoanStatus.fromInt(loan.statusId).isSubmittedAndPendingApproval()
                && (!extendedLifecycle() || LoanDecisionState.REVIEW_APPLICATION.getValue().equals(loan.decisionState));
    }

    private boolean extendedLifecycle() {
        final List<Boolean> rows = jdbc.queryForList("SELECT enabled FROM c_configuration WHERE name = ?", Boolean.class, EXTENDED_LIFECYCLE);
        return !rows.isEmpty() && Boolean.TRUE.equals(rows.get(0));
    }

    private void requireFlagged(final Long loanId) {
        final DecisionRow row = decision(loanId);
        if (row == null || !row.required) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.loan.not.flagged",
                    "This application is not flagged for an automated credit decision.");
        }
    }

    private static Timestamp now() {
        return Timestamp.valueOf(DateUtils.getLocalDateTimeOfSystem());
    }

    private String username() {
        return context.authenticatedUser().getUsername();
    }

    private static String truncate(final String text, final int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static String iso(final Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().toString();
    }

    /**
     * Uses the offices the user is allowed to act in (the same scope the rest of the platform applies, which includes
     * multi-office users). Fails closed: a loan with no office, or a user with no office scope, is refused.
     */
    private void enforceBranchAccess(final LoanRow loan) {
        if (!context.officeAccessScope().covers(loan.officeHierarchy)) {
            throw new NoAuthorizationException("User has no authority over the credit decision for loan " + loan.id);
        }
    }

    private BigDecimal previousLoanAmount(final Long clientId, final Long currentLoanId) {
        if (clientId == null) {
            return null;
        }
        final List<BigDecimal> rows = jdbc.query(
                "SELECT principal_amount FROM m_loan WHERE client_id = ? AND id <> ? AND loan_status_id IN (300, 600, 601, 602, 700) "
                        + "ORDER BY COALESCE(disbursedon_date, submittedon_date) DESC, id DESC LIMIT 1",
                (rs, i) -> rs.getBigDecimal("principal_amount"), clientId, currentLoanId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private PriorAssessmentData latestCompletedAssessment(final Long loanId) {
        final List<PriorAssessmentData> rows = jdbc.query(
                "SELECT id, decision_id, request_id, decision, recommended_action, assessment_status, policy_version, "
                        + "decision_timestamp, created_on, failed_rules_json, passed_rules_json, not_applicable_rules_json, "
                        + "deferred_rules_json, failure_reasons_json, missing_fields_json FROM m_credit_decision_log WHERE loan_id = ? "
                        + "AND status = 'DECIDED' AND (assessment_status IS NULL OR assessment_status = 'COMPLETED') "
                        + "ORDER BY created_on DESC, id DESC LIMIT 1",
                (rs, i) -> PriorAssessmentData.builder().logId(rs.getLong("id")).decisionId(rs.getString("decision_id"))
                        .requestId(rs.getString("request_id")).decision(rs.getString("decision"))
                        .recommendedAction(rs.getString("recommended_action")).assessmentStatus(rs.getString("assessment_status"))
                        .policyVersion(rs.getString("policy_version")).decisionTimestamp(rs.getString("decision_timestamp"))
                        .createdOn(iso(rs.getTimestamp("created_on"))).failedRulesJson(rs.getString("failed_rules_json"))
                        .passedRulesJson(rs.getString("passed_rules_json"))
                        .notApplicableRulesJson(rs.getString("not_applicable_rules_json"))
                        .deferredRulesJson(rs.getString("deferred_rules_json"))
                        .failureReasonsJson(rs.getString("failure_reasons_json"))
                        .missingFieldsJson(rs.getString("missing_fields_json")).build(),
                loanId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private LoanRow loan(final Long loanId) {
        final List<LoanRow> rows = jdbc.query(
                "SELECT l.id, l.account_no, l.product_id, l.loan_status_id, l.loan_decision_state, l.currency_code, "
                        + "COALESCE(l.principal_amount, l.principal_amount_proposed) AS principal_amount, l.client_id, "
                        + "p.name AS product_name, c.account_no AS client_account_no, "
                        + "COALESCE(l.office_id, c.office_id) AS office_id, "
                        + "COALESCE(co.hierarchy, go.hierarchy) AS office_hierarchy, "
                        + "d.next_loan_ic_review_decision_state AS next_decision_state "
                        + "FROM m_loan l JOIN m_product_loan p ON p.id = l.product_id "
                        + "LEFT JOIN m_loan_decision d ON d.loan_id = l.id "
                        + "LEFT JOIN m_client c ON c.id = l.client_id LEFT JOIN m_office co ON co.id = c.office_id "
                        + "LEFT JOIN m_group g ON g.id = l.group_id LEFT JOIN m_office go ON go.id = g.office_id "
                        + "WHERE l.id = ?",
                (rs, i) -> new LoanRow(rs.getLong("id"), rs.getString("account_no"), rs.getLong("product_id"), rs.getInt("loan_status_id"),
                        (Integer) rs.getObject("loan_decision_state"), (Integer) rs.getObject("next_decision_state"),
                        rs.getString("product_name"), rs.getString("client_account_no"), rs.getString("currency_code"),
                        rs.getBigDecimal("principal_amount"), (Long) rs.getObject("client_id"), (Long) rs.getObject("office_id"),
                        rs.getString("office_hierarchy")),
                loanId);
        if (rows.isEmpty()) {
            throw new LoanNotFoundException(loanId);
        }
        return rows.get(0);
    }

    private boolean live(final ProductProfileData profile) {
        return profile != null && "LIVE".equals(profile.getMode());
    }

    private boolean live(final Long loanId) {
        return live(profiles.profileForProduct(loan(loanId).productId));
    }

    /**
     * Contract opens only after the last applicable IC has signed and set next stage to Prepare and sign contract
     * (CGLT-876 D-02). Parking at a bypassed IC state must not open the contract.
     */
    private static boolean contractOpen(final String decision, final Integer nextDecisionState) {
        return icReviewOpen(decision) && LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue().equals(nextDecisionState);
    }

    private static boolean icReviewOpen(final String decision) {
        return CreditDecisionOutcome.AUTO_APPROVE.equals(decision) || CreditDecisionOutcome.IC_REVIEW_REQUIRED.equals(decision);
    }

    private static String nextStep(final String decision, final boolean live) {
        if (!live) {
            return "Recorded only: the profile is in Shadow mode";
        }
        switch (decision) {
            case CreditDecisionOutcome.AUTO_APPROVE:
                return "Await Due Diligence; then route to the last applicable IC review level";
            case CreditDecisionOutcome.INELIGIBLE:
                return "The application is rejected";
            default:
                // CGLT-876: REVIEW enters at IC Level 1; do not claim Due Diligence is already complete at reply time.
                return "Await Due Diligence; then route to IC Level 1";
        }
    }

    private RevalidationFailure automationFailure(final LoanRow loan) {
        if (!LoanStatus.fromInt(loan.statusId).isSubmittedAndPendingApproval()) {
            return new RevalidationFailure(CreditDecisionReasonCodes.REVALIDATION_STATUS_CHANGED,
                    "Pre-approval revalidation failed: the application is no longer waiting for approval (status changed).");
        }
        final ActiveProfileData profile = profiles.activeForProduct(loan.productId);
        final BigDecimal maxConcurrent = policyValue(profile, CreditDecisionPolicy.MAX_CONCURRENT_LOANS);
        if (maxConcurrent != null && loan.clientId != null) {
            final Long open = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM m_loan WHERE client_id = ? AND id <> ? AND loan_status_id = ?", Long.class, loan.clientId,
                    loan.id, LoanStatus.ACTIVE.getValue());
            if (open != null && open > maxConcurrent.longValue()) {
                return new RevalidationFailure(CreditDecisionReasonCodes.REVALIDATION_CONCURRENT_LOANS,
                        "Pre-approval revalidation failed: the client has " + open + " other open loan(s); the policy allows at most "
                                + maxConcurrent.longValue() + ".");
            }
        }
        final BigDecimal arrearsTolerance = policyValue(profile, CreditDecisionPolicy.ARREARS_TOLERANCE);
        if (arrearsTolerance != null && loan.clientId != null) {
            final BigDecimal arrears = jdbc.queryForObject(
                    "SELECT COALESCE(SUM(a.total_overdue_derived), 0) FROM m_loan_arrears_aging a JOIN m_loan l ON l.id = a.loan_id "
                            + "WHERE l.client_id = ? AND l.id <> ? AND l.loan_status_id = ?",
                    BigDecimal.class, loan.clientId, loan.id, LoanStatus.ACTIVE.getValue());
            if (arrears != null && arrears.compareTo(arrearsTolerance) > 0) {
                return new RevalidationFailure(CreditDecisionReasonCodes.REVALIDATION_ARREARS,
                        "Pre-approval revalidation failed: arrears on other open loans are " + arrears.toPlainString()
                                + "; the policy tolerates at most " + arrearsTolerance.toPlainString() + ".");
            }
        }
        return null;
    }

    private static BigDecimal policyValue(final ActiveProfileData profile, final String key) {
        if (profile == null || profile.getPolicy() == null) {
            return null;
        }
        for (final EffectiveRuleData rule : profile.getPolicy()) {
            if (key.equals(rule.getKey())) {
                return rule.getValue();
            }
        }
        return null;
    }

    private void holdForRevalidation(final Long loanId, final LoanRow loan, final DecisionRow earlier, final String code,
            final String message) {
        // REQUIRES_NEW so Prepare-and-sign-contract's outer @Transactional rollback cannot undo the exception-queue hold.
        final TransactionTemplate independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.executeWithoutResult(status -> persistRevalidationHold(loanId, loan, earlier, code, message));
    }

    /**
     * CGLT-876 D-08: when GO cannot resolve an IC level, withdraw the automated decision onto the exception queue so an
     * officer can fix matrix/config and send again — instead of leaving the loan half-routed with no IC path.
     */
    public void holdForUnresolvedIcLevel(final Long loanId, final String message) {
        final DecisionRow earlier = decision(loanId);
        if (earlier == null) {
            return;
        }
        final LoanRow loan = loan(loanId);
        final TransactionTemplate independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.executeWithoutResult(
                status -> persistRevalidationHold(loanId, loan, earlier, CreditDecisionReasonCodes.IC_LEVEL_UNRESOLVED, message));
    }

    private void persistRevalidationHold(final Long loanId, final LoanRow loan, final DecisionRow earlier, final String code,
            final String message) {
        final Timestamp now = now();
        final ActiveProfileData profile = profiles.activeForProduct(loan.productId);
        final String reasons = appendReason(earlier.reasonCodes, code);
        // NOT_SENT + error_message matches the exception-queue HELD criteria used for missing-data holds.
        // Clear request_id / decision_id so the next Send is a fresh assessment (CGLT-877 D-16: reusing them collides
        // with the prior log decision and every Send fails as "first reply still stands" with no current decision).
        jdbc.update("UPDATE m_loan_credit_decision SET request_status = ?, decision = NULL, score = NULL, reason_codes = ?, "
                + "error_message = ?, last_attempt_on = ?, next_retry_on = NULL, alerted_on = ?, send_started_on = NULL, "
                + "request_id = NULL, decision_id = NULL WHERE loan_id = ?",
                CreditDecisionLoanData.NOT_SENT, reasons, truncate(message, MAX_NOTE), now, now, loanId);
        final LogEntryData held = entry(loan, profile, "HELD", null, null, reasons, null,
                CreditDecisionReasonCodes.IC_LEVEL_UNRESOLVED.equals(code) ? "IC level unresolved - fix matrix/config and send again"
                        : "Revalidation failed - fix the issue and send again",
                earlier.requestJson, earlier.replyJson);
        held.setRequestId(earlier.requestId);
        final Long logId = profiles.recordLog(held);
        event(loanId, CreditDecisionLoanData.EVENT_HELD, truncate(message, MAX_NOTE), null, null, logId);
    }

    private static final class RevalidationFailure {

        private final String code;
        private final String message;

        private RevalidationFailure(final String code, final String message) {
            this.code = code;
            this.message = message;
        }
    }

    private DecisionRow decision(final Long loanId) {
        final List<DecisionRow> rows = jdbc.query("SELECT * FROM m_loan_credit_decision WHERE loan_id = ?",
                (rs, i) -> new DecisionRow(rs.getBoolean("required"), rs.getString("verification_status"), rs.getString("verified_by"),
                        iso(rs.getTimestamp("verified_on")), rs.getString("verification_note"), rs.getString("request_status"),
                        rs.getString("requested_by"), iso(rs.getTimestamp("requested_on")), rs.getString("decision"),
                        rs.getBigDecimal("score"), rs.getString("reason_codes"), rs.getString("risk_tier"), rs.getBigDecimal("max_exposure"),
                        rs.getString("model_version"), (Integer) rs.getObject("reply_ms"),
                        rs.getString("error_message"), rs.getString("profile_name"), (Integer) rs.getObject("version_no"),
                        rs.getString("request_json"), rs.getString("reply_json"), rs.getString("request_id"), rs.getInt("failure_count"),
                        rs.getTimestamp("send_started_on"), rs.getTimestamp("next_retry_on"), rs.getTimestamp("alerted_on"),
                        rs.getString("decision_id"), rs.getString("decision_scenario"), (Integer) rs.getObject("tranche_number"),
                        rs.getString("recommended_action"), rs.getString("failed_rules_json"), rs.getString("passed_rules_json"),
                        rs.getString("not_applicable_rules_json"), rs.getString("deferred_rules_json"),
                        rs.getString("failure_reasons_json"), rs.getString("missing_fields_json"), rs.getString("policy_version"),
                        rs.getString("decision_timestamp"), rs.getString("assessment_status"), rs.getString("workflow_state"),
                        rs.getString("assessed_currency_code"), rs.getBigDecimal("assessed_requested_amount"),
                        rs.getBigDecimal("assessed_previous_loan_amount")),
                loanId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static final class LoanRow {

        final long id;
        final String accountNo;
        final Long clientId;
        final long productId;
        final int statusId;
        final Integer decisionState;
        /** Next IC / contract stage from m_loan_decision; used to gate Prepare and sign contract (CGLT-876). */
        final Integer nextDecisionState;
        final String productName;
        final String clientAccountNo;
        final String currencyCode;
        final BigDecimal principalAmount;
        final Long officeId;
        final String officeHierarchy;

        LoanRow(final long id, final String accountNo, final long productId, final int statusId, final Integer decisionState,
                final Integer nextDecisionState, final String productName, final String clientAccountNo, final String currencyCode,
                final BigDecimal principalAmount, final Long clientId, final Long officeId, final String officeHierarchy) {
            this.id = id;
            this.accountNo = accountNo;
            this.clientId = clientId;
            this.productId = productId;
            this.statusId = statusId;
            this.decisionState = decisionState;
            this.nextDecisionState = nextDecisionState;
            this.productName = productName;
            this.clientAccountNo = clientAccountNo;
            this.currencyCode = currencyCode;
            this.principalAmount = principalAmount;
            this.officeId = officeId;
            this.officeHierarchy = officeHierarchy;
        }
    }

    private static final class DecisionRow {

        final boolean required;
        final String verificationStatus;
        final String verifiedBy;
        final String verifiedOn;
        final String verificationNote;
        final String requestStatus;
        final String requestedBy;
        final String requestedOn;
        final String decision;
        final BigDecimal score;
        final String reasonCodes;
        final String riskTier;
        final BigDecimal maxExposure;
        final String modelVersion;
        final Integer replyMs;
        final String errorMessage;
        final String profileName;
        final Integer versionNo;
        final String requestJson;
        final String replyJson;
        final String requestId;
        final int failureCount;
        final Timestamp sendStartedOn;
        final Timestamp nextRetryOn;
        final Timestamp alertedOn;
        final String decisionId;
        final String decisionScenario;
        final Integer trancheNumber;
        final String recommendedAction;
        final String failedRulesJson;
        final String passedRulesJson;
        final String notApplicableRulesJson;
        final String deferredRulesJson;
        final String failureReasonsJson;
        final String missingFieldsJson;
        final String policyVersion;
        final String decisionTimestamp;
        final String assessmentStatus;
        final String workflowState;
        final String assessedCurrencyCode;
        final BigDecimal assessedRequestedAmount;
        final BigDecimal assessedPreviousLoanAmount;

        DecisionRow(final boolean required, final String verificationStatus, final String verifiedBy, final String verifiedOn,
                final String verificationNote, final String requestStatus, final String requestedBy, final String requestedOn,
                final String decision, final BigDecimal score, final String reasonCodes, final String riskTier,
                final BigDecimal maxExposure, final String modelVersion, final Integer replyMs, final String errorMessage,
                final String profileName, final Integer versionNo, final String requestJson, final String replyJson,
                final String requestId, final int failureCount, final Timestamp sendStartedOn, final Timestamp nextRetryOn,
                final Timestamp alertedOn, final String decisionId, final String decisionScenario, final Integer trancheNumber,
                final String recommendedAction, final String failedRulesJson, final String passedRulesJson,
                final String notApplicableRulesJson, final String deferredRulesJson, final String failureReasonsJson,
                final String missingFieldsJson, final String policyVersion, final String decisionTimestamp,
                final String assessmentStatus, final String workflowState, final String assessedCurrencyCode,
                final BigDecimal assessedRequestedAmount, final BigDecimal assessedPreviousLoanAmount) {
            this.decisionId = decisionId;
            this.decisionScenario = decisionScenario;
            this.trancheNumber = trancheNumber;
            this.recommendedAction = recommendedAction;
            this.failedRulesJson = failedRulesJson;
            this.passedRulesJson = passedRulesJson;
            this.notApplicableRulesJson = notApplicableRulesJson;
            this.deferredRulesJson = deferredRulesJson;
            this.failureReasonsJson = failureReasonsJson;
            this.missingFieldsJson = missingFieldsJson;
            this.policyVersion = policyVersion;
            this.decisionTimestamp = decisionTimestamp;
            this.assessmentStatus = assessmentStatus;
            this.workflowState = workflowState;
            this.assessedCurrencyCode = assessedCurrencyCode;
            this.assessedRequestedAmount = assessedRequestedAmount;
            this.assessedPreviousLoanAmount = assessedPreviousLoanAmount;
            this.requestId = requestId;
            this.failureCount = failureCount;
            this.sendStartedOn = sendStartedOn;
            this.nextRetryOn = nextRetryOn;
            this.alertedOn = alertedOn;
            this.required = required;
            this.verificationStatus = verificationStatus;
            this.verifiedBy = verifiedBy;
            this.verifiedOn = verifiedOn;
            this.verificationNote = verificationNote;
            this.requestStatus = requestStatus;
            this.requestedBy = requestedBy;
            this.requestedOn = requestedOn;
            this.decision = decision;
            this.score = score;
            this.reasonCodes = reasonCodes;
            this.riskTier = riskTier;
            this.maxExposure = maxExposure;
            this.modelVersion = modelVersion;
            this.replyMs = replyMs;
            this.errorMessage = errorMessage;
            this.profileName = profileName;
            this.versionNo = versionNo;
            this.requestJson = requestJson;
            this.replyJson = replyJson;
        }
    }
}
