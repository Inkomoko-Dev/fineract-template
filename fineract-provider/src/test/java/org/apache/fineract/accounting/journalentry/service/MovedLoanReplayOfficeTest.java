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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.accounting.common.AccountingConstants.AccrualAccountsForLoan;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.journalentry.data.LoanDTO;
import org.apache.fineract.accounting.journalentry.data.LoanTransactionDTO;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.infrastructure.Odoo.OdooServiceImpl;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A loan moved from one office (Inkomoko Kenya) to another (Capital Kenya) keeps its old transactions' office. Replays must
 * book those transactions, and their reversals, in that office, and the Odoo hooks must send the office the lines are in.
 */
class MovedLoanReplayOfficeTest {

    private static final Long OLD_OFFICE_ID = 3L;
    private static final Long LOAN_OFFICE_ID = 120L;
    private static final Long LOAN_ID = 405251L;
    private static final Long PRODUCT_ID = 11L;
    private static final String CURRENCY = "KES";
    private static final LocalDate DATE = LocalDate.of(2024, 11, 13);
    private static final BigDecimal AMOUNT = new BigDecimal("6900.000000");

    @Test
    @DisplayName("a reversal of a pre-move transaction is booked in the transaction's office, not the loan's")
    void reversalUsesTransactionOffice() {
        final AccountingProcessorHelper helper = mock(AccountingProcessorHelper.class);
        final Office oldOffice = office(OLD_OFFICE_ID);
        final Office loanOffice = office(LOAN_OFFICE_ID);
        when(helper.getOfficeById(OLD_OFFICE_ID)).thenReturn(oldOffice);
        when(helper.getOfficeById(LOAN_OFFICE_ID)).thenReturn(loanOffice);

        new AccrualBasedAccountingProcessorForLoan(helper).createJournalEntriesForLoan(loan(waiver(OLD_OFFICE_ID, true)));

        verify(helper).reverseJournalEntriesPostedForLoanTransaction(oldOffice, CURRENCY, LOAN_ID, "77", null, DATE, false, null);
        verify(helper, never()).getOfficeById(LOAN_OFFICE_ID);
    }

    @Test
    @DisplayName("a replacement of a pre-move transaction is booked in the transaction's office, not the loan's")
    void replacementUsesTransactionOffice() {
        final AccountingProcessorHelper helper = mock(AccountingProcessorHelper.class);
        final Office oldOffice = office(OLD_OFFICE_ID);
        final Office loanOffice = office(LOAN_OFFICE_ID);
        when(helper.getOfficeById(OLD_OFFICE_ID)).thenReturn(oldOffice);
        when(helper.getOfficeById(LOAN_OFFICE_ID)).thenReturn(loanOffice);
        final GLAccount receivable = mock(GLAccount.class);
        when(helper.getLinkedGLAccountForLoanProduct(PRODUCT_ID, AccrualAccountsForLoan.INTEREST_RECEIVABLE.getValue(), null))
                .thenReturn(receivable);

        new AccrualBasedAccountingProcessorForLoan(helper).createJournalEntriesForLoan(loan(waiver(OLD_OFFICE_ID, false)));

        verify(helper).createCreditJournalEntryOrReversalForLoan(oldOffice, CURRENCY, LOAN_ID, "77", DATE, AMOUNT, false, receivable,
                false, null);
        verify(helper, never()).getOfficeById(LOAN_OFFICE_ID);
    }

    @Test
    @DisplayName("a transaction with no office of its own falls back to the loan's office")
    void missingTransactionOfficeFallsBackToLoan() {
        assertEquals(LOAN_OFFICE_ID, AccrualBasedAccountingProcessorForLoan.transactionOfficeId(loan(waiver(null, false)),
                waiver(null, false)));
        assertEquals(OLD_OFFICE_ID, AccrualBasedAccountingProcessorForLoan.transactionOfficeId(loan(waiver(OLD_OFFICE_ID, false)),
                waiver(OLD_OFFICE_ID, false)));
    }

    @Test
    @DisplayName("the webhook sends the office the GL lines are booked in")
    void webhookUsesLineOffice() {
        final Office lineOffice = office(OLD_OFFICE_ID);
        final List<JournalEntry> lines = List.of(line(lineOffice), line(lineOffice));

        assertSame(lineOffice, JournalEntryWritePlatformServiceJpaRepositoryImpl.webhookOfficeFor(lines, waiver(LOAN_OFFICE_ID, false),
                loan(waiver(LOAN_OFFICE_ID, false)), office(LOAN_OFFICE_ID)));
    }

    @Test
    @DisplayName("the webhook sends nothing when the lines span offices; the daily sync posts them")
    void webhookSkipsMixedOffices() {
        final List<JournalEntry> lines = List.of(line(office(OLD_OFFICE_ID)), line(office(LOAN_OFFICE_ID)));

        assertNull(JournalEntryWritePlatformServiceJpaRepositoryImpl.webhookOfficeFor(lines, waiver(OLD_OFFICE_ID, false),
                loan(waiver(OLD_OFFICE_ID, false)), office(OLD_OFFICE_ID)));
    }

    @Test
    @DisplayName("the webhook falls back to the transaction's office when no line carries one")
    void webhookFallsBackToTransactionOffice() {
        final Office transactionOffice = office(OLD_OFFICE_ID);

        assertSame(transactionOffice, JournalEntryWritePlatformServiceJpaRepositoryImpl.webhookOfficeFor(List.of(line(null)),
                waiver(OLD_OFFICE_ID, false), loan(waiver(OLD_OFFICE_ID, false)), transactionOffice));
    }

    @Test
    @DisplayName("NOT_FOUND with nothing in Odoo closes the pending lines, as before")
    void notFoundWithNothingInOdooClosesLines() {
        final JournalEntry pending = odooLine(false, null);

        final List<JournalEntry> toSave = OdooServiceImpl.applyNotFound(List.of(pending), "3015019", "NOT_FOUND: x");

        assertEquals(List.of(pending), toSave);
        verify(pending).setOddoPosted(true);
        verify(pending).setOdooResponse("NOT_FOUND: x");
    }

    @Test
    @DisplayName("NOT_FOUND while the original is in Odoo leaves the reversal unposted and the original untouched")
    void notFoundWithOriginalInOdooStaysOpen() {
        final JournalEntry original = odooLine(true, "BNKD/2025/0048412");
        final JournalEntry reversal = odooLine(false, null);

        final List<JournalEntry> toSave = OdooServiceImpl.applyNotFound(List.of(original, reversal), "3015019",
                "NOT_FOUND: x");

        assertEquals(List.of(reversal), toSave);
        verify(reversal).setOddoPosted(false);
        verify(reversal).setOdooResponse("NOT_FOUND: x");
        verify(original, never()).setOddoPosted(anyBoolean());
        verify(original, never()).setOdooResponse(anyString());
    }

    private static Office office(final Long id) {
        final Office office = mock(Office.class);
        when(office.getId()).thenReturn(id);
        return office;
    }

    private static JournalEntry line(final Office office) {
        final JournalEntry entry = mock(JournalEntry.class);
        when(entry.getOffice()).thenReturn(office);
        return entry;
    }

    private static JournalEntry odooLine(final boolean posted, final String odooJournalId) {
        final JournalEntry entry = mock(JournalEntry.class);
        when(entry.isOddoPosted()).thenReturn(posted);
        when(entry.getOdooJournalId()).thenReturn(odooJournalId);
        return entry;
    }

    private static LoanDTO loan(final LoanTransactionDTO transaction) {
        return new LoanDTO(LOAN_ID, PRODUCT_ID, LOAN_OFFICE_ID, CURRENCY, false, false, true, List.of(transaction), null);
    }

    private static LoanTransactionDTO waiver(final Long officeId, final boolean reversed) {
        return new LoanTransactionDTO(officeId, null, "77", DATE, LoanEnumerations.transactionType(LoanTransactionType.WAIVE_INTEREST),
                AMOUNT, null, AMOUNT, null, null, null, reversed, List.of(), List.of(), false);
    }
}
