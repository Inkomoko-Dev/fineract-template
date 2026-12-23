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
package org.apache.fineract.portfolio.account.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.portfolio.account.domain.AccountTransferRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AccountTransfersWritePlatformServiceImplCancellationLinkTest {

    private static final LocalDate SETTLED_ON = LocalDate.of(2026, 9, 11);

    private LoanTransactionRepository loanTransactionRepository;
    private AccountTransfersWritePlatformServiceImpl service;

    @BeforeEach
    void setUp() {
        this.loanTransactionRepository = mock(LoanTransactionRepository.class);
        this.service = new AccountTransfersWritePlatformServiceImpl(null, null, mock(AccountTransferRepository.class), null, null, null,
                null, null, null, null, null, null, null, null, null, this.loanTransactionRepository, null);
    }

    @Test
    void replacingTheSettlementMovesItsCancellationLinkToTheReplacement() {
        final LoanTransaction replacement = payment(LoanTransactionType.REPAYMENT, 3499817L);
        final LoanTransaction cancellation = mock(LoanTransaction.class);
        when(this.loanTransactionRepository.findActiveLinkedToReplacedTransaction(407050L, LoanTransactionType.FUTURE_INTEREST_CANCELLATION,
                3499815L, SETTLED_ON)).thenReturn(List.of(cancellation));

        this.service.updateLoanTransaction(3499815L, replacement);

        verify(cancellation).setOriginalTransactionId(3499817L);
        verify(this.loanTransactionRepository).save(cancellation);
    }

    @Test
    void replacingSomethingOtherThanAPaymentLeavesCancellationsAlone() {
        final LoanTransaction replacement = payment(LoanTransactionType.WAIVE_INTEREST, 3499817L);

        this.service.updateLoanTransaction(3499815L, replacement);

        verify(this.loanTransactionRepository, never()).findActiveLinkedToReplacedTransaction(anyLong(), any(), anyLong(), any());
    }

    @Test
    void aPayOffReplacementIsRelinkedToo() {
        final LoanTransaction replacement = payment(LoanTransactionType.PAY_OFF, 42L);
        final LoanTransaction cancellation = mock(LoanTransaction.class);
        when(this.loanTransactionRepository.findActiveLinkedToReplacedTransaction(407050L, LoanTransactionType.FUTURE_INTEREST_CANCELLATION,
                41L, SETTLED_ON)).thenReturn(List.of(cancellation));

        this.service.updateLoanTransaction(41L, replacement);

        verify(cancellation).setOriginalTransactionId(42L);
        assertEquals(42L, replacement.getId());
    }

    private LoanTransaction payment(final LoanTransactionType type, final Long id) {
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(407050L);
        final LoanTransaction transaction = mock(LoanTransaction.class);
        when(transaction.getId()).thenReturn(id);
        when(transaction.getLoan()).thenReturn(loan);
        when(transaction.getTransactionDate()).thenReturn(SETTLED_ON);
        when(transaction.isRepaymentType()).thenReturn(type == LoanTransactionType.REPAYMENT);
        when(transaction.isPayoff()).thenReturn(type == LoanTransactionType.PAY_OFF);
        return transaction;
    }
}
