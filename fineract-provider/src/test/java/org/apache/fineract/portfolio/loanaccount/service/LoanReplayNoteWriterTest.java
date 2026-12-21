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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class LoanReplayNoteWriterTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("RWF", 2, null);

    private NoteRepository noteRepository;
    private PlatformSecurityContext context;
    private LoanReplayNoteWriter writer;

    @BeforeEach
    void setUp() {
        this.noteRepository = mock(NoteRepository.class);
        this.context = mock(PlatformSecurityContext.class);
        final AppUser user = mock(AppUser.class);
        when(user.getDisplayName()).thenReturn("Aline Uwase");
        when(this.context.getAuthenticatedUserIfPresent()).thenReturn(user);
        this.writer = new LoanReplayNoteWriter(this.noteRepository, this.context);
    }

    @Test
    void writesTheTriggerActorAndBothAllocations() {
        final Loan loan = mock(Loan.class);
        when(loan.getCurrency()).thenReturn(CURRENCY);
        final LoanTransaction reversed = transaction(11L, "100", "40", "10", "0", "0");
        final LoanTransaction replacement = transaction(22L, "120", "20", "10", "0", "0");
        when(loan.getLoanTransactions()).thenReturn(List.of(reversed, replacement));

        final ChangedTransactionDetail detail = new ChangedTransactionDetail();
        detail.getNewTransactionMappings().put(11L, replacement);

        this.writer.record(loan, detail, "backdated repayment");

        final ArgumentCaptor<Note> notes = ArgumentCaptor.forClass(Note.class);
        verify(this.noteRepository, org.mockito.Mockito.times(3)).save(notes.capture());
        final List<String> texts = new ArrayList<>();
        for (final Note note : notes.getAllValues()) {
            texts.add(note.getNote());
        }
        assertTrue(texts.get(0).contains("Reversed by replay. Trigger: backdated repayment."));
        assertTrue(texts.get(0).contains("Performed by: Aline Uwase."));
        assertTrue(texts.get(0).contains("Previous allocation: principal 100, interest 40, fees 10, penalties 0, overpayment 0."));
        assertTrue(texts.get(0).contains("New allocation: principal 120, interest 20, fees 10, penalties 0, overpayment 0."));
        assertTrue(texts.get(0).contains("Replacement transaction: 22."));
        assertTrue(texts.get(1).contains("Replaces transaction: 11."));
        assertTrue(texts.get(2).contains("Replay triggered by backdated repayment, performed by Aline Uwase."));
        assertTrue(texts.get(2).contains("11 -> 22"));
    }

    @Test
    void writesNothingWhenTheReplayDidNotReplaceAPayment() {
        final Loan loan = mock(Loan.class);
        this.writer.record(loan, new ChangedTransactionDetail(), "backdated repayment");
        verify(this.noteRepository, never()).save(any());
    }

    private static LoanTransaction transaction(final Long id, final String principal, final String interest, final String fees,
            final String penalties, final String overpayment) {
        final LoanTransaction transaction = mock(LoanTransaction.class);
        when(transaction.getId()).thenReturn(id);
        final Money principalPortion = money(principal);
        final Money interestPortion = money(interest);
        final Money feePortion = money(fees);
        final Money penaltyPortion = money(penalties);
        final Money overpaymentPortion = money(overpayment);
        when(transaction.getPrincipalPortion(CURRENCY)).thenReturn(principalPortion);
        when(transaction.getInterestPortion(CURRENCY)).thenReturn(interestPortion);
        when(transaction.getFeeChargesPortion(CURRENCY)).thenReturn(feePortion);
        when(transaction.getPenaltyChargesPortion(CURRENCY)).thenReturn(penaltyPortion);
        when(transaction.getOverPaymentPortion(CURRENCY)).thenReturn(overpaymentPortion);
        return transaction;
    }

    private static Money money(final String amount) {
        final Money money = mock(Money.class);
        when(money.getAmount()).thenReturn(new BigDecimal(amount));
        return money;
    }
}
