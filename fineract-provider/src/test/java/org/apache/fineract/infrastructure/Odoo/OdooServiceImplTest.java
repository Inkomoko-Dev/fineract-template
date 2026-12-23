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
package org.apache.fineract.infrastructure.Odoo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import java.util.Optional;
import org.apache.fineract.accounting.journalentry.data.JournalData;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.domain.AppUserRepository;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.persistence.AfterCommitExecutor;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.ingestion.LogReporter;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.Odoo.event.ClientEventPublisher;
import org.apache.fineract.infrastructure.Odoo.event.JournalEntryEventPublisher;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionNotPostedToOdooInstanceData;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.client.api.ClientApiConstants;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.springframework.beans.factory.ObjectProvider;
import org.apache.fineract.portfolio.client.domain.FailedClientCreationOnDataMigrationRepository;
import org.apache.fineract.portfolio.loanaccount.domain.FailedLoanCreationOnDataMigrationRepository;
import org.apache.fineract.portfolio.loanaccount.domain.FailedLoanRepaymentOnDataMigrationRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanHistoricalPenaltyWaiverRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanHistoricalPenaltyWaiverRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.service.EntityDisbursementDefaultsService;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
public class OdooServiceImplTest {

    @InjectMocks
    private OdooServiceImpl odooService;

    // postJournalEntryToOddo() and postJournalEntryToOddoTask(...) both touch tenant
    // timezone / business-date thread-locals unconditionally; without this, tests here only pass
    // when another test class happens to leak that state in first
    @BeforeEach
    void setUpTenantContext() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 6, 8))));
        // genericExecutorService is populated by @PostConstruct in real use, which @InjectMocks never
        // runs — wire the mock in directly rather than relying on Mockito's field-injection heuristics
        ReflectionTestUtils.setField(odooService, "genericExecutorService", genericExecutorService);
        ReflectionTestUtils.setField(odooService, "logReporter", logReporter);
        ReflectionTestUtils.setField(odooService, "dispatchClaim", dispatchClaim);
    }

    @Mock
    private OdooJournalDispatchClaim dispatchClaim;

    @Mock
    private LogReporter logReporter;

    @AfterEach
    void tearDownTenantContext() {
        ThreadLocalContextUtil.clear();
    }

    @Mock
    private ClientRepositoryWrapper clientRepository;

    @Mock
    private ConfigurationDomainService configurationDomainService;

    @Mock
    private JournalEntryRepository journalEntryRepository;

    @Mock
    private LoanReadPlatformService loanReadPlatformService;

    @Mock
    private LoanTransactionRepository loanTransactionRepository;

    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;

    @Mock
    private EntityDisbursementDefaultsService entityDisbursementDefaultsService;

    @Mock
    private LoanHistoricalPenaltyWaiverRepository loanHistoricalPenaltyWaiverRepository;

    @Mock
    private FailedClientCreationOnDataMigrationRepository failedClientCreationOnDataMigrationRepository;

    @Mock
    private FailedLoanCreationOnDataMigrationRepository failedLoanCreationOnDataMigrationRepository;

    @Mock
    private FailedLoanRepaymentOnDataMigrationRepository failedLoanRepaymentOnDataMigrationRepository;

    @Mock
    private org.apache.fineract.accounting.provisioning.domain.ProvisionBatchJournalRepository provisionBatchJournalRepository;

    @Mock
    private AfterCommitExecutor afterCommitExecutor;

    @Mock
    private ExecutorService genericExecutorService;

    @Mock
    private AppUserRepository appUserRepository;

    @BeforeEach
    void setTenant() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
    }

    @AfterEach
    void clearTenant() {
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    public void scheduledJournalPostingFetchesAllUnpostedTransactions() throws JobExecutionException {
        given(configurationDomainService.isOdooIntegrationEnabled()).willReturn(true);
        given(loanReadPlatformService.retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo())
                .willReturn(Collections.emptyList());

        odooService.postJournalEntryToOddo();

        verify(loanReadPlatformService).retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo();
        verify(loanReadPlatformService, never()).retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(any(LocalDate.class),
                any(LocalDate.class), isNull(), isNull());
    }

    // AfterCommitExecutor.execute is static, so it runs its real "no active transaction ->
    // run immediately" fallback here — the task synchronously reaches the background
    // executor within this call, then we drive the submitted task ourselves to prove it lands
    // on the same transaction-scoped query the cron uses, not the bulk unposted-backlog scan
    @Test
    public void journalEntryTaskDefersToBackgroundExecutorAndQueriesOnlyThatTransaction() {
        final Long loanTransactionId = 42L;
        given(configurationDomainService.isOdooIntegrationEnabled()).willReturn(true);
        given(loanReadPlatformService.retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(null, null, null, null,
                loanTransactionId)).willReturn(Collections.emptyList());

        odooService.postJournalEntryToOddoTask(loanTransactionId);

        final ArgumentCaptor<Runnable> submittedTask = ArgumentCaptor.forClass(Runnable.class);
        verify(genericExecutorService).execute(submittedTask.capture());

        // simulate the executor thread actually running the submitted task
        submittedTask.getValue().run();

        verify(loanReadPlatformService).retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(null, null, null, null,
                loanTransactionId);
        verify(loanReadPlatformService, never()).retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo();
    }

    // the whole point of the fix: one round trip for a multi-line Odoo response instead of a
    // saveAndFlush per journal-entry line, which is what was driving per-message processing time
    // high enough to blow the outcome consumer's max.poll.interval.ms budget
    @Test
    public void applyOdooStatusBatchesJournalEntrySavesInOneRoundTrip() {
        JournalEntry line1 = mock(JournalEntry.class);
        given(line1.getId()).willReturn(1L);
        JournalEntry line2 = mock(JournalEntry.class);
        given(line2.getId()).willReturn(2L);
        given(journalEntryRepository.findJournalEntriesByLoanTransactionId("L555")).willReturn(List.of(line1, line2));

        String odooResponse = "{"
                + "\"cbs_journal_entry_id\":\"555\","
                + "\"responseCode\":\"POSTED\","
                + "\"journal_entry_no\":\"JE-1\","
                + "\"journalDetails\":["
                + "{\"id\":1,\"credit\":100,\"gl_account\":\"1000\"},"
                + "{\"id\":2,\"debit\":100,\"gl_account\":\"2000\"}"
                + "]}";

        odooService.updateJournalEntryWithOdooStatus(odooResponse);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JournalEntry>> savedCaptor = ArgumentCaptor.forClass(List.class);
        verify(journalEntryRepository).saveAllAndFlush(savedCaptor.capture());
        assertEquals(2, savedCaptor.getValue().size());
        verify(journalEntryRepository, never()).saveAndFlush(any(JournalEntry.class));
    }

    @Test
    public void matchingDisbursementDetailStillEnrichesEntityDefaults() {
        final JournalData journalData = new JournalData();
        journalData.setLocation("Nairobi");

        final LocalDate disbursementDate = LocalDate.of(2026, 9, 9);
        final Loan loan = mock(Loan.class);
        final LoanTransaction txn = mock(LoanTransaction.class);
        final Office office = mock(Office.class);
        final LoanDisbursementDetails detail = mock(LoanDisbursementDetails.class);
        final MonetaryCurrency currency = mock(MonetaryCurrency.class);
        final Money amount = mock(Money.class);

        when(txn.isDisbursement()).thenReturn(true);
        when(txn.getTransactionDate()).thenReturn(disbursementDate);
        when(loan.getDisbursementDetails()).thenReturn(Collections.singletonList(detail));
        when(detail.getActualDisbursementDate()).thenReturn(disbursementDate);
        when(detail.getPrincipal()).thenReturn(BigDecimal.TEN);
        when(loan.getCurrency()).thenReturn(currency);
        when(txn.getAmount(currency)).thenReturn(amount);
        when(amount.getAmount()).thenReturn(BigDecimal.TEN);

        odooService.applyDisbursementFieldsToOdooJournal(journalData, loan, txn, office);

        verify(entityDisbursementDefaultsService).enrichOdooJournalData(journalData, loan, txn, office);
    }

    @Test
    public void createdByUserEnrichesOdooJournalWithUsernameAndDisplayName() {
        final JournalData journalData = new JournalData();
        final JournalEntry entry = mock(JournalEntry.class);
        final AppUser createdBy = mock(AppUser.class);

        when(entry.getCreatedBy()).thenReturn(Optional.of(7L));
        given(appUserRepository.findById(7L)).willReturn(Optional.of(createdBy));
        when(createdBy.getUsername()).thenReturn("jdoe");
        when(createdBy.getDisplayName()).thenReturn("John Doe");

        odooService.applyCreatedByToOdooJournal(journalData, entry);

        org.junit.jupiter.api.Assertions.assertEquals("jdoe", journalData.getCreatedByUsername());
        org.junit.jupiter.api.Assertions.assertEquals("John Doe", journalData.getCreatedByDisplayName());
    }

    @Test
    public void missingCreatedByLeavesOdooJournalFieldsNull() {
        final JournalData journalData = new JournalData();
        final JournalEntry entry = mock(JournalEntry.class);

        when(entry.getCreatedBy()).thenReturn(Optional.empty());

        odooService.applyCreatedByToOdooJournal(journalData, entry);

        org.junit.jupiter.api.Assertions.assertNull(journalData.getCreatedByUsername());
        org.junit.jupiter.api.Assertions.assertNull(journalData.getCreatedByDisplayName());
    }

    @Test
    void clientSyncPayloadCarriesTheClientsCurrentState() {
        Client client = mock(Client.class);
        when(client.getId()).thenReturn(1234L);
        when(client.getDisplayName()).thenReturn("Jane Ltd");
        when(client.getMobileNo()).thenReturn(null);
        when(client.getLegalForm()).thenReturn(2);
        when(client.officeId()).thenReturn(3L);

        JsonObject payload = odooService.buildClientSyncPayload(client);

        assertEquals(1234L, payload.get("clientId").getAsLong());
        assertEquals("Jane Ltd", payload.get("displayName").getAsString());
        org.junit.jupiter.api.Assertions.assertTrue(payload.get("mobileNo").isJsonNull());
        org.junit.jupiter.api.Assertions.assertTrue(payload.get("isCompany").getAsBoolean());
        assertEquals(3L, payload.get("officeId").getAsLong());
    }

    @Test
    void createdOutcomeMarksTheClientSynced() {
        when(clientRepository.markSyncedToOdoo(1234L, 77)).thenReturn(1);

        odooService.applyClientSyncOutcome(clientOutcome("CREATED", 77));

        verify(clientRepository).markSyncedToOdoo(1234L, 77);
    }

    @Test
    void errorOutcomeLeavesTheClientUnsynced() {
        odooService.applyClientSyncOutcome(clientOutcome("ERROR", null));

        verify(clientRepository, never()).markSyncedToOdoo(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void asyncClientSyncPublishesTheClient() {
        ClientEventPublisher publisher = mock(ClientEventPublisher.class);
        ObjectProvider<ClientEventPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(publisher);
        ReflectionTestUtils.setField(odooService, "clientEventPublisher", provider);
        ReflectionTestUtils.setField(odooService, "integrationLayerDeliveryMode", "ASYNC");
        Client client = mock(Client.class);
        when(client.getId()).thenReturn(1234L);
        when(clientRepository.findOneWithNotFoundDetection(1234L)).thenReturn(client);

        odooService.syncClientToOdoo(1234L);

        verify(publisher).publish(eq(1234L), any(JsonObject.class));
    }

    @Test
    void clientUpdateOnTheIntegrationLayerOnlySyncsOdooRelevantChanges() {
        ReflectionTestUtils.setField(odooService, "integrationLayerEnabled", true);
        when(configurationDomainService.isOdooIntegrationEnabled()).thenReturn(true);
        Client client = mock(Client.class);

        odooService.postClientToOdooOnUpdateTask(Map.of("dateOfBirth", "1990-01-01"), client);
        verify(genericExecutorService, never()).execute(any());

        when(client.getId()).thenReturn(1234L);
        odooService.postClientToOdooOnUpdateTask(Map.of(ClientApiConstants.mobileNoParamName, "0788000000"), client);
        verify(client).setUpdatedToOdoo(false);
        verify(genericExecutorService).execute(any());
    }

    @Test
    void clientSyncJobStopsAtTheFirstTransportFailure() {
        ReflectionTestUtils.setField(odooService, "integrationLayerEnabled", true);
        ReflectionTestUtils.setField(odooService, "integrationLayerDeliveryMode", "ASYNC");
        @SuppressWarnings("unchecked")
        ObjectProvider<ClientEventPublisher> provider = mock(ObjectProvider.class);
        ReflectionTestUtils.setField(odooService, "clientEventPublisher", provider);
        when(configurationDomainService.isOdooIntegrationEnabled()).thenReturn(true);
        Client first = mock(Client.class);
        Client second = mock(Client.class);
        when(clientRepository.getClientByIsOdooPosted(false)).thenReturn(List.of(first, second));

        org.junit.jupiter.api.Assertions.assertThrows(JobExecutionException.class, () -> odooService.postClientsToOddo());

        verify(second, never()).getMobileNo();
    }

    @Test
    void sweepDoesNotResendATransactionAlreadyOnItsWayToOdoo() throws Exception {
        given(configurationDomainService.isOdooIntegrationEnabled()).willReturn(true);
        given(loanReadPlatformService.retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo())
                .willReturn(List.of(unpostedRepayment(3493919L)));
        given(dispatchClaim.claim(3493919L)).willReturn(false);
        final OdooServiceImpl sweep = org.mockito.Mockito.spy(odooService);

        sweep.postJournalEntryToOddo();

        verify(journalEntryRepository, never()).findJournalEntriesByIsOddoPosted(false, 3493919L);
        verify(sweep, never()).createJournalEntryToOddo(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void sweepKeepsTheClaimWhenOdooMayStillPostTheJournal() throws Exception {
        final OdooServiceImpl sweep = sweepWithOneClaimedRepayment(3493919L);
        org.mockito.Mockito.doThrow(new OdooServiceImpl.OdooDispatchAttemptedException(new java.io.IOException("read timed out")))
                .when(sweep).createJournalEntryToOddo(any(), eq(3493919L), any(), any(), any(), any(), any());

        org.junit.jupiter.api.Assertions.assertThrows(JobExecutionException.class, sweep::postJournalEntryToOddo);

        verify(dispatchClaim, never()).release(3493919L);
    }

    @Test
    void sweepReleasesTheClaimWhenNothingReachedOdoo() throws Exception {
        final OdooServiceImpl sweep = sweepWithOneClaimedRepayment(3493919L);
        org.mockito.Mockito.doThrow(new org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException(
                "error.posting.journal.entries.to.odoo.has.failed.due.to.missing.client.id.or.partner.id", "no partner"))
                .when(sweep).createJournalEntryToOddo(any(), eq(3493919L), any(), any(), any(), any(), any());

        org.junit.jupiter.api.Assertions.assertThrows(JobExecutionException.class, sweep::postJournalEntryToOddo);

        verify(dispatchClaim).release(3493919L);
    }

    @Test
    void sweepKeepsTheClaimOnceOdooAcceptedTheJournal() throws Exception {
        ReflectionTestUtils.setField(odooService, "integrationLayerEnabled", false);
        final OdooServiceImpl sweep = sweepWithOneClaimedRepayment(3493919L);
        final JsonObject queued = new JsonObject();
        queued.addProperty("success", true);
        queued.addProperty("ack", true);
        org.mockito.Mockito.doReturn(queued).when(sweep).createJournalEntryToOddo(any(), eq(3493919L), any(), any(), any(), any(),
                any());

        sweep.postJournalEntryToOddo();

        verify(dispatchClaim, never()).release(3493919L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void accrualReversalPublishesApprovedDateAndOriginalAccountCodes() throws Exception {
        final LocalDate originalDate = LocalDate.of(2026, 5, 25);
        final LocalDate approvedDate = LocalDate.of(2026, 6, 5);
        ReflectionTestUtils.setField(odooService, "integrationLayerEnabled", true);
        ReflectionTestUtils.setField(odooService, "integrationLayerDeliveryMode", "ASYNC");
        final JournalEntryEventPublisher publisher = mock(JournalEntryEventPublisher.class);
        final ObjectProvider<JournalEntryEventPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(publisher);
        ReflectionTestUtils.setField(odooService, "journalEntryEventPublisher", provider);

        final Office office = mock(Office.class);
        final Client client = mock(Client.class);
        final Loan loan = mock(Loan.class);
        final LoanTransaction accrual = mock(LoanTransaction.class);
        when(office.getId()).thenReturn(4L);
        when(client.getOdooCustomerId()).thenReturn(70);
        when(loan.getClient()).thenReturn(client);
        when(accrual.getLoan()).thenReturn(loan);
        when(accrual.getTransactionDate()).thenReturn(originalDate);
        when(loanTransactionRepository.findById(42L)).thenReturn(Optional.of(accrual));
        final JournalEntry debit = reversalLine(office, accrual, approvedDate, "101-6001", JournalEntryType.DEBIT);
        final JournalEntry credit = reversalLine(office, accrual, approvedDate, "201-6002", JournalEntryType.CREDIT);

        final JsonObject ack = odooService.createJournalEntryToOddo(List.of(debit, credit), 42L,
                LoanTransactionType.ACCRUAL.getValue().longValue(), true, "000426216", "Nairobi", null);

        assertTrue(ack.get("queued").getAsBoolean());
        final ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(publisher).publish(eq("42"), payload.capture());
        final JsonObject journal = JsonParser.parseString(payload.getValue()).getAsJsonObject().getAsJsonObject("resource");
        assertEquals(approvedDate.toString(), journal.get("entryDate").getAsString());
        assertEquals(approvedDate.toString(), journal.get("correctionDate").getAsString());
        assertTrue(journal.get("reversed").getAsBoolean());
        assertEquals(4L, journal.get("officeId").getAsLong());
        assertTrue(journal.get("ref").getAsString().endsWith(originalDate.toString()));
        final JsonObject debitItem = journal.getAsJsonArray("journalItems").get(0).getAsJsonObject();
        final JsonObject creditItem = journal.getAsJsonArray("journalItems").get(1).getAsJsonObject();
        assertEquals("101-6001", debitItem.get("accountId").getAsString());
        assertEquals("201-6002", creditItem.get("accountId").getAsString());
        assertEquals(50.0, debitItem.get("debit").getAsDouble());
        assertEquals(50.0, creditItem.get("credit").getAsDouble());
    }

    @Test
    void accrualReversalIsHeldWhenAnOriginalLineIsUnposted() throws Exception {
        given(configurationDomainService.isOdooIntegrationEnabled()).willReturn(true);
        given(loanReadPlatformService.retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo())
                .willReturn(List.of(new LoanTransactionNotPostedToOdooInstanceData(42L, 426216L, "000426216",
                        LoanTransactionType.ACCRUAL.getValue().longValue(), true, "4", LocalDate.of(2026, 5, 25), "KES", "Nairobi", 1L)));
        given(dispatchClaim.claim(42L)).willReturn(true);
        final JournalEntry original = mock(JournalEntry.class);
        when(original.isReversed()).thenReturn(true);
        given(journalEntryRepository.findJournalEntriesByIsOddoPosted(false, 42L)).willReturn(List.of(original));
        final OdooServiceImpl sweep = org.mockito.Mockito.spy(odooService);

        assertThrows(JobExecutionException.class, sweep::postJournalEntryToOddo);

        verify(dispatchClaim).release(42L);
        verify(sweep, never()).createJournalEntryToOddo(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void sweepSendsOnlyPendingAccrualReversalLinesWhenOriginalsArePosted() throws Exception {
        ReflectionTestUtils.setField(odooService, "integrationLayerEnabled", true);
        final Long transactionId = 42L;
        final Long accrualType = LoanTransactionType.ACCRUAL.getValue().longValue();
        given(configurationDomainService.isOdooIntegrationEnabled()).willReturn(true);
        given(loanReadPlatformService.retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo())
                .willReturn(List.of(new LoanTransactionNotPostedToOdooInstanceData(transactionId, 7L, "000000007", accrualType, true,
                        "4", LocalDate.of(2026, 5, 25), "KES", "Nairobi", 1L)));
        given(dispatchClaim.claim(transactionId)).willReturn(true);

        // The repository's isOddoPosted=false filter excludes the posted originals, even though they are reversed.
        final List<JournalEntry> pendingReversals = List.of(mock(JournalEntry.class), mock(JournalEntry.class));
        given(journalEntryRepository.findJournalEntriesByIsOddoPosted(false, transactionId)).willReturn(pendingReversals);
        final OdooServiceImpl sweep = org.mockito.Mockito.spy(odooService);
        final JsonObject queued = new JsonObject();
        queued.addProperty("success", true);
        queued.addProperty("ack", true);
        org.mockito.Mockito.doReturn(queued).when(sweep).createJournalEntryToOddo(pendingReversals, transactionId, accrualType, true,
                "000000007", "Nairobi", 1L);

        sweep.postJournalEntryToOddo();

        verify(sweep).createJournalEntryToOddo(pendingReversals, transactionId, accrualType, true, "000000007", "Nairobi", 1L);
        verify(dispatchClaim, never()).release(transactionId);
    }

    private static JournalEntry reversalLine(final Office office, final LoanTransaction accrual, final LocalDate date,
            final String accountCode, final JournalEntryType type) {
        final GLAccount account = mock(GLAccount.class);
        when(account.getGlCode()).thenReturn(accountCode);
        final JournalEntry line = JournalEntry.createNew(office, null, account, "KES", "L42", false, date, type,
                BigDecimal.valueOf(50), null, 1, 426216L, null, accrual, null, null, null);
        line.setCorrection(true);
        line.setCorrectionDate(date);
        return line;
    }

    @Test
    void odooRefusalReleasesTheClaimSoTheNextSweepRetries() {
        given(journalEntryRepository.findJournalEntriesByLoanTransactionId("L555")).willReturn(List.of(mock(JournalEntry.class)));

        odooService.updateJournalEntryWithOdooStatus("{\"cbs_journal_entry_id\":\"555\",\"responseCode\":\"FAILED\","
                + "\"responseMessage\":\"account not found\"}");

        verify(dispatchClaim).release(555L);
    }

    @Test
    void odooPostedAnswerLeavesTheClaimInPlace() {
        given(journalEntryRepository.findJournalEntriesByLoanTransactionId("L555")).willReturn(List.of());

        odooService.updateJournalEntryWithOdooStatus("{\"cbs_journal_entry_id\":\"555\",\"responseCode\":\"POSTED\","
                + "\"journal_entry_no\":\"JE-1\",\"journalDetails\":[]}");

        verify(dispatchClaim, never()).release(any());
    }

    private OdooServiceImpl sweepWithOneClaimedRepayment(final Long loanTransactionId) {
        given(configurationDomainService.isOdooIntegrationEnabled()).willReturn(true);
        given(loanReadPlatformService.retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo())
                .willReturn(List.of(unpostedRepayment(loanTransactionId)));
        given(dispatchClaim.claim(loanTransactionId)).willReturn(true);
        given(journalEntryRepository.findJournalEntriesByIsOddoPosted(false, loanTransactionId))
                .willReturn(List.of(mock(JournalEntry.class), mock(JournalEntry.class)));
        return org.mockito.Mockito.spy(odooService);
    }

    private static org.apache.fineract.portfolio.loanaccount.data.LoanTransactionNotPostedToOdooInstanceData unpostedRepayment(
            final Long loanTransactionId) {
        return new org.apache.fineract.portfolio.loanaccount.data.LoanTransactionNotPostedToOdooInstanceData(loanTransactionId, 431328L,
                "000431328", 2L, false, "4", LocalDate.of(2026, 11, 6), "KES", "Nairobi", 1L);
    }

    private JsonObject clientOutcome(String responseCode, Integer partnerId) {
        JsonObject outcome = new JsonObject();
        outcome.addProperty("clientId", 1234L);
        outcome.addProperty("partnerId", partnerId);
        outcome.addProperty("responseCode", responseCode);
        outcome.addProperty("responseMessage", partnerId == null ? "odoo.exceptions.AccessError: not allowed" : null);
        return outcome;
    }
}
