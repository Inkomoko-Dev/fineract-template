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
package org.apache.fineract.portfolio.loanaccount.loanschedule.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonQuery;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobExecuter;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.jobs.service.JobRunner;
import org.apache.fineract.organisation.monetary.data.CurrencyData;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.service.CurrencyReadPlatformService;
import org.apache.fineract.portfolio.accountdetails.domain.AccountType;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanMultiDisburseChoice;
import org.apache.fineract.portfolio.loanaccount.domain.TrancheReleaseRules;
import org.apache.fineract.portfolio.loanaccount.domain.TrancheScheduleRules;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallmentRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleTransactionProcessorFactory;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionReprocess;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionReprocessRepository;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.LoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanScheduleData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanSchedulePeriodData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanTopUpData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanApplicationTerms;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModel;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModelPeriod;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModelRepaymentPeriod;
import org.apache.fineract.portfolio.loanaccount.serialization.CalculateLoanScheduleQueryFromApiJsonHelper;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanApplicationCommandFromApiJsonHelper;
import org.apache.fineract.portfolio.loanaccount.service.LoanAssembler;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.LoanUtilService;
import org.apache.fineract.portfolio.loanproduct.LoanProductConstants;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRepository;
import org.apache.fineract.portfolio.loanproduct.exception.LoanProductNotFoundException;
import org.apache.fineract.portfolio.loanproduct.serialization.LoanProductDataValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.CollectionUtils;

@Service
@Transactional
public class LoanScheduleCalculationPlatformServiceImpl implements LoanScheduleCalculationPlatformService {

    private static final Logger LOG = LoggerFactory.getLogger(LoanScheduleCalculationPlatformServiceImpl.class);
    private final CalculateLoanScheduleQueryFromApiJsonHelper fromApiJsonDeserializer;
    private final LoanScheduleAssembler loanScheduleAssembler;
    private final FromJsonHelper fromJsonHelper;
    private final LoanProductRepository loanProductRepository;
    private final LoanProductDataValidator loanProductCommandFromApiJsonDeserializer;
    private final LoanReadPlatformService loanReadPlatformService;
    private final LoanApplicationCommandFromApiJsonHelper loanApiJsonDeserializer;
    private final LoanAssembler loanAssembler;
    private final LoanRepaymentScheduleTransactionProcessorFactory loanRepaymentScheduleTransactionProcessorFactory;
    private final ConfigurationDomainService configurationDomainService;
    private final CurrencyReadPlatformService currencyReadPlatformService;
    private final LoanUtilService loanUtilService;
    private final LoanRepaymentScheduleInstallmentRepository repaymentScheduleInstallmentRepository;

    private final LoanRepository loanRepository;

    @Autowired
    private JobExecuter jobExecuter;

    @Autowired
    private LoanTransactionReprocessRepository loanTransactionReprocessRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    public LoanScheduleCalculationPlatformServiceImpl(final CalculateLoanScheduleQueryFromApiJsonHelper fromApiJsonDeserializer,
            final LoanScheduleAssembler loanScheduleAssembler, final FromJsonHelper fromJsonHelper,
            final LoanProductRepository loanProductRepository, final LoanProductDataValidator loanProductCommandFromApiJsonDeserializer,
            final LoanReadPlatformService loanReadPlatformService, final LoanApplicationCommandFromApiJsonHelper loanApiJsonDeserializer,
            final LoanAssembler loanAssembler,
            final LoanRepaymentScheduleTransactionProcessorFactory loanRepaymentScheduleTransactionProcessorFactory,
            final ConfigurationDomainService configurationDomainService, final CurrencyReadPlatformService currencyReadPlatformService,
            final LoanUtilService loanUtilService, final LoanRepaymentScheduleInstallmentRepository repaymentScheduleInstallmentRepository,
            final LoanRepository loanRepository) {
        this.fromApiJsonDeserializer = fromApiJsonDeserializer;
        this.loanScheduleAssembler = loanScheduleAssembler;
        this.fromJsonHelper = fromJsonHelper;
        this.loanProductRepository = loanProductRepository;
        this.loanProductCommandFromApiJsonDeserializer = loanProductCommandFromApiJsonDeserializer;
        this.loanReadPlatformService = loanReadPlatformService;
        this.loanApiJsonDeserializer = loanApiJsonDeserializer;
        this.loanAssembler = loanAssembler;
        this.loanRepaymentScheduleTransactionProcessorFactory = loanRepaymentScheduleTransactionProcessorFactory;
        this.configurationDomainService = configurationDomainService;
        this.currencyReadPlatformService = currencyReadPlatformService;
        this.loanUtilService = loanUtilService;
        this.repaymentScheduleInstallmentRepository = repaymentScheduleInstallmentRepository;
        this.loanRepository = loanRepository;
    }

    @Override
    public LoanScheduleModel calculateLoanSchedule(final JsonQuery query, Boolean validateParams) {

        /***
         * TODO: Vishwas, this is probably not required, test and remove the same
         **/
        final Long productId = this.fromJsonHelper.extractLongNamed("productId", query.parsedJson());
        final LoanProduct loanProduct = this.loanProductRepository.findById(productId)
                .orElseThrow(() -> new LoanProductNotFoundException(productId));

        if (validateParams) {
            boolean isMeetingMandatoryForJLGLoans = configurationDomainService.isMeetingMandatoryForJLGLoans();
            this.loanApiJsonDeserializer.validateForCreate(query.json(), isMeetingMandatoryForJLGLoans, loanProduct);
        }

        Long numberOfRepaymentsToCarryForward = this.fromJsonHelper.extractLongNamed("numberOfRepaymentsToCarryForward",
                query.parsedJson());
        if (numberOfRepaymentsToCarryForward == null) {
            numberOfRepaymentsToCarryForward = 0L;
        }

        this.fromApiJsonDeserializer.validate(query.json(), numberOfRepaymentsToCarryForward.intValue());

        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource("loan");

        if (loanProduct.useBorrowerCycle()) {
            final Long clientId = this.fromJsonHelper.extractLongNamed("clientId", query.parsedJson());
            final Long groupId = this.fromJsonHelper.extractLongNamed("groupId", query.parsedJson());
            Integer cycleNumber = 0;
            if (clientId != null) {
                cycleNumber = this.loanReadPlatformService.retriveLoanCounter(clientId, loanProduct.getId());
            } else if (groupId != null) {
                cycleNumber = this.loanReadPlatformService.retriveLoanCounter(groupId, AccountType.GROUP.getValue(), loanProduct.getId());
            }
            this.loanProductCommandFromApiJsonDeserializer.validateMinMaxConstraints(query.parsedJson(), baseDataValidator, loanProduct,
                    cycleNumber);
        } else {
            this.loanProductCommandFromApiJsonDeserializer.validateMinMaxConstraints(query.parsedJson(), baseDataValidator, loanProduct);
        }
        if (!dataValidationErrors.isEmpty()) {
            throw new PlatformApiDataValidationException(dataValidationErrors);
        }

        final LoanScheduleModel model = this.loanScheduleAssembler.assembleLoanScheduleFrom(query.parsedJson());
        return applyLoanTranchePreview(model, query.parsedJson(), loanProduct);
    }

    private LoanScheduleModel applyLoanTranchePreview(final LoanScheduleModel model, final JsonElement element,
            final LoanProduct loanProduct) {
        if (model == null || loanProduct == null || !LoanMultiDisburseChoice.selected(loanProduct.isMultiDisburseLoan(),
                LoanMultiDisburseChoice.requested(this.fromJsonHelper, element))) {
            return model;
        }
        BigDecimal requestRepayment = null;
        if (this.fromJsonHelper.parameterExists(LoanProductConstants.FIRST_INSTALLMENT_PRINCIPAL, element)) {
            requestRepayment = this.fromJsonHelper.extractBigDecimalWithLocaleNamed(LoanProductConstants.FIRST_INSTALLMENT_PRINCIPAL,
                    element);
        }
        final Integer grace = this.fromJsonHelper.extractIntegerWithLocaleNamed("graceOnPrincipalPayment", element);
        final int digits = loanProduct.getCurrency() == null ? 2 : loanProduct.getCurrency().getDigitsAfterDecimal();
        final Boolean requestAsPercentage = this.fromJsonHelper.parameterExists(LoanProductConstants.FIRST_INSTALLMENT_AS_PERCENTAGE, element)
                ? this.fromJsonHelper.extractBooleanNamed(LoanProductConstants.FIRST_INSTALLMENT_AS_PERCENTAGE, element)
                : null;
        final BigDecimal approvedAmount = this.fromJsonHelper.extractBigDecimalWithLocaleNamed("principal", element);
        final BigDecimal firstInstallment = requestRepayment != null
                ? TrancheScheduleRules.firstRepaymentPrincipal(requestRepayment, Boolean.TRUE.equals(requestAsPercentage), approvedAmount,
                        digits)
                : TrancheScheduleRules.firstRepaymentPrincipal(loanProduct.getFirstInstallmentPrincipal(),
                        Boolean.TRUE.equals(loanProduct.getFirstInstallmentAsPercentage()), approvedAmount, digits);
        if (firstInstallment == null) {
            return model;
        }
        final List<LoanScheduleModelRepaymentPeriod> repayments = new ArrayList<>();
        for (final LoanScheduleModelPeriod period : model.getPeriods()) {
            if (period.isRepaymentPeriod() && !period.isRecalculatedInterestComponent()
                    && period instanceof LoanScheduleModelRepaymentPeriod) {
                repayments.add((LoanScheduleModelRepaymentPeriod) period);
            }
        }
        final BigDecimal schedulePrincipal = previewFirstTrancheAmount(element, loanProduct, digits);
        final List<BigDecimal> principals = TrancheScheduleRules.installmentPrincipals(schedulePrincipal, firstInstallment,
                grace == null ? 0 : grace, repayments.size(), digits);
        BigDecimal remaining = schedulePrincipal == null ? BigDecimal.ZERO
                : schedulePrincipal.max(BigDecimal.ZERO).setScale(digits, RoundingMode.HALF_UP);
        for (int i = 0; i < repayments.size(); i++) {
            remaining = remaining.subtract(principals.get(i));
            repayments.get(i).replacePrincipalAndOutstanding(principals.get(i), remaining);
        }
        return model.withExpectedPrincipal(schedulePrincipal);
    }

    private BigDecimal previewFirstTrancheAmount(final JsonElement element, final LoanProduct loanProduct, final int digits) {
        final BigDecimal loanPrincipal = this.fromJsonHelper.extractBigDecimalWithLocaleNamed("principal", element);
        if (this.fromJsonHelper.parameterExists(LoanProductConstants.TRANCHE_PRINCIPAL_PERCENTAGES, element)) {
            final String raw = this.fromJsonHelper.extractStringNamed(LoanProductConstants.TRANCHE_PRINCIPAL_PERCENTAGES, element);
            if (raw != null && !raw.isBlank()) {
                final List<BigDecimal> split = TrancheReleaseRules.principals(loanPrincipal, TrancheReleaseRules.parsePercentages(raw),
                        digits);
                if (!split.isEmpty()) {
                    return split.get(0);
                }
            }
        }
        final List<TrancheReleaseRules.PlannedTranche> planned = new ArrayList<>();
        if (this.fromJsonHelper.parameterExists("disbursementData", element)) {
            final JsonArray rows = this.fromJsonHelper.extractJsonArrayNamed("disbursementData", element);
            final Locale locale = this.fromJsonHelper.extractLocaleParameter(element.getAsJsonObject());
            if (rows != null) {
                for (final JsonElement rowElement : rows) {
                    if (!rowElement.isJsonObject()) {
                        continue;
                    }
                    final JsonObject row = rowElement.getAsJsonObject();
                    final BigDecimal principal = this.fromJsonHelper.extractBigDecimalNamed("principal", row, locale);
                    Boolean principalAsPercentage = null;
                    if (row.has(LoanApiConstants.PRINCIPAL_AS_PERCENTAGE)
                            && row.get(LoanApiConstants.PRINCIPAL_AS_PERCENTAGE).isJsonPrimitive()) {
                        principalAsPercentage = row.get(LoanApiConstants.PRINCIPAL_AS_PERCENTAGE).getAsBoolean();
                    }
                    BigDecimal principalPercentage = null;
                    if (row.has(LoanApiConstants.PRINCIPAL_PERCENTAGE) && row.get(LoanApiConstants.PRINCIPAL_PERCENTAGE).isJsonPrimitive()
                            && !row.get(LoanApiConstants.PRINCIPAL_PERCENTAGE).getAsString().isBlank()) {
                        principalPercentage = row.get(LoanApiConstants.PRINCIPAL_PERCENTAGE).getAsBigDecimal();
                    }
                    planned.add(new TrancheReleaseRules.PlannedTranche(false, principal, principalAsPercentage, principalPercentage));
                }
            }
        }
        if (!planned.isEmpty()) {
            final List<BigDecimal> resolved = TrancheReleaseRules.resolvePrincipals(loanPrincipal, planned,
                    loanProduct.getFirstTrancheAsPercentage(), loanProduct.getFirstTrancheAmount(), digits);
            if (resolved != null && !resolved.isEmpty()) {
                return resolved.get(0);
            }
            if (planned.get(0).principal != null) {
                return planned.get(0).principal;
            }
        }
        if (Boolean.TRUE.equals(loanProduct.getFirstTrancheAsPercentage())) {
            return TrancheReleaseRules.percentageOf(loanPrincipal, loanProduct.getFirstTrancheAmount(), digits);
        }
        return loanProduct.getFirstTrancheAmount();
    }

    @Override
    public void updateFutureSchedule(LoanScheduleData loanScheduleData, final Long loanId) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);

        LocalDate today = DateUtils.getBusinessLocalDate();
        final LoanRepaymentScheduleTransactionProcessor loanRepaymentScheduleTransactionProcessor = loanRepaymentScheduleTransactionProcessorFactory
                .determineProcessor(loan.transactionProcessingStrategy());

        if (!loan.repaymentScheduleDetail().isInterestRecalculationEnabled() || loan.isNpa() || !loan.status().isActive()
                || !loanRepaymentScheduleTransactionProcessor.isInterestFirstRepaymentScheduleTransactionProcessor()) {
            return;
        }

        if (loan.isMultiDisburmentLoan()) {
            BigDecimal disbursedAmount = loan.getDisbursedAmount();
            BigDecimal principalRepaid = loan.getLoanSummary().getTotalPrincipalRepaid();
            BigDecimal principalWrittenOff = loan.getLoanSummary().getTotalPrincipalWrittenOff();
            if (disbursedAmount.subtract(principalWrittenOff).subtract(principalRepaid).compareTo(BigDecimal.ZERO) <= 0) {
                return;
            }
        }
        MonetaryCurrency currency = loan.getCurrency();
        Money totalPrincipal = Money.zero(currency);
        final List<LoanSchedulePeriodData> futureInstallments = new ArrayList<>();
        List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        for (final LoanRepaymentScheduleInstallment currentInstallment : installments) {
            if (currentInstallment.isNotFullyPaidOff()) {
                if (!currentInstallment.getDueDate().isAfter(today)) {
                    totalPrincipal = totalPrincipal.plus(currentInstallment.getPrincipalOutstanding(currency));
                }
            }
        }
        LoanApplicationTerms loanApplicationTerms = constructLoanApplicationTerms(loan);
        LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment = this.loanScheduleAssembler.calculatePrepaymentAmount(currency,
                today, loanApplicationTerms, loan, loan.getOfficeId(), loanRepaymentScheduleTransactionProcessor);
        Money totalAmount = totalPrincipal.plus(loanRepaymentScheduleInstallment.getFeeChargesOutstanding(currency))
                .plus(loanRepaymentScheduleInstallment.getPenaltyChargesOutstanding(currency));
        Money interestDue = Money.zero(currency);
        if (loanRepaymentScheduleInstallment.isInterestDue(currency)) {
            interestDue = loanRepaymentScheduleInstallment.getInterestOutstanding(currency);
            totalAmount = totalAmount.plus(interestDue);
        }
        boolean isNewPaymentRequired = loanRepaymentScheduleInstallment.isInterestDue(currency) || totalPrincipal.isGreaterThanZero();

        LoanScheduleModel model = this.loanScheduleAssembler.assembleForInterestRecalculation(loanApplicationTerms, loan.getOfficeId(),
                loan, loanRepaymentScheduleTransactionProcessor, loan.fetchInterestRecalculateFromDate());
        LoanScheduleData scheduleDate = model.toData();
        Collection<LoanSchedulePeriodData> periodDatas = scheduleDate.getPeriods();
        for (LoanSchedulePeriodData periodData : periodDatas) {
            if ((periodData.periodDueDate().isEqual(today) || periodData.periodDueDate().isAfter(today)) && isNewPaymentRequired) {
                LoanSchedulePeriodData loanSchedulePeriodData = LoanSchedulePeriodData.repaymentOnlyPeriod(periodData.periodNumber(),
                        periodData.periodFromDate(), periodData.periodDueDate(), totalPrincipal.getAmount(),
                        periodData.principalLoanBalanceOutstanding(), interestDue.getAmount(),
                        loanRepaymentScheduleInstallment.getFeeChargesCharged(currency).getAmount(),
                        loanRepaymentScheduleInstallment.getPenaltyChargesCharged(currency).getAmount(), totalAmount.getAmount(),
                        totalPrincipal.plus(interestDue).getAmount());
                futureInstallments.add(loanSchedulePeriodData);
                isNewPaymentRequired = false;
            } else if (periodData.periodDueDate().isAfter(today)) {
                futureInstallments.add(periodData);
            }

        }
        loanScheduleData.updateFuturePeriods(futureInstallments);
    }

    @Override
    @Transactional(readOnly = true)
    public LoanScheduleData generateLoanScheduleForVariableInstallmentRequest(Long loanId, final String json) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        this.loanScheduleAssembler.assempleVariableScheduleFrom(loan, json);
        return constructLoanScheduleData(loan);
    }

    private LoanScheduleData constructLoanScheduleData(Loan loan) {
        Collection<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        final List<LoanSchedulePeriodData> installmentData = new ArrayList<>();
        final MonetaryCurrency currency = loan.getCurrency();
        Money outstanding = loan.getPrincpal();

        List<LoanDisbursementDetails> disbursementDetails = new ArrayList<>();
        if (loan.isMultiDisburmentLoan()) {
            disbursementDetails = loan.getDisbursementDetails();
            outstanding = outstanding.zero();
        }
        Money principal = outstanding;
        Iterator<LoanDisbursementDetails> disbursementItr = disbursementDetails.iterator();
        LoanDisbursementDetails loanDisbursementDetails = null;
        if (disbursementItr.hasNext()) {
            loanDisbursementDetails = disbursementItr.next();
        }

        Money totalInterest = principal.zero();
        Money totalCharge = principal.zero();
        Money totalPenalty = principal.zero();

        for (LoanRepaymentScheduleInstallment installment : installments) {
            if (loanDisbursementDetails != null
                    && !loanDisbursementDetails.expectedDisbursementDateAsLocalDate().isAfter(installment.getDueDate())) {
                outstanding = outstanding.plus(loanDisbursementDetails.principal());
                principal = principal.plus(loanDisbursementDetails.principal());
                if (disbursementItr.hasNext()) {
                    loanDisbursementDetails = disbursementItr.next();
                } else {
                    loanDisbursementDetails = null;
                }
            }
            outstanding = outstanding.minus(installment.getPrincipal(currency));
            LoanSchedulePeriodData loanSchedulePeriodData = LoanSchedulePeriodData.repaymentOnlyPeriod(installment.getInstallmentNumber(),
                    installment.getFromDate(), installment.getDueDate(), installment.getPrincipal(currency).getAmount(),
                    outstanding.getAmount(), installment.getInterestCharged(currency).getAmount(),
                    installment.getFeeChargesCharged(currency).getAmount(), installment.getPenaltyChargesCharged(currency).getAmount(),
                    installment.getDue(currency).getAmount(), installment.getTotalPrincipalAndInterest(currency).getAmount());
            installmentData.add(loanSchedulePeriodData);
            totalInterest = totalInterest.plus(installment.getInterestCharged(currency));
            totalCharge = totalCharge.plus(installment.getFeeChargesCharged(currency));
            totalPenalty = totalPenalty.plus(installment.getPenaltyChargesCharged(currency));
        }

        CurrencyData currencyData = this.currencyReadPlatformService.retrieveCurrency(currency.getCode());

        LoanScheduleData scheduleData = new LoanScheduleData(currencyData, installmentData,
                loan.getLoanRepaymentScheduleDetail().getNumberOfRepayments(), principal.getAmount(), principal.getAmount(),
                totalInterest.getAmount(), totalCharge.getAmount(), totalPenalty.getAmount(),
                principal.plus(totalCharge).plus(totalInterest).plus(totalPenalty).getAmount());

        return scheduleData;
    }

    private LoanApplicationTerms constructLoanApplicationTerms(final Loan loan) {
        final LocalDate recalculateFrom = null;
        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
        LoanApplicationTerms loanApplicationTerms = loan.constructLoanApplicationTerms(scheduleGeneratorDTO);
        return loanApplicationTerms;
    }

    @Override
    public LoanTopUpData calculateTopUpCarryForwardSchedules(final JsonQuery query) {

        final Long loanIdToClose = this.fromJsonHelper.extractLongNamed("loanIdToClose", query.parsedJson());
        final Boolean isTopup = this.fromJsonHelper.extractBooleanNamed("isTopup", query.parsedJson());
        final Boolean loanTermIncludesToppedUpLoanTerm = this.fromJsonHelper.extractBooleanNamed("loanTermIncludesToppedUpLoanTerm",
                query.parsedJson());

        Integer schedulesToCarryForward = 0;

        if (loanIdToClose != null && isTopup != null && loanTermIncludesToppedUpLoanTerm != null && isTopup
                && loanTermIncludesToppedUpLoanTerm) {

            final List<LoanRepaymentScheduleInstallment> schedulesToCarryForwards = this.repaymentScheduleInstallmentRepository
                    .findPendingLoanRepaymentScheduleInstallmentForTopUp(loanIdToClose, DateUtils.getLocalDateOfTenant());

            if (!CollectionUtils.isEmpty(schedulesToCarryForwards)) {
                schedulesToCarryForward = schedulesToCarryForwards.size();
                LOG.info("Loan Term To Be Carried Forward :-" + schedulesToCarryForward);
            }
        }
        return new LoanTopUpData(schedulesToCarryForward);
    }

    @Override
    @CronTarget(jobName = JobName.REPROCESS_LOAN_TRANSACTIONS)
    public void reprocessLoanTransactionsAndSchedule() throws JobExecutionException {
        final List<Pair<Long, Long>> loanIds = this.loanReadPlatformService.getLoansForReprocessing();
        final List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        final TransactionTemplate perItemTx = new TransactionTemplate(this.transactionManager);
        perItemTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        jobExecuter.executeJob(loanIds, new LoanTransactionReprocessRunner(errors, perItemTx));
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    private void reprocessOneLoan(final Pair<Long, Long> loanPair, final List<Throwable> errors, final TransactionTemplate perItemTx) {
        final long startTime = System.currentTimeMillis();
        final Long reprocessId = loanPair.getLeft();
        final Long loanId = loanPair.getRight();

        final Optional<LoanTransactionReprocess> reprocessOptional = this.loanTransactionReprocessRepository.findById(reprocessId);
        if (reprocessOptional.isEmpty()) {
            final String message = "Loan transaction reprocess record not found for id " + reprocessId;
            LOG.error(message);
            errors.add(new IllegalStateException(message));
            return;
        }

        Throwable failure = null;
        String exceptionString = null;
        try {
            perItemTx.executeWithoutResult(status -> {
                final Loan loan = this.loanAssembler.assembleFrom(loanId);
                loan.restoreLoanScheduleAndTransactions();
                this.loanRepository.save(loan);
            });
        } catch (final RuntimeException ex) {
            failure = ex;
            exceptionString = ex.getMessage();
            LOG.error("Error occured while reprocessing loan reprocess id {} and loan id {}", reprocessId, loanId, ex);
        }

        final long duration = System.currentTimeMillis() - startTime;
        final String capturedExceptionString = exceptionString;
        final boolean success = failure == null;
        try {
            perItemTx.executeWithoutResult(status -> {
                final LoanTransactionReprocess reprocess = this.loanTransactionReprocessRepository.findById(reprocessId)
                        .orElseThrow(() -> new IllegalStateException("Loan transaction reprocess record not found for id " + reprocessId));
                reprocess.setExceptionMessage(capturedExceptionString);
                reprocess.setProcessDuration(duration);
                reprocess.setProcessedOnDate(DateUtils.getLocalDateTimeOfTenant());
                if (success) {
                    reprocess.setProcessed(true);
                }
                this.loanTransactionReprocessRepository.save(reprocess);
            });
        } catch (final RuntimeException ex) {
            LOG.error("Failed to persist reprocess outcome for reprocess id {}", reprocessId, ex);
            errors.add(ex);
            return;
        }

        if (failure != null) {
            errors.add(failure);
        }
    }

    private class LoanTransactionReprocessRunner implements JobRunner<List<Pair<Long, Long>>> {

        private final List<Throwable> errors;
        private final TransactionTemplate perItemTx;

        LoanTransactionReprocessRunner(final List<Throwable> errors, final TransactionTemplate perItemTx) {
            this.errors = errors;
            this.perItemTx = perItemTx;
        }

        @Override
        public void runJob(final List<Pair<Long, Long>> loanIds, final StringBuilder sb) {
            if (!loanIds.isEmpty()) {
                loanIds.forEach(loanPair -> reprocessOneLoan(loanPair, this.errors, this.perItemTx));
            }
        }
    }
}
