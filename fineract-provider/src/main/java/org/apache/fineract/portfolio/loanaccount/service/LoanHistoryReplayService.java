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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CGLT-819 past discounts: replays one open loan's history with today's rules, as a backdated repayment would, and posts
 * the GL for every repayment the replay reverses and re-posts. With the first entry date carried on each repayment, a
 * replay gives every early payment from before the cutoff the discount it got when it was posted, so this restores
 * discounts that earlier replays shrank.
 * <p>
 * One new transaction per loan: the loan is either fully replayed or left as it was. Closed loans are refused; restoring
 * their discounts would leave an overpayment, which needs a business decision first.
 */
@Service
@RequiredArgsConstructor
public class LoanHistoryReplayService {

    private final PlatformTransactionManager transactionManager;
    private final LoanAssembler loanAssembler;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanTransactionRepository loanTransactionRepository;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final JournalEntryWritePlatformService journalEntryWritePlatformService;
    private final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository;
    private final LoanArrearsAgingService loanArrearsAgingService;
    private final JdbcTemplate jdbcTemplate;

    @PersistenceContext
    private EntityManager entityManager;

    public CommandProcessingResult replay(final Long loanId) {
        final TransactionTemplate template = new TransactionTemplate(this.transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> replayInTransaction(loanId));
    }

    private CommandProcessingResult replayInTransaction(final Long loanId) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (!loan.isOpen()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.replay.history.loan.not.open",
                    "Only an active loan can be replayed.", loanId);
        }
        final Map<String, Object> before = totals(loanId);

        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());
        final ChangedTransactionDetail changedTransactionDetail = loan.reprocessTransactions();
        int replaced = 0;
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                loan.addLoanTransaction(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                replaced++;
            }
        }
        this.loanRepositoryWrapper.saveAndFlush(loan);
        final ApplicationCurrency currency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(loan.getCurrency());
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(
                loan.deriveAccountingBridgeData(currency.toData(), existingTransactionIds, existingReversedTransactionIds, false));

        this.entityManager.flush();
        this.entityManager.clear();
        final Loan refreshed = this.loanAssembler.assembleFrom(loanId);
        if (refreshed.isOpen() && refreshed.repaymentScheduleDetail().isInterestRecalculationEnabled()
                && refreshed.loanProduct().isArrearsBasedOnOriginalSchedule()) {
            this.loanArrearsAgingService.updateLoanArrearsAgeingDetailsWithOriginalSchedule(refreshed);
        } else {
            this.loanArrearsAgingService.updateLoanArrearsAgeingDetails(refreshed);
        }

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionsReplaced", replaced);
        changes.put("before", before);
        changes.put("after", totals(loanId));
        return new CommandProcessingResultBuilder().withEntityId(loanId).withLoanId(loanId).withOfficeId(loan.getOfficeId())
                .withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).with(changes).build();
    }

    private Map<String, Object> totals(final Long loanId) {
        final Map<String, Object> row = this.jdbcTemplate.queryForMap("select"
                + " (select coalesce(sum(s.interest_cancelled_derived), 0) from m_loan_repayment_schedule s where s.loan_id = l.id)"
                + " as interestCancelled, coalesce(l.interest_outstanding_derived, 0) as interestOutstanding,"
                + " coalesce(l.total_outstanding_derived, 0) as totalOutstanding from m_loan l where l.id = ?", loanId);
        final Map<String, Object> totals = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> entry : row.entrySet()) {
            final Object value = entry.getValue();
            totals.put(entry.getKey(), value instanceof BigDecimal amount ? amount.stripTrailingZeros().toPlainString() : value);
        }
        return totals;
    }
}
