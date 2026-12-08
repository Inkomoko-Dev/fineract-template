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
package org.apache.fineract.portfolio.creditdecision.data;

import java.math.BigDecimal;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Shapes of the per-loan credit decision API: whether an application needs an automated credit decision, whether its
 * details were checked, and what the decision engine replied.
 */
public final class CreditDecisionLoanData {

    private CreditDecisionLoanData() {}

    public static final String PENDING_VERIFICATION = "PENDING_VERIFICATION";
    public static final String VERIFIED = "VERIFIED";

    public static final String NOT_SENT = "NOT_SENT";
    /**
     * CGLT-877 TC-16: the scoring request was accepted by the engine (HTTP 2xx) and CBS is waiting for a usable decision.
     * Distinct from {@link #DECIDED} (final scoring outcome applied) and {@link #FAILED}.
     */
    public static final String SENT = "SENT";
    public static final String DECIDED = "DECIDED";
    public static final String FAILED = "FAILED";

    // Which assessment the Credit Decision tab is showing. Only ATTEMPT_CURRENT is a live assessment; the others say why a
    // completed one (if any) is no longer the current one.
    /** Not required, so there is no assessment. */
    public static final String ATTEMPT_NONE = "NONE";
    /** Required but not sent yet, or sent again after the verification was reopened. */
    public static final String ATTEMPT_NOT_SENT = "NOT_SENT";
    /** The last send was held because details are missing; no assessment exists yet. */
    public static final String ATTEMPT_HELD = "HELD";
    /** Dispatched to the engine; waiting for a final scoring decision. */
    public static final String ATTEMPT_SENT = "SENT";
    /** A completed assessment is in place and is the current one. */
    public static final String ATTEMPT_CURRENT = "CURRENT";
    /** A completed assessment exists, but the last send was held; the completed one is not replaced. */
    public static final String ATTEMPT_HELD_AFTER_DECISION = "HELD_AFTER_DECISION";
    /** The last send failed or was incomplete; the previous completed assessment, if any, is superseded. */
    public static final String ATTEMPT_FAILED = "FAILED";

    /** Why the request cannot be sent right now. The screen words each one in the user's language. */
    public static final String BLOCKER_NOT_REQUIRED = "NOT_REQUIRED";
    public static final String BLOCKER_LOAN_NOT_PENDING = "LOAN_NOT_PENDING";
    public static final String BLOCKER_NOT_IN_REVIEW = "NOT_IN_REVIEW";
    public static final String BLOCKER_OUTCOME_FINAL = "OUTCOME_FINAL";

    public static final String EVENT_FLAGGED = "FLAGGED";
    public static final String EVENT_UNFLAGGED = "UNFLAGGED";
    public static final String EVENT_VERIFIED = "VERIFIED";
    public static final String EVENT_REOPENED = "REOPENED";
    public static final String EVENT_DECIDED = "DECIDED";
    public static final String EVENT_FAILED = "FAILED";
    public static final String EVENT_HELD = "HELD";
    public static final String EVENT_REJECTED = "REJECTED";
    public static final String EVENT_ROUTED = "ROUTED";
    public static final String BLOCKER_PENDING_VERIFICATION = "PENDING_VERIFICATION";
    public static final String BLOCKER_PROFILE_OFF = "PROFILE_OFF";
    public static final String BLOCKER_NO_ACTIVE_VERSION = "NO_ACTIVE_VERSION";
    public static final String BLOCKER_ENGINE_NOT_CONNECTED = "ENGINE_NOT_CONNECTED";
    public static final String BLOCKER_SEND_IN_PROGRESS = "SEND_IN_PROGRESS";

    /** What is wrong with an application in the exception queue. */
    public static final String EXCEPTION_FAILED = "FAILED";
    public static final String EXCEPTION_HELD = "HELD";
    public static final String EXCEPTION_STUCK = "STUCK";
    /** Dispatched to the engine; waiting for a scoring decision (CGLT-877 D-08). */
    public static final String EXCEPTION_SENT = "SENT";

    /** The decision profile that covers a loan product, whatever state its versions are in. */
    @Getter
    @AllArgsConstructor
    public static class ProductProfileData {

        private final Long profileId;
        private final String profileName;
        /** OFF, SHADOW or LIVE */
        private final String mode;
        /** Version number of the live version, null when none is live yet. */
        private final Integer activeVersionNo;
    }

    @Getter
    @Builder(toBuilder = true)
    public static class LoanDecisionData {

        private final Long loanId;
        private final Long productId;
        private final String productName;
        /** The product belongs to a decision profile, so the loan can be flagged. */
        private final boolean eligible;
        private final String profileName;
        private final String profileMode;
        private final Integer activeVersionNo;
        /** The application needs an automated credit decision. */
        private final boolean required;
        /** The application is still waiting for approval, so the flag can still be changed. */
        private final boolean canChangeFlag;
        /**
         * The application is in the stage where the automated credit decision is worked: verified, sent and read. Past it,
         * the decision can only be looked at.
         */
        private final boolean reviewStageOpen;
        /** A request can be sent, or sent again, in this stage: from the review until Due Diligence has been accepted. */
        private final boolean sendStageOpen;
        /** PENDING_VERIFICATION or VERIFIED */
        private final String verificationStatus;
        private final String verifiedBy;
        private final String verifiedOn;
        private final String verificationNote;
        /** NOT_SENT, SENT (waiting for decision), DECIDED or FAILED */
        private final String requestStatus;
        private final String requestedBy;
        private final String requestedOn;
        private final String decision;
        /**
         * What the engine itself recommended (AUTO_APPROVE, IC_REVIEW_REQUIRED or INELIGIBLE), read from the stored reply. The
         * decision above is where CBS routed it, which can differ (full DD is held for IC). Null when the reply cannot be read.
         */
        private final String engineDecision;
        private final BigDecimal score;
        private final String reasonCodes;
        /** What the engine reported besides the decision: the risk tier, the largest exposure it allows, and the model that scored. */
        private final String riskTier;
        private final BigDecimal maxExposure;
        private final String modelVersion;
        private final Integer replyMs;
        private final String errorMessage;
        /** The identifier of the request that was sent. A retry of the same request keeps it, so the engine can recognise it. */
        private final String requestId;
        /** How many sends have failed in a row, when the next automatic retry is due, and when the credit team was alerted. */
        private final int failureCount;
        private final String nextRetryOn;
        private final String alertedOn;
        private final String provider;
        /** The profile and version the request was built from, kept even if the profile has changed since. */
        private final String requestedProfileName;
        private final Integer requestedVersionNo;
        /** What was sent to the engine and what it replied, as sent and received. */
        private final String requestJson;
        private final String replyJson;
        /** Empty when the request can be sent. */
        private final List<String> blockers;
        /** Approval is refused until the engine has replied. */
        private final boolean blocksApproval;
        /**
         * Prepare and sign contract is refused until the application has progressed past Due Diligence through IC review
         * (GO and REVIEW both require the last/first IC path). An ineligible application cannot get there.
         */
        private final boolean blocksContract;
        /**
         * IC review is refused unless the engine returned AUTO_APPROVE (last IC) or IC_REVIEW_REQUIRED (IC Level 1).
         */
        private final boolean blocksIcReview;
        /** CGLT-884: 16-parameter engine contract + assessment context for the loan-level Credit Decision tab. */
        private final String decisionId;
        private final String decisionScenario;
        private final Integer trancheNumber;
        private final String recommendedAction;
        private final String failedRulesJson;
        private final String passedRulesJson;
        private final String notApplicableRulesJson;
        private final String deferredRulesJson;
        private final String failureReasonsJson;
        private final String missingFieldsJson;
        private final String policyVersion;
        private final String decisionTimestamp;
        private final String assessmentStatus;
        private final String workflowState;
        /** The currency, requested amount and previous loan amount the assessment was made on, kept when it was sent. */
        private final String currencyCode;
        private final BigDecimal requestedAmount;
        private final BigDecimal previousLoanAmount;
        /** Which assessment is showing: see {@link CreditDecisionLoanData#ATTEMPT_CURRENT} and the other ATTEMPT_ values. */
        private final String attemptState;
        /** The last completed assessment, when it is no longer the current one. Shown as superseded, never as current. */
        private final PriorAssessmentData priorCompleted;
    }

    @Getter
    @Builder
    public static class PriorAssessmentData {

        private final Long logId;
        private final String decisionId;
        private final String requestId;
        private final String decision;
        private final String recommendedAction;
        private final String assessmentStatus;
        private final String policyVersion;
        private final String decisionTimestamp;
        private final String createdOn;
        /** The rule-level explanation of the earlier completed assessment, kept so it can be read as superseded. */
        private final String failedRulesJson;
        private final String passedRulesJson;
        private final String notApplicableRulesJson;
        private final String deferredRulesJson;
        private final String failureReasonsJson;
        private final String missingFieldsJson;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class FlagRequest {

        private boolean required;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class VerifyRequest {

        private String note;
    }

    /** One thing done to the decision of an application. */
    @Getter
    @Builder
    public static class EventData {

        private final Long id;
        /** FLAGGED, UNFLAGGED, VERIFIED, REOPENED, DECIDED, FAILED or HELD */
        private final String eventType;
        private final String actor;
        private final String occurredOn;
        private final String detail;
        private final String decision;
        private final BigDecimal score;
        /** The decision log row holding the request and the reply, for a request that was sent. */
        private final Long logId;
    }

    /** An application that needs somebody's attention because its scoring did not go through. */
    @Getter
    @Builder
    public static class ExceptionData {

        private final Long loanId;
        private final String applicationRef;
        private final String customerRef;
        private final String productName;
        /** FAILED (the engine did not give a usable reply), HELD (details missing) or STUCK (a send that never finished). */
        private final String kind;
        private final String message;
        private final int failureCount;
        private final String lastAttemptOn;
        /** Null when no automatic retry is planned. */
        private final String nextRetryOn;
        /** Set once the credit team was told. */
        private final String alertedOn;
        private final String requestId;
        /** Stable reason tag such as ENGINE_TIMEOUT or MISSING_KYC. */
        private final String reasonCode;
        /**
         * Every reason tag that applies, the primary one first; a held application missing several kinds of detail has
         * several.
         */
        private final java.util.List<String> reasonCodes;
        /** Pending maker-checker override id, when one exists. */
        private final Long pendingOverrideId;
        private final String pendingOverrideAction;
        private final String pendingOverrideBy;
    }
}
