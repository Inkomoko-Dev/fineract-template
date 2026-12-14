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
package org.apache.fineract.portfolio.creditdecision.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData.LoanDecisionData;
import org.junit.jupiter.api.Test;

class CreditDecisionLoanPayloadTest {

    @Test
    void theRawRequestAndReplyGoOnlyToUsersWithPayloadAccess() {
        final LoanDecisionData data = LoanDecisionData.builder().loanId(1L).requestJson("{\"requestId\":\"r\"}")
                .replyJson("{\"recommendation\":\"AUTO_APPROVE\"}").decision("IC_REVIEW_REQUIRED").engineDecision("AUTO_APPROVE").build();

        final LoanDecisionData hidden = CreditDecisionApiResource.withPayloads(data, false);

        assertNull(hidden.getRequestJson());
        assertNull(hidden.getReplyJson());
        assertEquals("AUTO_APPROVE", hidden.getEngineDecision(), "the outcome itself is not a payload");
        assertEquals("IC_REVIEW_REQUIRED", hidden.getDecision());
        assertSame(data, CreditDecisionApiResource.withPayloads(data, true));
    }
}
