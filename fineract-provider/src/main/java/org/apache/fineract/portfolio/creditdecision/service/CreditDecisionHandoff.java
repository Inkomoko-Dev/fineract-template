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

import java.util.Locale;
import lombok.Value;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;

/**
 * Decides what CBS may do with an engine reply, from its outcome (GO / NO-GO) and its recommended action (proceed, reject,
 * full DD). Only two combinations are automated: GO with proceed (AUTO_APPROVE — routes to the last IC review after Due
 * Diligence, CGLT-876) and NO-GO with reject (rejects the application). Everything else is routed to manual review and
 * says why. A GO is never final approval on its own, and full DD is never treated as a rejection.
 */
public final class CreditDecisionHandoff {

    static final String PROCEED = "PROCEED";
    static final String REJECT = "REJECT";
    static final String FULL_DD = "FULL_DD";

    private CreditDecisionHandoff() {}

    /** The directive CBS acts on, and the reason it was held back from automation, or null when it was not held. */
    @Value
    public static class Routing {

        String directive;
        String holdReason;

        public boolean isHeld() {
            return holdReason != null;
        }
    }

    public static Routing route(final String decision, final String recommendedAction) {
        final String action = normaliseAction(recommendedAction);
        // A NO-GO from the engine is never promoted to IC Level 1 — even when the recommended action is missing,
        // contradictory, or "full DD" (CGLT-876 D-07 / kill-switch rule). It stays INELIGIBLE for rejection handling.
        if (CreditDecisionOutcome.INELIGIBLE.equals(decision)) {
            if (REJECT.equals(action)) {
                return new Routing(CreditDecisionOutcome.INELIGIBLE, null);
            }
            if (action == null) {
                return hold(CreditDecisionOutcome.INELIGIBLE, CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION);
            }
            if (FULL_DD.equals(action)) {
                return hold(CreditDecisionOutcome.INELIGIBLE, CreditDecisionReasonCodes.ENGINE_FULL_DD);
            }
            return hold(CreditDecisionOutcome.INELIGIBLE, CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT);
        }
        if (action == null) {
            return hold(CreditDecisionOutcome.IC_REVIEW_REQUIRED, CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION);
        }
        if (FULL_DD.equals(action)) {
            return hold(CreditDecisionOutcome.IC_REVIEW_REQUIRED, CreditDecisionReasonCodes.ENGINE_FULL_DD);
        }
        if (CreditDecisionOutcome.AUTO_APPROVE.equals(decision)) {
            return PROCEED.equals(action) ? new Routing(CreditDecisionOutcome.AUTO_APPROVE, null)
                    : hold(CreditDecisionOutcome.IC_REVIEW_REQUIRED, CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT);
        }
        // the engine asked for IC review, so it stays with IC whatever it recommends
        return new Routing(CreditDecisionOutcome.IC_REVIEW_REQUIRED, null);
    }

    /** The held note for the person reading the log, in plain words. */
    public static String holdNote(final String holdReason) {
        if (CreditDecisionReasonCodes.ENGINE_FULL_DD.equals(holdReason)) {
            return "Full due diligence was recommended, so the application goes to manual due diligence and is not decided automatically";
        }
        if (CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT.equals(holdReason)) {
            return "The engine's outcome and recommended action contradict each other, so the application is held for manual review";
        }
        return "The engine gave no recognised recommended action, so the application is held for manual review";
    }

    /** proceed, reject or full DD, whatever spelling the engine used; null when it is none of them. */
    static String normaliseAction(final String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final String key = raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z]", "");
        switch (key) {
            case "PROCEED":
                return PROCEED;
            case "REJECT":
            case "REJECTED":
                return REJECT;
            case "FULLDD":
                return FULL_DD;
            default:
                return null;
        }
    }

    private static Routing hold(final String directive, final String reason) {
        return new Routing(directive, reason);
    }
}
