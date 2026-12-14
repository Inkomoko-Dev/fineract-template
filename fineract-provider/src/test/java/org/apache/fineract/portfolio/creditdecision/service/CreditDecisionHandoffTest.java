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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.junit.jupiter.api.Test;

/** The handoff rule from CGLT-883 review: only GO with proceed and NO-GO with reject are automated. */
class CreditDecisionHandoffTest {

    @Test
    void goWithProceedIsTheOnlyAutomatedApproval() {
        final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(CreditDecisionOutcome.AUTO_APPROVE, "proceed");

        assertEquals(CreditDecisionOutcome.AUTO_APPROVE, routing.getDirective());
        assertFalse(routing.isHeld());
        assertNull(routing.getHoldReason());
    }

    @Test
    void noGoWithRejectIsTheOnlyAutomatedRejection() {
        final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(CreditDecisionOutcome.INELIGIBLE, "reject");

        assertEquals(CreditDecisionOutcome.INELIGIBLE, routing.getDirective());
        assertFalse(routing.isHeld());
    }

    @Test
    void goWithoutAnyRecommendationIsHeldInsteadOfApproved() {
        final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(CreditDecisionOutcome.AUTO_APPROVE, null);

        assertEquals(CreditDecisionOutcome.IC_REVIEW_REQUIRED, routing.getDirective());
        assertEquals(CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION, routing.getHoldReason());
        assertTrue(routing.isHeld());
    }

    @Test
    void noGoWithoutAnyRecommendationStaysIneligibleAndIsNeverPromotedToIc() {
        final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(CreditDecisionOutcome.INELIGIBLE, "  ");

        assertEquals(CreditDecisionOutcome.INELIGIBLE, routing.getDirective());
        assertEquals(CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION, routing.getHoldReason());
        assertTrue(routing.isHeld());
    }

    @Test
    void anUnrecognisedRecommendationIsHeldInsteadOfGuessed() {
        final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(CreditDecisionOutcome.AUTO_APPROVE, "AUTO_APPROVE_LOAN");

        assertEquals(CreditDecisionOutcome.IC_REVIEW_REQUIRED, routing.getDirective());
        assertEquals(CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION, routing.getHoldReason());
    }

    @Test
    void fullDdIsNeverAnApprovalNorARejection() {
        final CreditDecisionHandoff.Routing go = CreditDecisionHandoff.route(CreditDecisionOutcome.AUTO_APPROVE, "full DD");
        final CreditDecisionHandoff.Routing noGo = CreditDecisionHandoff.route(CreditDecisionOutcome.INELIGIBLE, "full_dd");

        assertEquals(CreditDecisionOutcome.IC_REVIEW_REQUIRED, go.getDirective());
        assertEquals(CreditDecisionReasonCodes.ENGINE_FULL_DD, go.getHoldReason());
        assertEquals(CreditDecisionOutcome.INELIGIBLE, noGo.getDirective(), "NO-GO is never promoted to IC (CGLT-876 D-07)");
        assertEquals(CreditDecisionReasonCodes.ENGINE_FULL_DD, noGo.getHoldReason());
    }

    @Test
    void aGoOrNoGoThatContradictsItsRecommendationIsHeld() {
        final CreditDecisionHandoff.Routing goReject = CreditDecisionHandoff.route(CreditDecisionOutcome.AUTO_APPROVE, "reject");
        final CreditDecisionHandoff.Routing noGoProceed = CreditDecisionHandoff.route(CreditDecisionOutcome.INELIGIBLE, "proceed");

        assertEquals(CreditDecisionOutcome.IC_REVIEW_REQUIRED, goReject.getDirective());
        assertEquals(CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT, goReject.getHoldReason());
        assertEquals(CreditDecisionOutcome.INELIGIBLE, noGoProceed.getDirective(), "NO-GO is never promoted to IC (CGLT-876 D-07)");
        assertEquals(CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT, noGoProceed.getHoldReason());
    }

    @Test
    void theEnginesReviewStaysWithIcWhateverItRecommends() {
        final CreditDecisionHandoff.Routing routing = CreditDecisionHandoff.route(CreditDecisionOutcome.IC_REVIEW_REQUIRED, "proceed");

        assertEquals(CreditDecisionOutcome.IC_REVIEW_REQUIRED, routing.getDirective());
        assertFalse(routing.isHeld(), "review is already manual, so nothing is held back from it");
    }

    @Test
    void spellingsOfTheActionsAreAccepted() {
        assertEquals(CreditDecisionHandoff.PROCEED, CreditDecisionHandoff.normaliseAction(" Proceed "));
        assertEquals(CreditDecisionHandoff.REJECT, CreditDecisionHandoff.normaliseAction("REJECT"));
        assertEquals(CreditDecisionHandoff.FULL_DD, CreditDecisionHandoff.normaliseAction("full-DD"));
        assertEquals(CreditDecisionHandoff.FULL_DD, CreditDecisionHandoff.normaliseAction("Full DD"));
        assertNull(CreditDecisionHandoff.normaliseAction("maybe"));
    }

    @Test
    void theHoldNoteSaysWhatHappensInPlainWords() {
        assertTrue(CreditDecisionHandoff.holdNote(CreditDecisionReasonCodes.ENGINE_FULL_DD).contains("due diligence"));
        assertTrue(CreditDecisionHandoff.holdNote(CreditDecisionReasonCodes.ENGINE_OUTCOME_CONFLICT).contains("contradict"));
        assertTrue(CreditDecisionHandoff.holdNote(CreditDecisionReasonCodes.ENGINE_NO_RECOMMENDATION).contains("no recognised"));
    }
}
