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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.fineract.accounting.closure.domain.GLClosure;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.journalentry.data.LoanDTO;
import org.apache.fineract.accounting.journalentry.data.LoanTransactionDTO;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.accounting.journalentry.exception.JournalEntriesNotFoundException;
import org.apache.fineract.infrastructure.Odoo.OdooService;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionEnumData;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class ReverseLoanAccrualJournalEntriesTest {

    private static final LocalDate ORIGINAL_DATE = LocalDate.of(2026, 5, 25);
    private static final LocalDate POSTING_DATE = LocalDate.of(2026, 6, 5);
    private static final BigDecimal AMOUNT = new BigDecimal("1666.67");

    @Mock
    private JournalEntryRepository glJournalEntryRepository;
    @Mock
    private AccountingProcessorHelper helper;
    @Mock
    private Office office;
    @Mock
    private GLAccount interestReceivable;
    @Mock
    private GLAccount interestIncome;
    @Mock
    private LoanTransaction loanTransaction;
    @Mock
    private ObjectProvider<OdooService> odooService;
    @Mock
    private ConfigurationDomainService configurationDomainService;
    @InjectMocks
    private JournalEntryWritePlatformServiceJpaRepositoryImpl service;

    private final Map<String, Object> bridge = Map.of("cashBasedAccountingEnabled", false, "upfrontAccrualBasedAccountingEnabled", false,
            "periodicAccrualBasedAccountingEnabled", true);

    @BeforeEach
    void setUp() {
        final Long accrualType = LoanTransactionType.ACCRUAL.getValue().longValue();
        final LoanTransactionDTO accrual = new LoanTransactionDTO(1L, null, "42", ORIGINAL_DATE,
                new LoanTransactionEnumData(accrualType, "accrual", "Accrual"), AMOUNT, null, AMOUNT, null, null, null, true, List.of(),
                List.of(), false);
        when(helper.populateLoanDtoFromMap(bridge, false, false, true))
                .thenReturn(new LoanDTO(7L, 11L, 1L, "KES", false, false, true, List.of(accrual), null));
    }

    @Test
    void offsetsAndLinksEachOriginalLineWithoutLookingUpProductMappings() {
        when(office.getId()).thenReturn(1L);
        final JournalEntry debit = original(interestReceivable, JournalEntryType.DEBIT);
        final JournalEntry credit = original(interestIncome, JournalEntryType.CREDIT);
        debit.setOddoPosted(true);
        credit.setOddoPosted(true);
        when(configurationDomainService.isOdooIntegrationEnabled()).thenReturn(true);
        when(glJournalEntryRepository.findAllByLoanTransactionIdForUpdate(42L)).thenReturn(List.of(debit, credit));
        final GLClosure closure = mock(GLClosure.class);
        when(closure.getClosingDate()).thenReturn(LocalDate.of(2026, 5, 31));
        when(helper.getLatestClosureByBranch(1L)).thenReturn(closure);
        when(helper.checkForBranchClosures(closure, ORIGINAL_DATE)).thenReturn(true);
        final OdooService delivery = mock(OdooService.class);
        when(odooService.getObject()).thenReturn(delivery);

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.reverseLoanAccrualJournalEntries(bridge, POSTING_DATE);
            assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
            verifyNoInteractions(odooService);
            TransactionSynchronizationManager.getSynchronizations().get(0).afterCommit();
            verify(delivery).postJournalEntryToOddoTask(42L);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        final ArgumentCaptor<JournalEntry> reversals = ArgumentCaptor.forClass(JournalEntry.class);
        verify(glJournalEntryRepository, times(2)).save(reversals.capture());
        final List<JournalEntry> posted = reversals.getAllValues();
        assertOffset(debit, posted.get(0), JournalEntryType.CREDIT);
        assertOffset(credit, posted.get(1), JournalEntryType.DEBIT);
        posted.forEach(entry -> {
            assertTrue(entry.isCorrection());
            assertEquals(POSTING_DATE, entry.getCorrectionDate());
        });
    }

    @Test
    void rejectsApprovedDateInClosedPeriodBeforeWritingAnyJournal() {
        when(office.getId()).thenReturn(1L);
        when(glJournalEntryRepository.findAllByLoanTransactionIdForUpdate(42L))
                .thenReturn(List.of(original(interestReceivable, JournalEntryType.DEBIT), original(interestIncome, JournalEntryType.CREDIT)));
        final GLClosure closure = mock(GLClosure.class);
        when(closure.getClosingDate()).thenReturn(POSTING_DATE);
        when(helper.getLatestClosureByBranch(1L)).thenReturn(closure);

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.reverseLoanAccrualJournalEntries(bridge, POSTING_DATE));
        verify(glJournalEntryRepository, never()).save(any(JournalEntry.class));
        verifyNoInteractions(odooService);
    }

    @Test
    void rejectsAnAccrualWithoutOriginalJournals() {
        when(glJournalEntryRepository.findAllByLoanTransactionIdForUpdate(42L)).thenReturn(List.of());

        assertThrows(JournalEntriesNotFoundException.class, () -> service.reverseLoanAccrualJournalEntries(bridge, POSTING_DATE));
        verify(glJournalEntryRepository, never()).save(any(JournalEntry.class));
    }

    @Test
    void rejectsUnpostedOriginalsWhenOdooIsEnabled() {
        when(configurationDomainService.isOdooIntegrationEnabled()).thenReturn(true);
        when(glJournalEntryRepository.findAllByLoanTransactionIdForUpdate(42L))
                .thenReturn(List.of(original(interestReceivable, JournalEntryType.DEBIT), original(interestIncome, JournalEntryType.CREDIT)));

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.reverseLoanAccrualJournalEntries(bridge, POSTING_DATE));
        verify(glJournalEntryRepository, never()).save(any(JournalEntry.class));
        verifyNoInteractions(odooService);
    }

    @Test
    void rejectsAnIncompleteUnbalancedJournal() {
        when(glJournalEntryRepository.findAllByLoanTransactionIdForUpdate(42L))
                .thenReturn(List.of(original(interestReceivable, JournalEntryType.DEBIT)));

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.reverseLoanAccrualJournalEntries(bridge, POSTING_DATE));
        verify(glJournalEntryRepository, never()).save(any(JournalEntry.class));
    }

    private JournalEntry original(final GLAccount account, final JournalEntryType type) {
        return JournalEntry.createNew(office, null, account, "KES", "L42", false, ORIGINAL_DATE, type, AMOUNT, null, 1, 7L, null,
                loanTransaction, null, null, null);
    }

    private void assertOffset(final JournalEntry original, final JournalEntry reversal, final JournalEntryType type) {
        assertSame(original.getGlAccount(), reversal.getGlAccount());
        assertSame(original.getLoanTransaction(), reversal.getLoanTransaction());
        assertEquals(POSTING_DATE, reversal.getTransactionDate());
        assertEquals(ORIGINAL_DATE, original.getTransactionDate());
        assertEquals(original.getTransactionId(), reversal.getTransactionId());
        assertEquals(original.getAmount(), reversal.getAmount());
        assertEquals(type.getValue(), reversal.getType());
        assertTrue(original.isReversed());
        assertSame(reversal, original.getReversalJournalEntry());
    }
}
