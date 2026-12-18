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

import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.TenantDetailsService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.domain.AppUserRepositoryWrapper;
import org.apache.fineract.portfolio.businessevent.BusinessEventListener;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanAdjustTransactionBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.transaction.LoanTransactionMakeRepaymentPostBusinessEvent;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.ThirdPartyDisbursementRepaymentEvent;
import org.apache.fineract.portfolio.loanaccount.domain.ThirdPartyDisbursementRepaymentEventRepository;
import org.apache.fineract.portfolio.loanaccount.exception.LoanTransactionNotFoundException;
import org.apache.fineract.portfolio.loanproduct.domain.ThirdPartyDisbursementProvider;
import org.apache.fineract.portfolio.loanproduct.event.DisbursementPartnerWebhookPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.core.authority.mapping.NullAuthoritiesMapper;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@EnableScheduling
@RequiredArgsConstructor
public class ThirdPartyDisbursementRepaymentEventService {

    private static final Logger LOG = LoggerFactory.getLogger(ThirdPartyDisbursementRepaymentEventService.class);

    private static final String KIFIYA = "KIFIYA";
    private static final String INTEREST_CANCELLATION = "FUTURE_INTEREST_CANCELLATION";
    private static final String INTEREST_CANCELLATION_REVERSAL = "INTEREST_CANCELLATION_REVERSAL";

    private final BusinessEventNotifierService businessEventNotifierService;
    private final ThirdPartyDisbursementRepaymentEventRepository eventRepository;
    private final DisbursementPartnerWebhookPublisher webhookPublisher;
    private final TenantDetailsService tenantDetailsService;
    private final TransactionTemplate transactionTemplate;
    private final AppUserRepositoryWrapper appUserRepositoryWrapper;
    private final LoanTransactionRepository loanTransactionRepository;
    private GrantedAuthoritiesMapper authoritiesMapper = new NullAuthoritiesMapper();

    @PostConstruct
    public void subscribe() {
        this.businessEventNotifierService.addPostBusinessEventListener(LoanTransactionMakeRepaymentPostBusinessEvent.class,
                new RepaymentListener());
        this.businessEventNotifierService.addPostBusinessEventListener(LoanAdjustTransactionBusinessEvent.class, new AdjustmentListener());
    }

    @Transactional
    public void enqueueRepayment(final LoanTransaction transaction) {
        if (transaction == null || !LoanTransactionType.REPAYMENT.equals(transaction.getTypeOf()) || transaction.isReversed()
                || transaction.isReversalTransaction()) {
            return;
        }
        enqueue(transaction, "REPAYMENT");
    }

    @Transactional
    public void enqueueReversal(final LoanTransaction transaction) {
        if (transaction == null || !LoanTransactionType.REPAYMENT.equals(transaction.getTypeOf()) || !transaction.isReversalTransaction()) {
            return;
        }
        enqueue(transaction, "REPAYMENT_REVERSAL");
    }

    @Transactional
    public void queueExistingInterestCancellation(final String provider, final Long loanId, final Long transactionId) {
        if (!KIFIYA.equals(provider)) {
            throw new LoanTransactionNotFoundException(transactionId, loanId);
        }
        final LoanTransaction cancellation = this.loanTransactionRepository
                .findActivePartnerTransactionForUpdate(loanId, transactionId, provider, LoanTransactionType.FUTURE_INTEREST_CANCELLATION)
                .orElseThrow(() -> new LoanTransactionNotFoundException(transactionId, loanId));
        this.eventRepository.findByLoanTransactionIdAndAction(transactionId, INTEREST_CANCELLATION)
                .ifPresentOrElse(ThirdPartyDisbursementRepaymentEvent::requeueFailedDelivery,
                        () -> enqueue(cancellation, INTEREST_CANCELLATION));
    }

    private void enqueueInterestCancellations(final Loan loan, final Long settlingTransactionId) {
        if (loan == null || !KIFIYA.equals(ThirdPartyDisbursementProvider.normalize(loan.getThirdPartyDisbursementProvider()))) {
            return;
        }
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!LoanTransactionType.FUTURE_INTEREST_CANCELLATION.equals(transaction.getTypeOf()) || transaction.getId() == null) {
                continue;
            }
            if (transaction.isReversed()) {
                if (this.eventRepository.existsByLoanTransactionIdAndAction(transaction.getId(), INTEREST_CANCELLATION)) {
                    enqueue(transaction, INTEREST_CANCELLATION_REVERSAL);
                }
            } else if (settlingTransactionId == null || Objects.equals(settlingTransactionId, transaction.getOriginalTransactionId())) {
                enqueue(transaction, INTEREST_CANCELLATION);
            }
        }
    }

    private void enqueue(final LoanTransaction transaction, final String action) {
        final Loan loan = transaction.getLoan();
        final String partnerCode = loan == null ? null : ThirdPartyDisbursementProvider.normalize(loan.getThirdPartyDisbursementProvider());
        if (partnerCode == null || this.eventRepository.existsByLoanTransactionIdAndAction(transaction.getId(), action)) {
            return;
        }
        final String eventId = UUID.randomUUID().toString();
        this.eventRepository.save(new ThirdPartyDisbursementRepaymentEvent(transaction.getId(), partnerCode, eventId, action,
                eventPayload(transaction, partnerCode, action, eventId)));
    }

    private static String eventPayload(final LoanTransaction transaction, final String partnerCode, final String action,
            final String eventId) {
        final Loan loan = transaction.getLoan();
        final JsonObject payload = new JsonObject();
        payload.addProperty("loanId", loan.getId());
        payload.addProperty("loanAccountNo", loan.getAccountNumber());
        payload.addProperty("externalId", loan.getExternalId());
        payload.addProperty("clientId", loan.getClient() == null ? null : loan.getClient().getId());
        payload.addProperty("transactionId", transaction.getId());
        payload.addProperty("originalTransactionId", transaction.getOriginalTransactionId());
        final boolean cancellation = INTEREST_CANCELLATION.equals(action) || INTEREST_CANCELLATION_REVERSAL.equals(action);
        final BigDecimal amount = transaction.getAmount(loan.getCurrency()).getAmount();
        payload.addProperty("amount", cancellation ? BigDecimal.ZERO : amount);
        payload.addProperty("principalPortion", transaction.getPrincipalPortion());
        payload.addProperty("interestPortion", cancellation ? BigDecimal.ZERO : transaction.getInterestPortion(loan.getCurrency()).getAmount());
        if (cancellation) {
            payload.addProperty("transactionType", LoanTransactionType.FUTURE_INTEREST_CANCELLATION.name());
            payload.addProperty("interestCancelled", amount);
        }
        payload.addProperty("feePortion", transaction.getFeeChargesPortion(loan.getCurrency()).getAmount());
        payload.addProperty("penaltyPortion", transaction.getPenaltyChargesPortion(loan.getCurrency()).getAmount());
        payload.addProperty("outstandingBalance", transaction.getOutstandingLoanBalance());
        payload.addProperty("currencyCode", loan.getCurrency().getCode());
        payload.addProperty("transactionDate", transaction.getTransactionDate().toString());
        payload.addProperty("reversed", transaction.isReversed() || transaction.isReversalTransaction());
        payload.addProperty("reversalTransaction", transaction.isReversalTransaction());
        final JsonObject envelope = new JsonObject();
        envelope.addProperty("eventId", eventId);
        envelope.addProperty("eventType", "CBS_LOAN_REPAYMENT");
        envelope.addProperty("action", action);
        envelope.addProperty("occurredAt", Instant.now().toString());
        envelope.addProperty("source", "CBS");
        envelope.addProperty("partnerCode", partnerCode);
        envelope.addProperty("schemaVersion", 1);
        envelope.add("payload", payload);
        return envelope.toString();
    }


    // @Scheduled threads have no tenant, so without this the routing datasource falls back to fineract_tenants;
    // the transaction starts per tenant, after the tenant is set, because it binds the connection when it begins
    @Scheduled(fixedDelayString = "${fineract.third-party-disbursement.repayment-webhook-delay-ms:60000}")
    public void deliverPending() {
        for (final FineractPlatformTenant tenant : this.tenantDetailsService.findAllTenants()) {
            try {
                ThreadLocalContextUtil.setTenant(tenant);
                // Config reads require an authenticated user; scheduler threads have none (same as Quartz jobs).
                final AppUser user = this.appUserRepositoryWrapper.fetchSystemUser();
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, user.getPassword(),
                        this.authoritiesMapper.mapAuthorities(user.getAuthorities())));
                this.transactionTemplate.executeWithoutResult(status -> deliverPendingForCurrentTenant());
            } catch (final Exception e) {
                LOG.error("Delivering pending partner repayment events failed for tenant {}: {}", tenant.getTenantIdentifier(),
                        e.getMessage(), e);
            } finally {
                SecurityContextHolder.clearContext();
                ThreadLocalContextUtil.clearTenant();
            }
        }
    }

    private void deliverPendingForCurrentTenant() {
        final List<ThirdPartyDisbursementRepaymentEvent> pending = this.eventRepository.findPending(OffsetDateTime.now(ZoneOffset.UTC));
        for (final ThirdPartyDisbursementRepaymentEvent event : pending) {
            if (this.webhookPublisher.publishRaw(event.getPartnerCode(), event.getEventId(), event.getPayload())) {
                event.markDelivered();
            } else {
                event.markRetry("Partner webhook delivery failed or is not configured.");
            }
        }
    }

    private final class RepaymentListener implements BusinessEventListener<LoanTransactionMakeRepaymentPostBusinessEvent> {
        @Override
        public void onBusinessEvent(final LoanTransactionMakeRepaymentPostBusinessEvent event) {
            final LoanTransaction repayment = event.get();
            enqueueRepayment(repayment);
            if (repayment != null && repayment.getId() != null && !repayment.isReversed() && !repayment.isReversalTransaction()) {
                enqueueInterestCancellations(repayment.getLoan(), repayment.getId());
            }
        }
    }

    private final class AdjustmentListener implements BusinessEventListener<LoanAdjustTransactionBusinessEvent> {
        @Override
        public void onBusinessEvent(final LoanAdjustTransactionBusinessEvent event) {
            enqueueReversal(event.get().getNewTransactionDetail());
            enqueueInterestCancellations(event.get().getTransactionToAdjust().getLoan(), null);
        }
    }
}
