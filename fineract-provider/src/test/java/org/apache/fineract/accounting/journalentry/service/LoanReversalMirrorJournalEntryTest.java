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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** GL reversal review: every loan reversal undoes what was booked, in the office and accounts it was booked to. */
class LoanReversalMirrorJournalEntryTest {

    private static final Long LOAN_OFFICE_ID = 120L;
    private static final Long LOAN_ID = 404784L;
    private static final Long PRODUCT_ID = 7L;
    private static final String CURRENCY = "KES";
    private static final LocalDate DATE = LocalDate.of(2026, 10, 1);
    private static final BigDecimal PRINCIPAL = new BigDecimal("8333.000000");
    private static final BigDecimal INTEREST = new BigDecimal("834.000000");
    private static final BigDecimal TOTAL = new BigDecimal("9167.000000");

    private JournalEntryRepository journalEntries;
    private AccountingProcessorHelper helper;
    private Office oldOffice;
    private Office loanOffice;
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
        this.oldOffice = office(3L);
        this.loanOffice = office(LOAN_OFFICE_ID);
    }

    @Test
    @DisplayName("a repayment booked in office 3 is reversed in office 3, after the loan moved to office 120")
    void reversalStaysInTheOfficeItWasBookedIn() {
        final GLAccount portfolio = account(11L);
        final GLAccount receivable = account(12L);
        final GLAccount fundSource = account(13L);
        final List<JournalEntry> booked = List.of(entry(this.oldOffice, portfolio, false, PRINCIPAL),
                entry(this.oldOffice, receivable, false, INTEREST), entry(this.oldOffice, fundSource, true, TOTAL));
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L55")).thenReturn(booked);

        assertEquals(3, this.helper.reverseJournalEntriesPostedForLoanTransaction(this.loanOffice, CURRENCY, LOAN_ID, "55", DATE, false,
                null));

        assertEquals(3, this.saved.size());
        for (final JournalEntry posted : this.saved) {
            assertSame(this.oldOffice, posted.getOffice());
        }
        assertLeg(fundSource, false, TOTAL);
        assertLeg(portfolio, true, PRINCIPAL);
        assertLeg(receivable, true, INTEREST);
    }

    @Test
    @DisplayName("after a GL mapping change the reversal still hits the accounts originally booked")
    void reversalUsesTheBookedAccountsNotTodaysMapping() {
        final GLAccount oldPenaltyReceivable = account(21L);
        final GLAccount fundSource = account(13L);
        final List<JournalEntry> booked = List.of(entry(this.loanOffice, oldPenaltyReceivable, false, INTEREST),
                entry(this.loanOffice, fundSource, true, INTEREST));
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L56")).thenReturn(booked);

        this.helper.reverseJournalEntriesPostedForLoanTransaction(this.loanOffice, CURRENCY, LOAN_ID, "56", DATE, false, null);

        assertLeg(oldPenaltyReceivable, true, INTEREST);
        assertLeg(fundSource, false, INTEREST);
    }

    @Test
    @DisplayName("a transaction created and reversed in the same command posts nothing")
    void createdAndReversedTogetherPostsNothing() {
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L57")).thenReturn(List.of());

        assertEquals(0, this.helper.reverseJournalEntriesPostedForLoanTransaction(this.loanOffice, CURRENCY, LOAN_ID, "57", DATE, false,
                null));
        verify(this.journalEntries, never()).saveAndFlush(any(JournalEntry.class));
    }

    @Test
    @DisplayName("a reversal transaction undoes its original's entries and records them under its own id")
    void reversalTransactionMirrorsTheOriginal() {
        final GLAccount losses = account(31L);
        final GLAccount portfolio = account(11L);
        final List<JournalEntry> booked = List.of(entry(this.loanOffice, losses, true, TOTAL), entry(this.loanOffice, portfolio, false, TOTAL));
        when(this.journalEntries.findJournalEntriesByLoanTransactionId("L9")).thenReturn(booked);

        assertEquals(2, this.helper.reverseJournalEntriesPostedForLoanTransaction(this.loanOffice, CURRENCY, LOAN_ID, "77", 9L, DATE, false,
                null));

        assertEquals("L77", this.saved.get(0).getTransactionId());
        assertLeg(losses, false, TOTAL);
        assertLeg(portfolio, true, TOTAL);
    }

    @ParameterizedTest
    @EnumSource(value = LoanTransactionType.class, names = { "REPAYMENT", "ACCRUAL", "DISBURSEMENT", "RECOVERY_REPAYMENT", "CHARGE_PAYMENT",
            "WRITEOFF", "REFUND_FOR_ACTIVE_LOAN" })
    @DisplayName("both processors send every reversed loan transaction to the mirror")
    void everyReversalGoesToTheMirror(final LoanTransactionType type) {
        final AccountingProcessorHelper mockHelper = mock(AccountingProcessorHelper.class);
        when(mockHelper.getOfficeById(LOAN_OFFICE_ID)).thenReturn(this.loanOffice);

        new AccrualBasedAccountingProcessorForLoan(mockHelper).createJournalEntriesForLoan(loan(false, reversed(type)));
        new CashBasedAccountingProcessorForLoan(mockHelper).createJournalEntriesForLoan(loan(true, reversed(type)));

        verify(mockHelper, org.mockito.Mockito.times(2)).reverseJournalEntriesPostedForLoanTransaction(this.loanOffice, CURRENCY, LOAN_ID,
                "88", null, DATE, false, null);
        verify(mockHelper, never()).createCashBasedJournalEntriesAndReversalsForLoan(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
        verify(mockHelper, never()).createAccrualBasedJournalEntriesAndReversalsForLoan(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    private void assertLeg(final GLAccount account, final boolean debit, final BigDecimal amount) {
        final JournalEntry leg = this.saved.stream().filter(e -> e.getGlAccount() == account).findFirst().orElseThrow();
        assertEquals(debit, leg.isDebitEntry());
        assertEquals(0, amount.compareTo(leg.getAmount()));
    }

    private static Office office(final Long id) {
        final Office office = mock(Office.class);
        when(office.getId()).thenReturn(id);
        return office;
    }

    private static GLAccount account(final Long id) {
        final GLAccount account = mock(GLAccount.class);
        when(account.getId()).thenReturn(id);
        return account;
    }

    private static JournalEntry entry(final Office office, final GLAccount account, final boolean debit, final BigDecimal amount) {
        final JournalEntry entry = mock(JournalEntry.class);
        when(entry.getOffice()).thenReturn(office);
        when(entry.getGlAccount()).thenReturn(account);
        when(entry.isDebitEntry()).thenReturn(debit);
        when(entry.getAmount()).thenReturn(amount);
        return entry;
    }

    private static LoanDTO loan(final boolean cashBased, final LoanTransactionDTO transaction) {
        return new LoanDTO(LOAN_ID, PRODUCT_ID, LOAN_OFFICE_ID, CURRENCY, cashBased, false, !cashBased, List.of(transaction), null);
    }

    private static LoanTransactionDTO reversed(final LoanTransactionType type) {
        return new LoanTransactionDTO(LOAN_OFFICE_ID, null, "88", DATE, LoanEnumerations.transactionType(type), TOTAL, PRINCIPAL, INTEREST,
                null, null, null, true, List.of(), List.of(), false);
    }
}
