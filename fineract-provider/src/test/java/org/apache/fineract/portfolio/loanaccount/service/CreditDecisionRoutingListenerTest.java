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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLoanService;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionOutcomeRecorded;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * CGLT-876 D-01 / D-12: auto Due Diligence must run after the scoring commit (or immediately with no TX on auto-send)
 * and must persist a manual-DD note in its own transaction when it fails.
 */
class CreditDecisionRoutingListenerTest {

    private LoanApplicationDecisionWritePlatformService loanDecisionWrite;
    private CreditDecisionLoanService creditDecisionLoanService;
    private PlatformTransactionManager transactionManager;
    private CreditDecisionRoutingListener listener;

    @BeforeEach
    void setUp() {
        loanDecisionWrite = mock(LoanApplicationDecisionWritePlatformService.class);
        creditDecisionLoanService = mock(CreditDecisionLoanService.class);
        transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(org.mockito.ArgumentMatchers.any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        listener = new CreditDecisionRoutingListener(loanDecisionWrite, creditDecisionLoanService, transactionManager);
    }

    @Test
    void liveGoCompletesDueDiligence() {
        listener.onOutcome(new CreditDecisionOutcomeRecorded(42L, CreditDecisionOutcome.AUTO_APPROVE, null, true));
        verify(loanDecisionWrite).completeDueDiligenceFromCreditDecision(42L);
        verify(transactionManager).commit(org.mockito.ArgumentMatchers.any(TransactionStatus.class));
    }

    @Test
    void heldGoStaysAtReviewApplicationWithoutAutoDueDiligence() {
        // CGLT-876 D-07: held GO/REVIEW (no/contradictory action, full DD) wait for a person — no auto-DD / IC route.
        listener.onOutcome(new CreditDecisionOutcomeRecorded(42L, CreditDecisionOutcome.AUTO_APPROVE, "ENGINE_NO_RECOMMENDATION", true,
                true));
        verify(loanDecisionWrite, never()).completeDueDiligenceFromCreditDecision(anyLong());
        verify(transactionManager, never()).getTransaction(org.mockito.ArgumentMatchers.any(TransactionDefinition.class));
    }

    @Test
    void heldReviewStaysAtReviewApplicationWithoutAutoDueDiligence() {
        listener.onOutcome(new CreditDecisionOutcomeRecorded(42L, CreditDecisionOutcome.IC_REVIEW_REQUIRED, "ENGINE_FULL_DD", true, true));
        verify(loanDecisionWrite, never()).completeDueDiligenceFromCreditDecision(anyLong());
    }

    @Test
    void shadowModeDoesNothing() {
        listener.onOutcome(new CreditDecisionOutcomeRecorded(42L, CreditDecisionOutcome.AUTO_APPROVE, null, false));
        verify(loanDecisionWrite, never()).completeDueDiligenceFromCreditDecision(anyLong());
    }

    @Test
    void aFailureIsRecordedInItsOwnTransactionSoTheOfficerSeesWhyAutoRoutingDidNotHappen() {
        doThrow(new RuntimeException("cashflow missing")).when(loanDecisionWrite).completeDueDiligenceFromCreditDecision(7L);
        listener.onOutcome(new CreditDecisionOutcomeRecorded(7L, CreditDecisionOutcome.IC_REVIEW_REQUIRED, null, true));
        verify(creditDecisionLoanService).recordRouting(eq(7L),
                org.mockito.ArgumentMatchers.contains("submit Due Diligence by hand"),
                eq(CreditDecisionOutcome.IC_REVIEW_REQUIRED));
        // auto-DD TX rolls back; failure-note TX commits in its own REQUIRES_NEW (D-12)
        verify(transactionManager, times(2)).getTransaction(org.mockito.ArgumentMatchers.any(TransactionDefinition.class));
        verify(transactionManager).rollback(org.mockito.ArgumentMatchers.any(TransactionStatus.class));
        verify(transactionManager).commit(org.mockito.ArgumentMatchers.any(TransactionStatus.class));
    }

    @Test
    void usesEventListenerSoAutoSendWithoutATransactionStillRuns() throws Exception {
        final EventListener annotation = CreditDecisionRoutingListener.class.getMethod("onOutcome", CreditDecisionOutcomeRecorded.class)
                .getAnnotation(EventListener.class);
        assertNotNull(annotation, "must be @EventListener + AfterCommitExecutor (not TransactionalEventListener alone)");
    }
}
