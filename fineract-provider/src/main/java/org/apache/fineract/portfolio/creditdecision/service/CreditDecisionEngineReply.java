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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.Getter;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;

/**
 * Reads what the decision engine replied. The engine owns the decision: this extracts the full 16-parameter response
 * contract (decisionId, requestId, loanId, decisionScenario, trancheNumber, decision, recommendedAction, failedRules,
 * passedRules, notApplicableRules, deferredRules, failureReasons, missingFields, policyVersion, decisionTimestamp,
 * assessmentStatus) alongside score, riskTier, maxAllowedExposure, modelVersion and reasonCodes.
 *
 * <p>Responses with {@code assessmentStatus} of {@code INCOMPLETE} or {@code FAILED} are marked unusable for automated
 * workflow handoff while preserving every extracted parameter for logging and investigation.
 */
@Getter
public final class CreditDecisionEngineReply {

    /** The only directives the screens know how to act on and show. */
    public static final List<String> DECISIONS = CreditDecisionOutcome.ALL;

    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_INCOMPLETE = "INCOMPLETE";
    public static final String STATUS_FAILED = "FAILED";

    private final String decision;
    private final BigDecimal score;
    private final String reasonCodes;
    private final String riskTier;
    private final BigDecimal maxExposure;
    private final String modelVersion;
    /** 16-parameter engine contract fields (CGLT-883 / CGLT-884). */
    private final String decisionId;
    private final String requestId;
    private final Long loanId;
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
    /** Why the reply could not be used for automated handoff, when it could not. */
    private final String problem;

    private CreditDecisionEngineReply(final String decision, final BigDecimal score, final String reasonCodes, final String riskTier,
            final BigDecimal maxExposure, final String modelVersion, final String decisionId, final String requestId, final Long loanId,
            final String decisionScenario, final Integer trancheNumber, final String recommendedAction, final String failedRulesJson,
            final String passedRulesJson, final String notApplicableRulesJson, final String deferredRulesJson,
            final String failureReasonsJson, final String missingFieldsJson, final String policyVersion, final String decisionTimestamp,
            final String assessmentStatus, final String problem) {
        this.decision = decision;
        this.score = score;
        this.reasonCodes = reasonCodes;
        this.riskTier = riskTier;
        this.maxExposure = maxExposure;
        this.modelVersion = modelVersion;
        this.decisionId = decisionId;
        this.requestId = requestId;
        this.loanId = loanId;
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
        this.problem = problem;
    }

    public boolean usable() {
        return problem == null && decision != null;
    }

    /**
     * The calendar date the engine decided on, in the engine's own offset, for the date filters. Null when the timestamp
     * cannot be read, in which case the filters fall back to the date CBS received the reply.
     */
    public static String decisionDateOf(final String decisionTimestamp) {
        if (decisionTimestamp == null || decisionTimestamp.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(decisionTimestamp.trim()).toLocalDate().toString();
        } catch (final DateTimeParseException e) {
            try {
                return LocalDateTime.parse(decisionTimestamp.trim()).toLocalDate().toString();
            } catch (final DateTimeParseException ignored) {
                return null;
            }
        }
    }

    public static CreditDecisionEngineReply parse(final String body) {
        final JsonObject root;
        try {
            final JsonElement element = JsonParser.parseString(body == null ? "" : body);
            if (!element.isJsonObject()) {
                return unusable("The engine reply is not a JSON object");
            }
            root = element.getAsJsonObject();
        } catch (final RuntimeException e) {
            return unusable("The engine reply is not valid JSON");
        }

        final String decisionId = cutOrNull(text(root, "decisionId"), 100);
        final String requestId = cutOrNull(text(root, "requestId"), 100);
        final Long loanId = wholeLong(root, "loanId");
        final String decisionScenario = cutOrNull(text(root, "decisionScenario"), 60);
        final Integer trancheNumber = wholeInt(root, "trancheNumber");
        final String recommendedAction = cutOrNull(text(root, "recommendedAction"), 120);
        final String failedRulesJson = jsonArrayOrNull(root, "failedRules", "eligibilityResults", "failedRules");
        final String passedRulesJson = jsonArrayOrNull(root, "passedRules", "eligibilityResults", "passedRules");
        final String notApplicableRulesJson = jsonArrayOrNull(root, "notApplicableRules", "eligibilityResults", "notApplicableRules");
        final String deferredRulesJson = jsonArrayOrNull(root, "deferredRules", "eligibilityResults", "deferredRules");
        final String failureReasonsJson = jsonArrayOrNull(root, "failureReasons", null, null);
        final String missingFieldsJson = jsonArrayOrNull(root, "missingFields", null, null);
        final String model = cutOrNull(text(root, "modelVersion", "engine"), 100);
        final String policyVersion = cutOrNull(text(root, "policyVersion"), 100);
        final String decisionTimestamp = cutOrNull(text(root, "decisionTimestamp"), 64);
        final String rawStatus = text(root, "assessmentStatus", "scoringStatus");
        final String assessmentStatus = rawStatus == null ? null : cut(rawStatus, 20).toUpperCase(Locale.ROOT);
        final String tier = cutOrNull(text(root, "riskTier"), 30);
        final BigDecimal score = number(root, "score");
        final BigDecimal maxExposure = number(root, "maxAllowedExposure");
        final String reasonCodes = reasons(root);

        final String rawDecision = text(root, "recommendation", "decision", "outcome", "result");
        final String normalizedDecision = rawDecision == null ? null : CreditDecisionOutcome.normalise(rawDecision);

        if (assessmentStatus == null) {
            // a reply that does not say whether scoring completed is not taken as completed
            return new CreditDecisionEngineReply(normalizedDecision, score, reasonCodes, tier, maxExposure, model, decisionId, requestId,
                    loanId, decisionScenario, trancheNumber, recommendedAction, failedRulesJson, passedRulesJson, notApplicableRulesJson,
                    deferredRulesJson, failureReasonsJson, missingFieldsJson, policyVersion, decisionTimestamp, STATUS_FAILED,
                    "The engine reply does not say whether the assessment completed (assessmentStatus is missing)");
        }
        if (!STATUS_COMPLETED.equalsIgnoreCase(assessmentStatus)) {
            return new CreditDecisionEngineReply(normalizedDecision, score, reasonCodes, tier, maxExposure, model, decisionId, requestId,
                    loanId, decisionScenario, trancheNumber, recommendedAction, failedRulesJson, passedRulesJson, notApplicableRulesJson,
                    deferredRulesJson, failureReasonsJson, missingFieldsJson, policyVersion, decisionTimestamp, assessmentStatus,
                    "The engine did not finish scoring (assessment status " + assessmentStatus + ")");
        }
        if (rawDecision == null) {
            return new CreditDecisionEngineReply(null, score, reasonCodes, tier, maxExposure, model, decisionId, requestId, loanId,
                    decisionScenario, trancheNumber, recommendedAction, failedRulesJson, passedRulesJson, notApplicableRulesJson,
                    deferredRulesJson, failureReasonsJson, missingFieldsJson, policyVersion, decisionTimestamp,
                    assessmentStatus == null ? STATUS_FAILED : assessmentStatus, "The engine reply has no recommendation");
        }
        if (normalizedDecision == null) {
            return new CreditDecisionEngineReply(null, score, reasonCodes, tier, maxExposure, model, decisionId, requestId, loanId,
                    decisionScenario, trancheNumber, recommendedAction, failedRulesJson, passedRulesJson, notApplicableRulesJson,
                    deferredRulesJson, failureReasonsJson, missingFieldsJson, policyVersion, decisionTimestamp,
                    assessmentStatus == null ? STATUS_FAILED : assessmentStatus,
                    "The engine returned the recommendation '" + rawDecision
                            + "'. Expected AUTO_APPROVE, IC_REVIEW_REQUIRED or INELIGIBLE");
        }
        return new CreditDecisionEngineReply(normalizedDecision, score, reasonCodes, tier, maxExposure, model, decisionId, requestId,
                loanId, decisionScenario, trancheNumber, recommendedAction, failedRulesJson, passedRulesJson, notApplicableRulesJson,
                deferredRulesJson, failureReasonsJson, missingFieldsJson, policyVersion, decisionTimestamp,
                assessmentStatus == null ? STATUS_COMPLETED : assessmentStatus, null);
    }

    private static CreditDecisionEngineReply unusable(final String problem) {
        return new CreditDecisionEngineReply(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, STATUS_FAILED, problem);
    }

    private static String cutOrNull(final String text, final int max) {
        return text == null ? null : cut(text, max);
    }

    private static String cut(final String text, final int max) {
        final String trimmed = text.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }

    private static String text(final JsonObject root, final String... names) {
        for (final String name : names) {
            final JsonElement e = root.get(name);
            if (e != null && e.isJsonPrimitive() && !e.getAsString().isBlank()) {
                return e.getAsString();
            }
        }
        return null;
    }

    private static BigDecimal number(final JsonObject root, final String name) {
        final JsonElement e = root.get(name);
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return new BigDecimal(e.getAsString().trim());
        } catch (final NumberFormatException ex) {
            return null;
        }
    }

    private static Long wholeLong(final JsonObject root, final String name) {
        final JsonElement e = root.get(name);
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return Long.valueOf(e.getAsString().trim());
        } catch (final NumberFormatException ex) {
            return null;
        }
    }

    private static Integer wholeInt(final JsonObject root, final String name) {
        final JsonElement e = root.get(name);
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return Integer.valueOf(e.getAsString().trim());
        } catch (final NumberFormatException ex) {
            return null;
        }
    }

    private static String jsonArrayOrNull(final JsonObject root, final String topName, final String nestedObj, final String nestedName) {
        final JsonElement top = root.get(topName);
        if (top != null && top.isJsonArray()) {
            return top.toString();
        }
        if (nestedObj != null && nestedName != null) {
            final JsonElement container = root.get(nestedObj);
            if (container != null && container.isJsonObject()) {
                final JsonElement nested = container.getAsJsonObject().get(nestedName);
                if (nested != null && nested.isJsonArray()) {
                    return nested.toString();
                }
            }
        }
        return null;
    }

    private static String reasons(final JsonObject root) {
        for (final String name : new String[] { "reasonCodes", "reasons", "failureReasons" }) {
            final JsonElement e = root.get(name);
            if (e == null || e.isJsonNull()) {
                continue;
            }
            final List<String> out = new ArrayList<>();
            if (e.isJsonArray()) {
                final JsonArray array = (JsonArray) e;
                for (final JsonElement item : array) {
                    if (item.isJsonPrimitive()) {
                        out.add(item.getAsString());
                    } else if (item.isJsonObject()) {
                        final String label = text(item.getAsJsonObject(), "reason", "message", "code", "rule", "name");
                        if (label != null) {
                            out.add(label);
                        }
                    }
                }
            } else if (e.isJsonPrimitive()) {
                out.add(e.getAsString());
            }
            if (!out.isEmpty()) {
                final String joined = String.join(", ", out);
                return joined.length() > 500 ? joined.substring(0, 500) : joined;
            }
        }
        final JsonElement eligibility = root.get("eligibilityResults");
        if (eligibility != null && eligibility.isJsonObject()) {
            final JsonElement failed = eligibility.getAsJsonObject().get("failedRules");
            if (failed != null && failed.isJsonArray()) {
                final List<String> out = new ArrayList<>();
                for (final JsonElement item : failed.getAsJsonArray()) {
                    if (item.isJsonPrimitive()) {
                        out.add(item.getAsString());
                    } else if (item.isJsonObject()) {
                        final String label = text(item.getAsJsonObject(), "rule", "code", "name", "reason");
                        if (label != null) {
                            out.add(label);
                        }
                    }
                }
                if (!out.isEmpty()) {
                    final String joined = String.join(", ", out);
                    return joined.length() > 500 ? joined.substring(0, 500) : joined;
                }
            }
        }
        return null;
    }
}
