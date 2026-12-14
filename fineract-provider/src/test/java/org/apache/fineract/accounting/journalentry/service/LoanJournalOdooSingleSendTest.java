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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.journalentry.data.LoanDTO;
import org.apache.fineract.accounting.journalentry.data.LoanTransactionDTO;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.infrastructure.Odoo.OdooJournalDispatchClaim;
import org.apache.fineract.infrastructure.Odoo.OdooService;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.hooks.domain.Hook;
import org.apache.fineract.infrastructure.hooks.domain.HookRepository;
import org.apache.fineract.infrastructure.hooks.event.HookEvent;
import org.apache.fineract.infrastructure.hooks.event.HookEventSource;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientAddressRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionEnumData;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class LoanJournalOdooSingleSendTest {

    private static final Long REPAYMENT = 2L;
    private static final String TRANSACTION_ID = "3493919";

    @Mock
    private JournalEntryRepository glJournalEntryRepository;

    @Mock
    private AccountingProcessorHelper helper;

    @Mock
    private AccountingProcessorForLoanFactory accountingProcessorForLoanFactory;

    @Mock
    private AccountingProcessorForLoan accountingProcessorForLoan;

    @Mock
    private ClientAddressRepositoryWrapper clientAddressRepositoryWrapper;

    @Mock
    private PlatformSecurityContext context;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private HookRepository hookRepository;

    @Mock
    private OdooJournalDispatchClaim odooJournalDispatchClaim;

    @Mock
    private ObjectProvider<OdooService> odooService;

    @InjectMocks
    private JournalEntryWritePlatformServiceJpaRepositoryImpl service;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 11, 6))));
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        ThreadLocalContextUtil.clear();
    }

    @Test
    public void oneRepaymentIsSentToOdooExactlyOnceAfterCommit() {
        givenARepaymentWithJournalEntries();

        this.service.createJournalEntriesForLoan(cashAccountingBridgeData());
        final List<TransactionSynchronization> afterCommitTasks = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        afterCommitTasks.forEach(TransactionSynchronization::afterCommit);

        assertEquals(1, afterCommitTasks.size());
        final ArgumentCaptor<HookEvent> sent = ArgumentCaptor.forClass(HookEvent.class);
        verify(this.eventPublisher).publishEvent(sent.capture());
        final HookEventSource source = (HookEventSource) sent.getValue().getSource();
        assertEquals("JOURNALENTRY", source.getEntityName());
        assertEquals("CREATE", source.getActionName());
        assertTrue(sent.getValue().getPayload().contains("Transaction ID : L" + TRANSACTION_ID));
    }

    @Test
    public void theWebhookClaimsTheJournalBeforeSendingItToOdoo() {
        givenARepaymentWithJournalEntries();
        givenAnActiveJournalHook();
        when(this.odooJournalDispatchClaim.claim(Long.valueOf(TRANSACTION_ID))).thenReturn(true);

        commitAndRunAfterCommitTasks();

        verify(this.odooJournalDispatchClaim).claim(Long.valueOf(TRANSACTION_ID));
        verify(this.eventPublisher).publishEvent(any(HookEvent.class));
    }

    @Test
    public void theWebhookDoesNotSendAJournalAlreadyOnItsWayToOdoo() {
        givenARepaymentWithJournalEntries();
        givenAnActiveJournalHook();
        when(this.odooJournalDispatchClaim.claim(Long.valueOf(TRANSACTION_ID))).thenReturn(false);

        commitAndRunAfterCommitTasks();

        verifyNoInteractions(this.eventPublisher);
    }

    @Test
    public void withoutAnActiveJournalHookNothingIsClaimedSoTheSweepSendsItAtOnce() {
        givenARepaymentWithJournalEntries();
        when(this.hookRepository.findAllHooksListeningToEvent("JOURNALENTRY", "CREATE")).thenReturn(Collections.emptyList());

        commitAndRunAfterCommitTasks();

        verifyNoInteractions(this.odooJournalDispatchClaim);
    }

    @Test
    void sendsCreditBalanceRefundThroughTheScheduledDispatchPathWithoutPreclaiming() {
        final var transaction = mock(LoanTransactionDTO.class);
        when(transaction.getTransactionId()).thenReturn(TRANSACTION_ID);
        when(transaction.getOfficeId()).thenReturn(120L);
        when(transaction.getTransactionType()).thenReturn(new LoanTransactionEnumData(
                LoanTransactionType.CREDIT_BALANCE_REFUND.getValue().longValue(), "creditBalanceRefund", "Credit Balance Refund"));
        final var loan = new LoanDTO(431328L, 4L, 1L, "KES", true, false, false, List.of(transaction), null);
        when(this.helper.populateLoanDtoFromMap(any(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(loan);
        when(this.accountingProcessorForLoanFactory.determineProcessor(loan)).thenReturn(this.accountingProcessorForLoan);
        final var sharedDispatch = mock(OdooService.class);
        when(this.odooService.getObject()).thenReturn(sharedDispatch);
        givenAnActiveJournalHook();

        commitAndRunAfterCommitTasks();

        verify(sharedDispatch).postJournalEntryToOddoTask(Long.valueOf(TRANSACTION_ID));
        verifyNoInteractions(this.odooJournalDispatchClaim, this.eventPublisher);
    }

    private void givenAnActiveJournalHook() {
        when(this.hookRepository.findAllHooksListeningToEvent("JOURNALENTRY", "CREATE")).thenReturn(List.of(mock(Hook.class)));
    }

    private void commitAndRunAfterCommitTasks() {
        this.service.createJournalEntriesForLoan(cashAccountingBridgeData());
        final List<TransactionSynchronization> afterCommitTasks = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        afterCommitTasks.forEach(TransactionSynchronization::afterCommit);
    }

    @Test
    public void nothingIsSentToOdooBeforeTheTransactionCommits() {
        givenARepaymentWithJournalEntries();

        this.service.createJournalEntriesForLoan(cashAccountingBridgeData());

        verifyNoInteractions(this.eventPublisher);
    }

    private Map<String, Object> cashAccountingBridgeData() {
        final Map<String, Object> bridgeData = new HashMap<>();
        bridgeData.put("cashBasedAccountingEnabled", true);
        bridgeData.put("upfrontAccrualBasedAccountingEnabled", false);
        bridgeData.put("periodicAccrualBasedAccountingEnabled", false);
        return bridgeData;
    }

    private void givenARepaymentWithJournalEntries() {
        final LoanTransactionDTO repayment = new LoanTransactionDTO(120L, null, TRANSACTION_ID, LocalDate.of(2026, 11, 6),
                new LoanTransactionEnumData(REPAYMENT, "repayment", "Repayment"), BigDecimal.valueOf(76000), BigDecimal.valueOf(70500),
                BigDecimal.valueOf(5500), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, Collections.emptyList(),
                Collections.emptyList(), false);
        final LoanDTO loanDTO = new LoanDTO(431328L, 4L, 1L, "KES", true, false, false, Collections.singletonList(repayment), null);
        when(this.helper.populateLoanDtoFromMap(any(), anyBoolean(), anyBoolean(), anyBoolean())).thenReturn(loanDTO);
        when(this.accountingProcessorForLoanFactory.determineProcessor(loanDTO)).thenReturn(this.accountingProcessorForLoan);

        final Office office = mock(Office.class);
        when(office.getId()).thenReturn(120L);
        when(this.helper.getOfficeById(120L)).thenReturn(office);

        final Client client = mock(Client.class);
        when(client.getId()).thenReturn(594191L);
        when(client.getOdooCustomerId()).thenReturn(999);
        when(client.getDisplayName()).thenReturn("Repaying Client");

        final GLAccount glAccount = mock(GLAccount.class);
        when(glAccount.getGlCode()).thenReturn("1110-5976");

        final JournalEntry entry = mock(JournalEntry.class);
        when(entry.getCurrencyCode()).thenReturn("KES");
        when(entry.getGlAccount()).thenReturn(glAccount);
        when(entry.getClient()).thenReturn(client);
        when(entry.getAmount()).thenReturn(BigDecimal.valueOf(76000));
        when(entry.getType()).thenReturn(1);
        when(this.glJournalEntryRepository.findJournalEntriesByLoanTransactionId("L" + TRANSACTION_ID))
                .thenReturn(Collections.singletonList(entry));

        final AppUser user = mock(AppUser.class);
        when(user.getDisplayName()).thenReturn("IT Devs");
        when(this.context.authenticatedUser()).thenReturn(user);
    }
}
