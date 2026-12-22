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
package org.apache.fineract.accounting.journalentry.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.accounting.common.AccountingConstants.AccrualAccountsForLoan;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.journalentry.data.LoanDTO;
import org.apache.fineract.accounting.journalentry.data.LoanTransactionDTO;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CGLT-797: reversing a waiver undoes what was booked for it, never what its current figures suggest. */
class WaiverReversalJournalEntryTest {

    private static final Long OFFICE_ID = 2L;
    private static final Long LOAN_ID = 430051L;
    private static final Long PRODUCT_ID = 7L;
    private static final String CURRENCY = "RWF";
    private static final LocalDate DATE = LocalDate.of(2026, 12, 8);
    private static final BigDecimal THOUSAND = new BigDecimal("1000.000000");

    private JournalEntryRepository journalEntries;
    private AccountingProcessorHelper helper;
    private Office office;
    private GLAccount receivable;
    private GLAccount waiverExpense;
    private final List<JournalEntry> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        this.journalEntries = mock(JournalEntryRepository.class);
        final LoanTransactionRepository loanTransactions = mock(LoanTransactionRepository.class);
        when(loanTransactions.findById(anyLong())).thenReturn(Optional.of(mock(LoanTransaction.class)));
        when(this.journalEntries.saveAndFlush(any(JournalEntry.class))).thenAnswer(call -> {
            this.saved.add(call.getArgument(0));
            return call.getArgument(0);
        });
        this.helper = new AccountingProcessorHelper(this.journalEntries, null, null, null, null, null, loanTransactions, null, null, null,
                null, null, null);
        this.office = mock(Office.class);
        this.receivable = account(1L);
        this.waiverExpense = account(2L);
    }

    @Test
    @DisplayName("a waiver that booked nothing posts nothing when reversed")
    void nothingBookedNothingReversed() {
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L55")).thenReturn(List.of());

        assertEquals(0, reverse("55"));
        verify(this.journalEntries, never()).saveAndFlush(any(JournalEntry.class));
    }

    @Test
    @DisplayName("a reversal posts the exact opposite of each booked entry")
    void bookedEntriesAreMirrored() {
        final List<JournalEntry> booked = List.of(entry(this.waiverExpense, true, THOUSAND), entry(this.receivable, false, THOUSAND));
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L55")).thenReturn(booked);

        assertEquals(2, reverse("55"));

        assertEquals(2, this.saved.size());
        final JournalEntry expenseLeg = this.saved.stream().filter(e -> e.getGlAccount() == this.waiverExpense).findFirst().orElseThrow();
        final JournalEntry receivableLeg = this.saved.stream().filter(e -> e.getGlAccount() == this.receivable).findFirst().orElseThrow();
        assertEquals(false, expenseLeg.isDebitEntry());
        assertEquals(true, receivableLeg.isDebitEntry());
        assertEquals(0, THOUSAND.compareTo(expenseLeg.getAmount()));
        assertEquals(0, THOUSAND.compareTo(receivableLeg.getAmount()));
        assertEquals("L55", expenseLeg.getTransactionId());
    }

    @Test
    @DisplayName("a waiver already reversed is not reversed a second time")
    void alreadyReversedPostsNothing() {
        final List<JournalEntry> bookedAndReversed = List.of(entry(this.waiverExpense, true, THOUSAND),
                entry(this.receivable, false, THOUSAND), entry(this.waiverExpense, false, THOUSAND), entry(this.receivable, true, THOUSAND));
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L55")).thenReturn(bookedAndReversed);

        assertEquals(0, reverse("L55"));
        verify(this.journalEntries, never()).saveAndFlush(any(JournalEntry.class));
    }

    @Test
    @DisplayName("the accrual processor sends a waiver reversal to the mirror, not to the recomputed posting")
    void processorRoutesWaiverReversalsToTheMirror() {
        final AccountingProcessorHelper mockHelper = mock(AccountingProcessorHelper.class);
        when(mockHelper.getOfficeById(OFFICE_ID)).thenReturn(this.office);

        new AccrualBasedAccountingProcessorForLoan(mockHelper).createJournalEntriesForLoan(loan(waiver(LoanTransactionType.WAIVE_INTEREST, true)));
        new AccrualBasedAccountingProcessorForLoan(mockHelper).createJournalEntriesForLoan(loan(waiver(LoanTransactionType.WAIVE_CHARGES, true)));

        verify(mockHelper, times(2)).reverseJournalEntriesPostedForLoanTransaction(this.office, CURRENCY, LOAN_ID, "77", null, DATE, false,
                null);
        verify(mockHelper, never()).createCreditJournalEntryOrReversalForLoan(any(), anyString(), anyLong(), anyString(), any(), any(),
                anyBoolean(), any(), anyBoolean(), any());
        verify(mockHelper, never()).createDebitJournalEntryOrReversalForLoan(any(), anyString(), anyInt(), anyLong(), any(), anyLong(),
                anyString(), any(), any(), anyBoolean(), anyBoolean(), any());
    }

    @Test
    @DisplayName("a new waiver still posts as before")
    void newWaiverPostsAsBefore() {
        final AccountingProcessorHelper mockHelper = mock(AccountingProcessorHelper.class);
        when(mockHelper.getOfficeById(OFFICE_ID)).thenReturn(this.office);
        when(mockHelper.getLinkedGLAccountForLoanProduct(PRODUCT_ID, AccrualAccountsForLoan.INTEREST_RECEIVABLE.getValue(), null))
                .thenReturn(this.receivable);

        new AccrualBasedAccountingProcessorForLoan(mockHelper).createJournalEntriesForLoan(loan(waiver(LoanTransactionType.WAIVE_INTEREST, false)));

        verify(mockHelper, never()).reverseJournalEntriesPostedForLoanTransaction(any(), any(), any(), any(), any(), any(), anyBoolean(),
                any());
        verify(mockHelper).createCreditJournalEntryOrReversalForLoan(this.office, CURRENCY, LOAN_ID, "77", DATE, THOUSAND, false,
                this.receivable, false, null);
    }

    private int reverse(final String transactionId) {
        return this.helper.reverseJournalEntriesPostedForLoanTransaction(this.office, CURRENCY, LOAN_ID, transactionId, DATE, false, null);
    }

    private static GLAccount account(final Long id) {
        final GLAccount account = mock(GLAccount.class);
        when(account.getId()).thenReturn(id);
        return account;
    }

    private static JournalEntry entry(final GLAccount account, final boolean debit, final BigDecimal amount) {
        final JournalEntry entry = mock(JournalEntry.class);
        when(entry.getGlAccount()).thenReturn(account);
        when(entry.isDebitEntry()).thenReturn(debit);
        when(entry.getAmount()).thenReturn(amount);
        return entry;
    }

    private static LoanDTO loan(final LoanTransactionDTO transaction) {
        return new LoanDTO(LOAN_ID, PRODUCT_ID, OFFICE_ID, CURRENCY, false, false, true, List.of(transaction), null);
    }

    private static LoanTransactionDTO waiver(final LoanTransactionType type, final boolean reversed) {
        return new LoanTransactionDTO(OFFICE_ID, null, "77", DATE, LoanEnumerations.transactionType(type), THOUSAND, null,
                type == LoanTransactionType.WAIVE_INTEREST ? THOUSAND : null, null, null, null, reversed, List.of(), List.of(), false);
    }
}
