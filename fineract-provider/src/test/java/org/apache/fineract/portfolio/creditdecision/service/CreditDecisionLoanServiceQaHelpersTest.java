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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** CGLT-877 QA helper coverage for request fingerprinting and office/country labels. */
class CreditDecisionLoanServiceQaHelpersTest {

    @Test
    void contentFingerprintIgnoresRequestId() {
        final String a = "{\"requestId\":\"req_aaa\",\"loanId\":1,\"parameters\":{\"amount\":100}}";
        final String b = "{\"requestId\":\"req_bbb\",\"loanId\":1,\"parameters\":{\"amount\":100}}";
        final String c = "{\"requestId\":\"req_aaa\",\"loanId\":1,\"parameters\":{\"amount\":200}}";
        assertEquals(CreditDecisionLoanService.contentFingerprint(a), CreditDecisionLoanService.contentFingerprint(b));
        assertNotEquals(CreditDecisionLoanService.contentFingerprint(a), CreditDecisionLoanService.contentFingerprint(c));
    }

    @Test
    void awaitingDecisionOnlyForExplicitWaitMessages() {
        // CGLT-877 D-14: wrong-request / unusable contracts must not look like "waiting".
        assertTrue(CreditDecisionLoanService.awaitingDecision("Waiting for the decision engine to return a scoring decision"));
        assertFalse(CreditDecisionLoanService
                .awaitingDecision("The decision engine's reply does not answer this request, so it is not used for this application"));
        assertFalse(CreditDecisionLoanService.awaitingDecision(
                "The engine returned the recommendation 'MAYBE'. Expected AUTO_APPROVE, IC_REVIEW_REQUIRED or INELIGIBLE"));
        assertFalse(CreditDecisionLoanService.awaitingDecision("The engine did not finish scoring (assessment status INCOMPLETE)"));
        assertFalse(CreditDecisionLoanService.awaitingDecision(null));
    }

    @Test
    void countryFromLabelRecognisesInkomokoOffices() {
        assertEquals("KE", CreditDecisionLoanService.countryFromLabel("Inkomoko Kenya"));
        assertEquals("RW", CreditDecisionLoanService.countryFromLabel("Kigali Rwanda Branch"));
        assertEquals("UG", CreditDecisionLoanService.countryFromLabel("Uganda HO"));
        assertNull(CreditDecisionLoanService.countryFromLabel("Head Office"));
    }

    @Test
    void countryCodeMapsCurrencies() {
        assertEquals("KE", CreditDecisionLoanService.countryCode("KES"));
        assertEquals("RW", CreditDecisionLoanService.countryCode("RWF"));
        assertNull(CreditDecisionLoanService.countryCode("USD"));
    }
}
