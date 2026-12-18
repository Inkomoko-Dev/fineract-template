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
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.persistence.AfterCommitExecutor;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLoanService;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionOutcomeRecorded;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CGLT-876: when a LIVE GO or REVIEW outcome is recorded, complete Due Diligence and route to the applicable IC level
 * without requiring a manual Due Diligence form submit.
 *
 * <p>Held GO/REVIEW replies (missing/contradictory recommended action, or full DD) stay at Review Application for a
 * person — they are not auto-routed (CGLT-876 D-07). The hold note already says those loans go to manual due diligence.
 *
 * <p>Uses {@link AfterCommitExecutor} so work runs after the scoring commit when one is open, and immediately when there
 * is none. Restores the publisher's tenant/security context because SpringConfig dispatches events asynchronously and
 * {@link ThreadLocalContextUtil} is not inheritable (CGLT-876 D-01). Failure notes are written in their own
 * {@code REQUIRES_NEW} transaction (D-12).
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
        // Held GO/REVIEW: wait at Review Application for manual Due Diligence (D-07). Only clear GO/REVIEW auto-route.
        if (event.isHeld()) {
            return;
        }
        final String decision = event.getDecision();
        if (!CreditDecisionOutcome.AUTO_APPROVE.equals(decision) && !CreditDecisionOutcome.IC_REVIEW_REQUIRED.equals(decision)) {
            return;
        }
        AfterCommitExecutor.execute(() -> withPublisherContext(event, () -> routeAfterCommit(event.getLoanId(), decision)));
    }

    private void routeAfterCommit(final Long loanId, final String decision) {
        try {
            final TransactionTemplate independent = new TransactionTemplate(transactionManager);
            independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            independent.executeWithoutResult(status -> loanDecisionWritePlatformService.completeDueDiligenceFromCreditDecision(loanId));
        } catch (final RuntimeException e) {
            log.warn("Could not auto-complete Due Diligence / route loan {} after {}: {}", loanId, decision, e.getMessage(), e);
            try {
                final TransactionTemplate noteTx = new TransactionTemplate(transactionManager);
                noteTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                noteTx.executeWithoutResult(status -> creditDecisionLoanService.recordRouting(loanId,
                        "Could not complete Due Diligence automatically after " + decision + "; submit Due Diligence by hand: "
                                + e.getMessage(),
                        decision));
            } catch (final RuntimeException recordFailed) {
                log.warn("Also failed to record the auto-Due-Diligence failure for loan {}: {}", loanId, recordFailed.getMessage());
            }
        }
    }

    static void withPublisherContext(final CreditDecisionOutcomeRecorded event, final Runnable work) {
        final FineractContext fineractContext = event.getFineractContext();
        final SecurityContext securityContext = event.getSecurityContext();
        final boolean restoreFineract = fineractContext != null;
        final boolean restoreSecurity = securityContext != null;
        if (restoreFineract) {
            ThreadLocalContextUtil.init(fineractContext);
        }
        if (restoreSecurity) {
            SecurityContextHolder.setContext(securityContext);
        }
        try {
            work.run();
        } finally {
            if (restoreFineract) {
                ThreadLocalContextUtil.clear();
            }
            if (restoreSecurity) {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
