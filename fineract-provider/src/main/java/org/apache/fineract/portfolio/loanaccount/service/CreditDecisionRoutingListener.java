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
package org.apache.fineract.portfolio.loanaccount.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLoanService;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionOutcomeRecorded;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CGLT-876: when a LIVE GO or REVIEW outcome is recorded, complete Due Diligence and route to the applicable IC level
 * without requiring a manual Due Diligence form submit.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CreditDecisionRoutingListener {

    private final LoanApplicationDecisionWritePlatformService loanDecisionWritePlatformService;
    private final CreditDecisionLoanService creditDecisionLoanService;
    private final PlatformTransactionManager transactionManager;

    @EventListener
    public void onOutcome(final CreditDecisionOutcomeRecorded event) {
        if (!event.isLive()) {
            return;
        }
        final String decision = event.getDecision();
        if (!CreditDecisionOutcome.AUTO_APPROVE.equals(decision) && !CreditDecisionOutcome.IC_REVIEW_REQUIRED.equals(decision)) {
            return;
        }
        final Long loanId = event.getLoanId();
        try {
            new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> loanDecisionWritePlatformService.completeDueDiligenceFromCreditDecision(loanId));
        } catch (final RuntimeException e) {
            log.warn("Could not auto-complete Due Diligence / route loan {} after {}: {}", loanId, decision, e.getMessage());
            creditDecisionLoanService.recordRouting(loanId,
                    "Could not complete Due Diligence automatically after " + decision + "; submit Due Diligence by hand: "
                            + e.getMessage(),
                    decision);
        }
    }
}
