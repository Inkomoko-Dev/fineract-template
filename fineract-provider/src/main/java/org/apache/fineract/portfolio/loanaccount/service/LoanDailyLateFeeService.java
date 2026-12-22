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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.account.domain.AccountTransferRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferTransaction;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanApplyOverdueChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInterestRecalcualtionAdditionalDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModel;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModelPeriod;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleHistoryWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;

/**
 * What is left of the daily late-fee engine (CGLT-181) after CGLT-852 put the overdue penalty back on 2% of each overdue
 * installment's principal ({@code LoanWritePlatformServiceJpaRepositoryImpl#applyOverdueChargesForLoan}, 18 Dec 2026):
 * <ul>
 * <li>{@link #finalizeOverdueCharges}: finishes a run of the overdue penalty job (schedule, replay, GL, event);</li>
 * <li>{@link #validatePenaltyChargeAgainstCap}: a manually added penalty may not take the loan's penalties past the
 * disbursed principal.</li>
 * </ul>
 * The daily and flat monthly posting were removed. Their records in {@code m_loan_daily_late_fee} stay; late-fee rectify
 * still reads and writes that table.
 */
@Service
@RequiredArgsConstructor
public class LoanDailyLateFeeService {

    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanTransactionRepository loanTransactionRepository;
    private final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository;
    private final JournalEntryWritePlatformService journalEntryWritePlatformService;
    private final AccountTransferRepository accountTransferRepository;
    private final BusinessEventNotifierService businessEventNotifierService;
    private final LoanUtilService loanUtilService;
    private final LoanScheduleHistoryWritePlatformService loanScheduleHistoryWritePlatformService;
    private final LoanAccountDomainService loanAccountDomainService;

    private static final class OverdueChargeRunState {

        private boolean changed;
        private boolean runInterestRecalculation;
        private LocalDate recalculateFrom;
        private LocalDate lastChargeDate;

        private void markChanged() {
            this.changed = true;
        }

        private void includeRecalculateFrom(final LocalDate date) {
            if (date == null) {
                return;
            }
            if (this.recalculateFrom == null || this.recalculateFrom.isAfter(date)) {
                this.recalculateFrom = date;
            }
        }

        private void includeLastChargeDate(final LocalDate date) {
            if (date == null) {
                return;
            }
            if (this.lastChargeDate == null || this.lastChargeDate.isBefore(date)) {
                this.lastChargeDate = date;
            }
        }
    }

    /**
     * CGLT-852: finishes a run of the per-installment overdue charge
     * ({@code LoanWritePlatformServiceJpaRepositoryImpl#applyOverdueChargesForLoan}) the same way this service finishes
     * its own: recalculate or replay the schedule, save, post the journal entries and notify.
     */
    public void finalizeOverdueCharges(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds, final boolean runInterestRecalculation, final LocalDate recalculateFrom,
            final LocalDate lastChargeDate) {
        final OverdueChargeRunState processingState = new OverdueChargeRunState();
        processingState.markChanged();
        processingState.runInterestRecalculation = runInterestRecalculation;
        processingState.includeRecalculateFrom(recalculateFrom);
        processingState.includeLastChargeDate(lastChargeDate);
        finishOverdueChargeRun(loan, existingTransactionIds, existingReversedTransactionIds, processingState);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanApplyOverdueChargeBusinessEvent(loan));
    }

    /**
     * Guards manual penalty charge additions: the loan's life-to-date penalty charges plus the new charge must not
     * exceed the disbursed-principal cap.
     */
    public void validatePenaltyChargeAgainstCap(final Loan loan, final BigDecimal penaltyChargeAmount) {
        final BigDecimal capAmount = penaltyCap(loan);
        final BigDecimal totalPenaltiesAfterCharge = calculateTotalActivePenaltyChargesCharged(loan)
                .add(defaultToZero(penaltyChargeAmount));
        if (totalPenaltiesAfterCharge.compareTo(capAmount) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.charge.penalty.cap.exceeded",
                    "Total penalty charges on the loan cannot exceed the principal disbursed.", loan.getId(),
                    totalPenaltiesAfterCharge, capAmount);
        }
    }

    /**
     * How much more automatic late fee the loan can take: the disbursed principal less every active penalty already on
     * the loan, never below zero. Used by the overdue penalty job (CGLT-852), which keeps the cap the daily engine had.
     */
    public BigDecimal remainingPenaltyCap(final Loan loan) {
        return penaltyCap(loan).subtract(calculateTotalActivePenaltyChargesCharged(loan)).max(BigDecimal.ZERO);
    }

    private BigDecimal penaltyCap(final Loan loan) {
        BigDecimal disbursedPrincipal = loan.getDisbursedAmount();
        if (disbursedPrincipal == null || disbursedPrincipal.compareTo(BigDecimal.ZERO) <= 0) {
            disbursedPrincipal = loan.getPrincpal().getAmount();
        }
        return defaultToZero(disbursedPrincipal).setScale(6, MoneyHelper.getRoundingMode());
    }

    /**
     * Life-to-date penalties charged on the loan. The cap must be enforced against every active penalty charge —
     * including legacy overdue charges and manually added penalties that have no m_loan_daily_late_fee metadata — so
     * the loan's visible penalty total can never exceed the cap.
     */
    private BigDecimal calculateTotalActivePenaltyChargesCharged(final Loan loan) {
        BigDecimal totalPenaltyCharges = BigDecimal.ZERO;
        for (LoanCharge loanCharge : loan.charges()) {
            if (loanCharge.isPenaltyCharge() && loanCharge.isActive()) {
                totalPenaltyCharges = totalPenaltyCharges.add(defaultToZero(loanCharge.amount()));
            }
        }
        return totalPenaltyCharges;
    }

    private BigDecimal defaultToZero(final BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private void finishOverdueChargeRun(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds, final OverdueChargeRunState processingState) {
        if (!processingState.changed) {
            return;
        }

        boolean reprocessRequired = true;
        LocalDate recalculateFrom = processingState.recalculateFrom == null ? DateUtils.getBusinessLocalDate()
                : processingState.recalculateFrom;
        final LocalDate recalculatedTill = loan.fetchInterestRecalculateFromDate();
        if (recalculateFrom.isAfter(recalculatedTill)) {
            recalculateFrom = recalculatedTill;
        }

        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            if (processingState.runInterestRecalculation && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
                runScheduleRecalculation(loan, recalculateFrom);
                reprocessRequired = false;
            }
            updateOriginalSchedule(loan);
        }

        if (reprocessRequired) {
            addInstallmentIfPenaltyAppliedAfterLastDueDate(loan, processingState.lastChargeDate);
            final ChangedTransactionDetail changedTransactionDetail = loan.reprocessTransactions();
            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    loan.addLoanTransaction(mapEntry.getValue());
                    updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
            }
            saveLoanWithDataIntegrityViolationChecks(loan);
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);

        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled() && processingState.runInterestRecalculation
                && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
            this.loanAccountDomainService.recalculateAccruals(loan);
        }
    }

    static void addInstallmentIfPenaltyAppliedAfterLastDueDate(final Loan loan, final LocalDate lastChargeDate) {
        if (lastChargeDate != null) {
            List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
            LoanRepaymentScheduleInstallment lastInstallment = loan.fetchRepaymentScheduleInstallment(installments.size());
            if (lastChargeDate.isAfter(lastInstallment.getDueDate())) {
                if (lastInstallment.isRecalculatedInterestComponent()) {
                    installments.remove(lastInstallment);
                    lastInstallment = loan.fetchRepaymentScheduleInstallment(installments.size());
                }
                boolean recalculatedInterestComponent = true;
                BigDecimal principal = BigDecimal.ZERO;
                BigDecimal interest = BigDecimal.ZERO;
                BigDecimal feeCharges = BigDecimal.ZERO;
                BigDecimal penaltyCharges = BigDecimal.ONE;
                final Set<LoanInterestRecalcualtionAdditionalDetails> compoundingDetails = null;
                LoanRepaymentScheduleInstallment newEntry = new LoanRepaymentScheduleInstallment(loan, installments.size() + 1,
                        lastInstallment.getDueDate(), lastChargeDate, principal, interest, feeCharges, penaltyCharges,
                        recalculatedInterestComponent, compoundingDetails);
                loan.addLoanRepaymentScheduleInstallment(newEntry);
            }
        }
    }

    private void runScheduleRecalculation(final Loan loan, final LocalDate recalculateFrom) {
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            ScheduleGeneratorDTO generatorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
            ChangedTransactionDetail changedTransactionDetail = loan
                    .handleRegenerateRepaymentScheduleWithInterestRecalculation(generatorDTO);
            saveLoanWithDataIntegrityViolationChecks(loan);
            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    loan.addLoanTransaction(mapEntry.getValue());
                    updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
            }
        }
    }

    private void updateOriginalSchedule(final Loan loan) {
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            final LocalDate recalculateFrom = null;
            ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
            createAndSaveLoanScheduleArchive(loan, scheduleGeneratorDTO);
        }
    }

    private void createAndSaveLoanScheduleArchive(final Loan loan, final ScheduleGeneratorDTO scheduleGeneratorDTO) {
        LoanRescheduleRequest loanRescheduleRequest = null;
        LoanScheduleModel loanScheduleModel = loan.regenerateScheduleModel(scheduleGeneratorDTO);
        List<LoanRepaymentScheduleInstallment> installments = retrieveRepaymentScheduleFromModel(loanScheduleModel);
        this.loanScheduleHistoryWritePlatformService.createAndSaveLoanScheduleArchive(installments, loan, loanRescheduleRequest);
    }

    private List<LoanRepaymentScheduleInstallment> retrieveRepaymentScheduleFromModel(final LoanScheduleModel model) {
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
        for (final LoanScheduleModelPeriod scheduledLoanInstallment : model.getPeriods()) {
            if (scheduledLoanInstallment.isRepaymentPeriod()) {
                final LoanRepaymentScheduleInstallment installment = new LoanRepaymentScheduleInstallment(null,
                        scheduledLoanInstallment.periodNumber(), scheduledLoanInstallment.periodFromDate(),
                        scheduledLoanInstallment.periodDueDate(), scheduledLoanInstallment.principalDue(),
                        scheduledLoanInstallment.interestDue(), scheduledLoanInstallment.feeChargesDue(),
                        scheduledLoanInstallment.penaltyChargesDue(), scheduledLoanInstallment.isRecalculatedInterestComponent(),
                        scheduledLoanInstallment.getLoanCompoundingDetails());
                installments.add(installment);
            }
        }
        return installments;
    }

    private void saveLoanWithDataIntegrityViolationChecks(final Loan loan) {
        try {
            this.loanRepositoryWrapper.save(loan);
        } catch (final JpaSystemException | DataIntegrityViolationException e) {
            final Throwable realCause = e.getCause();
            final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
            final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource("loan.transaction");
            if (realCause.getMessage().toLowerCase().contains("external_id_unique")) {
                baseDataValidator.reset().parameter("externalId").failWithCode("value.must.be.unique");
            }
            if (!dataValidationErrors.isEmpty()) {
                throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.",
                        dataValidationErrors, e);
            }
        }
    }

    private void postJournalEntries(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds) {
        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);
        boolean isAccountTransfer = false;
        final Map<String, Object> accountingBridgeData = loan.deriveAccountingBridgeData(applicationCurrency.toData(),
                existingTransactionIds, existingReversedTransactionIds, isAccountTransfer);
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(accountingBridgeData);
    }

    private void updateLoanTransaction(final Long loanTransactionId, final LoanTransaction newLoanTransaction) {
        final AccountTransferTransaction transferTransaction = this.accountTransferRepository.findByToLoanTransactionId(loanTransactionId);
        if (transferTransaction != null) {
            transferTransaction.updateToLoanTransaction(newLoanTransaction);
            this.accountTransferRepository.save(transferTransaction);
        }
    }
}
