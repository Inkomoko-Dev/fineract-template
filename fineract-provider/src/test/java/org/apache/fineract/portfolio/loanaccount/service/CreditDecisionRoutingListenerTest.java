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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLoanService;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionOutcomeRecorded;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * CGLT-876 D-01: auto Due Diligence must run after the scoring commit and must not leave routing half-done when it fails.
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
    void shadowModeDoesNothing() {
        listener.onOutcome(new CreditDecisionOutcomeRecorded(42L, CreditDecisionOutcome.AUTO_APPROVE, null, false));
        verify(loanDecisionWrite, never()).completeDueDiligenceFromCreditDecision(anyLong());
    }

    @Test
    void aFailureIsRecordedSoTheOfficerSeesWhyAutoRoutingDidNotHappen() {
        doThrow(new RuntimeException("cashflow missing")).when(loanDecisionWrite).completeDueDiligenceFromCreditDecision(7L);
        listener.onOutcome(new CreditDecisionOutcomeRecorded(7L, CreditDecisionOutcome.IC_REVIEW_REQUIRED, null, true));
        verify(creditDecisionLoanService).recordRouting(eq(7L),
                org.mockito.ArgumentMatchers.contains("submit Due Diligence by hand"),
                eq(CreditDecisionOutcome.IC_REVIEW_REQUIRED));
    }

    @Test
    void annotationIsAfterCommitWithFallback() throws Exception {
        final var annotation = CreditDecisionRoutingListener.class.getMethod("onOutcome", CreditDecisionOutcomeRecorded.class)
                .getAnnotation(org.springframework.transaction.event.TransactionalEventListener.class);
        assertEquals(org.springframework.transaction.event.TransactionPhase.AFTER_COMMIT, annotation.phase());
        assertEquals(true, annotation.fallbackExecution());
    }
}
