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
import static org.junit.jupiter.api.Assertions.assertNull;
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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.TenantDetailsService;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanAdjustTransactionBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.transaction.LoanTransactionMakeRepaymentPostBusinessEvent;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierServiceImpl;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.ThirdPartyDisbursementRepaymentEvent;
import org.apache.fineract.portfolio.loanaccount.domain.ThirdPartyDisbursementRepaymentEventRepository;
import org.apache.fineract.portfolio.loanaccount.exception.LoanTransactionNotFoundException;
import org.apache.fineract.portfolio.loanproduct.event.DisbursementPartnerWebhookPublisher;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.domain.AppUserRepositoryWrapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class ThirdPartyDisbursementRepaymentEventServiceTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);
    private static final MonetaryCurrency ETB = new MonetaryCurrency("ETB", 2, 0);

    @Test
    void eventPayloadIncludesLoanExternalId() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));

        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(501L);
        when(loan.getAccountNumber()).thenReturn("000000501");
        when(loan.getExternalId()).thenReturn("KI-LOAN-77");
        when(loan.getClient()).thenReturn(null);
        when(loan.getCurrency()).thenReturn(KES);

        final LoanTransaction transaction = mock(LoanTransaction.class);
        when(transaction.getLoan()).thenReturn(loan);
        when(transaction.getId()).thenReturn(98765L);
        when(transaction.getOriginalTransactionId()).thenReturn(null);
        when(transaction.getAmount(KES)).thenReturn(Money.of(KES, new BigDecimal("1500.00")));
        when(transaction.getPrincipalPortion()).thenReturn(new BigDecimal("1200.00"));
        when(transaction.getInterestPortion(KES)).thenReturn(Money.of(KES, new BigDecimal("300.00")));
        when(transaction.getFeeChargesPortion(KES)).thenReturn(Money.of(KES, BigDecimal.ZERO));
        when(transaction.getPenaltyChargesPortion(KES)).thenReturn(Money.of(KES, BigDecimal.ZERO));
        when(transaction.getOutstandingLoanBalance()).thenReturn(new BigDecimal("8500.00"));
        when(transaction.getTransactionDate()).thenReturn(LocalDate.of(2026, 10, 2));
        when(transaction.isReversed()).thenReturn(false);
        when(transaction.isReversalTransaction()).thenReturn(false);

        final String json = ReflectionTestUtils.invokeMethod(ThirdPartyDisbursementRepaymentEventService.class, "eventPayload",
                transaction, "KIFIYA", "REPAYMENT", "7c9e6679-7425-40de-944b-e07fc1f90ae7");

        final JsonObject envelope = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("CBS_LOAN_REPAYMENT", envelope.get("eventType").getAsString());
        assertEquals("REPAYMENT", envelope.get("action").getAsString());
        final JsonObject payload = envelope.getAsJsonObject("payload");
        assertEquals("KI-LOAN-77", payload.get("externalId").getAsString());
        assertEquals(501L, payload.get("loanId").getAsLong());
        assertEquals("000000501", payload.get("loanAccountNo").getAsString());
        assertEquals(98765L, payload.get("transactionId").getAsLong());
        assertTrue(payload.get("amount").getAsBigDecimal().compareTo(new BigDecimal("1500.00")) == 0);
        assertEquals("2026-10-02", payload.get("transactionDate").getAsString());
        assertEquals(false, payload.get("reversed").getAsBoolean());
    }

    @Test
    void queuesTheExistingCancellationOnceWithoutAddingARepayment() {
        final Loan loan = cancellationLoan();
        final LoanTransaction cancellation = cancellation(loan);
        final LoanTransactionRepository transactions = mock(LoanTransactionRepository.class);
        when(transactions.findActivePartnerTransactionForUpdate(438395L, 3554241L, "KIFIYA",
                LoanTransactionType.FUTURE_INTEREST_CANCELLATION)).thenReturn(Optional.of(cancellation));
        final ThirdPartyDisbursementRepaymentEventRepository events = mock(ThirdPartyDisbursementRepaymentEventRepository.class);
        when(events.existsByLoanTransactionIdAndAction(3554241L, "FUTURE_INTEREST_CANCELLATION")).thenReturn(false, true);
        final var service = repaymentEvents(new BusinessEventNotifierServiceImpl(), events, transactions);

        service.queueExistingInterestCancellation("KIFIYA", 438395L, 3554241L);
        service.queueExistingInterestCancellation("KIFIYA", 438395L, 3554241L);

        final var saved = ArgumentCaptor.forClass(ThirdPartyDisbursementRepaymentEvent.class);
        verify(events).save(saved.capture());
        assertCancellation(saved.getValue());
    }

    @Test
    void retriesFailedCancellationWithTheSameEventId() {
        final var transactions = mock(LoanTransactionRepository.class);
        when(transactions.findActivePartnerTransactionForUpdate(438395L, 3554241L, "KIFIYA",
                LoanTransactionType.FUTURE_INTEREST_CANCELLATION)).thenReturn(Optional.of(mock(LoanTransaction.class)));
        final var events = mock(ThirdPartyDisbursementRepaymentEventRepository.class);
        final var failed = new ThirdPartyDisbursementRepaymentEvent(3554241L, "KIFIYA", "original-event-id",
                "FUTURE_INTEREST_CANCELLATION", "{}");
        for (int attempt = 0; attempt < 8; attempt++) {
            failed.markRetry("Webhook unavailable");
        }
        assertEquals("FAILED", failed.getDeliveryStatus());
        when(events.findByLoanTransactionIdAndAction(3554241L, "FUTURE_INTEREST_CANCELLATION")).thenReturn(Optional.of(failed));
        final var service = repaymentEvents(new BusinessEventNotifierServiceImpl(), events, transactions);

        service.queueExistingInterestCancellation("KIFIYA", 438395L, 3554241L);

        assertEquals("PENDING", failed.getDeliveryStatus());
        assertEquals("original-event-id", failed.getEventId());
        assertEquals(0, failed.getAttemptCount());
        verify(events, never()).save(any());
    }

    @Test
    void refusesHistoricalQueueingForAnUnrelatedPartnerOrLoan() {
        final var transactions = mock(LoanTransactionRepository.class);
        final var events = mock(ThirdPartyDisbursementRepaymentEventRepository.class);
        final var service = repaymentEvents(new BusinessEventNotifierServiceImpl(), events, transactions);

        assertThrows(LoanTransactionNotFoundException.class, () -> service.queueExistingInterestCancellation("OTHER", 438395L, 3554241L));
        verifyNoInteractions(transactions);
        assertThrows(LoanTransactionNotFoundException.class, () -> service.queueExistingInterestCancellation("KIFIYA", 123L, 3554241L));
        verifyNoInteractions(events);
    }

    @Test
    void publishesCancellationAfterTheRepaymentAndReportsItsReversal() {
        final var notifier = new BusinessEventNotifierServiceImpl();
        final var events = mock(ThirdPartyDisbursementRepaymentEventRepository.class);
        final var service = repaymentEvents(notifier, events, mock(LoanTransactionRepository.class));
        service.subscribe();
        final Loan loan = cancellationLoan();
        final LoanTransaction cancellation = cancellation(loan);
        final LoanTransaction repayment = mock(LoanTransaction.class);
        when(repayment.getId()).thenReturn(3554240L);
        when(repayment.getLoan()).thenReturn(loan);
        when(repayment.getTypeOf()).thenReturn(LoanTransactionType.REPAYMENT);
        when(repayment.getAmount(ETB)).thenReturn(Money.of(ETB, new BigDecimal("15735.95")));
        when(repayment.getInterestPortion(ETB)).thenReturn(Money.zero(ETB));
        when(repayment.getFeeChargesPortion(ETB)).thenReturn(Money.zero(ETB));
        when(repayment.getPenaltyChargesPortion(ETB)).thenReturn(Money.zero(ETB));
        when(repayment.getTransactionDate()).thenReturn(LocalDate.of(2026, 12, 10));
        when(loan.getLoanTransactions()).thenReturn(List.of(repayment, cancellation));
        when(cancellation.getTypeOf()).thenReturn(LoanTransactionType.FUTURE_INTEREST_CANCELLATION);

        notifier.notifyPostBusinessEvent(new LoanTransactionMakeRepaymentPostBusinessEvent(repayment));
        when(events.existsByLoanTransactionIdAndAction(3554241L, "FUTURE_INTEREST_CANCELLATION")).thenReturn(true);
        when(cancellation.isReversed()).thenReturn(true);
        notifier.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(new LoanAdjustTransactionBusinessEvent.Data(repayment)));

        final var saved = ArgumentCaptor.forClass(ThirdPartyDisbursementRepaymentEvent.class);
        verify(events, times(3)).save(saved.capture());
        assertEquals("REPAYMENT", saved.getAllValues().get(0).getAction());
        assertCancellation(saved.getAllValues().get(1));
        final var reversal = saved.getAllValues().get(2);
        assertEquals("INTEREST_CANCELLATION_REVERSAL", reversal.getAction());
        assertTrue(JsonParser.parseString(reversal.getPayload()).getAsJsonObject().getAsJsonObject("payload")
                .get("reversed").getAsBoolean());
    }

    private static Loan cancellationLoan() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(438395L);
        when(loan.getAccountNumber()).thenReturn("000438395");
        when(loan.getThirdPartyDisbursementProvider()).thenReturn("KIFIYA");
        when(loan.getCurrency()).thenReturn(ETB);
        return loan;
    }

    private static LoanTransaction cancellation(final Loan loan) {
        final LoanTransaction transaction = mock(LoanTransaction.class);
        when(transaction.getLoan()).thenReturn(loan);
        when(transaction.getId()).thenReturn(3554241L);
        when(transaction.getOriginalTransactionId()).thenReturn(3554240L);
        when(transaction.getAmount(ETB)).thenReturn(Money.of(ETB, new BigDecimal("682.59")));
        when(transaction.getFeeChargesPortion(ETB)).thenReturn(Money.zero(ETB));
        when(transaction.getPenaltyChargesPortion(ETB)).thenReturn(Money.zero(ETB));
        when(transaction.getOutstandingLoanBalance()).thenReturn(BigDecimal.ZERO);
        when(transaction.getTransactionDate()).thenReturn(LocalDate.of(2026, 12, 10));
        return transaction;
    }

    private static ThirdPartyDisbursementRepaymentEventService repaymentEvents(final BusinessEventNotifierService notifier,
            final ThirdPartyDisbursementRepaymentEventRepository events, final LoanTransactionRepository transactions) {
        return new ThirdPartyDisbursementRepaymentEventService(notifier, events, mock(DisbursementPartnerWebhookPublisher.class),
                mock(TenantDetailsService.class), mock(TransactionTemplate.class), mock(AppUserRepositoryWrapper.class), transactions);
    }

    private static void assertCancellation(final ThirdPartyDisbursementRepaymentEvent event) {
        assertEquals("FUTURE_INTEREST_CANCELLATION", event.getAction());
        final var payload = JsonParser.parseString(event.getPayload()).getAsJsonObject().getAsJsonObject("payload");
        assertEquals("000438395", payload.get("loanAccountNo").getAsString());
        assertEquals(3554241L, payload.get("transactionId").getAsLong());
        assertEquals(3554240L, payload.get("originalTransactionId").getAsLong());
        assertEquals("ETB", payload.get("currencyCode").getAsString());
        assertEquals(new BigDecimal("682.59"), payload.get("interestCancelled").getAsBigDecimal());
        assertEquals(BigDecimal.ZERO, payload.get("amount").getAsBigDecimal());
        assertEquals(BigDecimal.ZERO, payload.get("interestPortion").getAsBigDecimal());
    }

    @Test
    void deliverPendingAuthenticatesAsSystemUserThenClearsContext() {
        SecurityContextHolder.clearContext();
        ThreadLocalContextUtil.clearTenant();

        final AppUser systemUser = mock(AppUser.class);
        when(systemUser.getPassword()).thenReturn("secret");
        when(systemUser.getAuthorities()).thenReturn(Collections.emptyList());

        final AppUserRepositoryWrapper users = mock(AppUserRepositoryWrapper.class);
        when(users.fetchSystemUser()).thenAnswer(invocation -> {
            assertEquals("default", ThreadLocalContextUtil.getTenant().getTenantIdentifier());
            return systemUser;
        });

        final TenantDetailsService tenants = mock(TenantDetailsService.class);
        when(tenants.findAllTenants())
                .thenReturn(List.of(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null)));

        final ThirdPartyDisbursementRepaymentEventRepository events = mock(ThirdPartyDisbursementRepaymentEventRepository.class);
        when(events.findPending(any())).thenReturn(Collections.emptyList());

        final AtomicReference<Object> principalDuringDelivery = new AtomicReference<>();
        final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> {
            principalDuringDelivery.set(SecurityContextHolder.getContext().getAuthentication().getPrincipal());
            return mock(TransactionStatus.class);
        });

        final ThirdPartyDisbursementRepaymentEventService service = new ThirdPartyDisbursementRepaymentEventService(
                mock(BusinessEventNotifierService.class), events, mock(DisbursementPartnerWebhookPublisher.class), tenants,
                new TransactionTemplate(transactionManager), users, mock(LoanTransactionRepository.class));

        service.deliverPending();

        assertSame(systemUser, principalDuringDelivery.get());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNull(ThreadLocalContextUtil.getTenant());
    }
}
