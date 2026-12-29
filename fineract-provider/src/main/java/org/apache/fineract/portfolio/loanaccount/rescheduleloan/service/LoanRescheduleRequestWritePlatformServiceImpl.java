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
package org.apache.fineract.portfolio.loanaccount.rescheduleloan.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.persistence.EntityManager;
import javax.persistence.FlushModeType;
import javax.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.codes.domain.CodeValue;
import org.apache.fineract.infrastructure.codes.domain.CodeValueRepositoryWrapper;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.data.LoanTermVariationsData;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargeRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction.ChargePaymentLineSnapshot;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentReminderRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallmentRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleTransactionProcessorFactory;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRescheduleRequestToTermVariationMapping;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanSummaryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariationType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariations;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.LoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanScheduleDTO;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.AprCalculator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.DefaultScheduledDateGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanApplicationTerms;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanRepaymentScheduleHistory;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanRepaymentScheduleHistoryRepository;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleGeneratorFactory;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleHistoryWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.RescheduleLoansApiConstants;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.data.ChargeHandlingOption;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.data.LoanRescheduleRequestDataValidator;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.exception.LoanRescheduleRequestNotFoundException;
import org.apache.fineract.portfolio.loanaccount.service.LoanArrearsAgingService;
import org.apache.fineract.portfolio.loanaccount.service.LoanAssembler;
import org.apache.fineract.portfolio.loanaccount.service.LoanReplayNoteWriter;
import org.apache.fineract.portfolio.loanaccount.service.LoanUtilService;
import org.apache.fineract.portfolio.loanaccount.service.LoanWritePlatformService;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.useradministration.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

@Service
@RequiredArgsConstructor
public class LoanRescheduleRequestWritePlatformServiceImpl implements LoanRescheduleRequestWritePlatformService {

    private static final Logger LOG = LoggerFactory.getLogger(LoanRescheduleRequestWritePlatformServiceImpl.class);

    private final CodeValueRepositoryWrapper codeValueRepositoryWrapper;
    private final PlatformSecurityContext platformSecurityContext;
    private final LoanRescheduleRequestDataValidator loanRescheduleRequestDataValidator;
    private final LoanRescheduleRequestRepository loanRescheduleRequestRepository;
    private final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository;
    private final LoanRepaymentScheduleHistoryRepository loanRepaymentScheduleHistoryRepository;
    private final LoanScheduleHistoryWritePlatformService loanScheduleHistoryWritePlatformService;
    private final LoanTransactionRepository loanTransactionRepository;
    private final JournalEntryWritePlatformService journalEntryWritePlatformService;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanAssembler loanAssembler;
    private final LoanUtilService loanUtilService;
    private final LoanRepaymentScheduleTransactionProcessorFactory loanRepaymentScheduleTransactionProcessorFactory;
    private final LoanScheduleGeneratorFactory loanScheduleFactory;
    private final LoanSummaryWrapper loanSummaryWrapper;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final DefaultScheduledDateGenerator scheduledDateGenerator = new DefaultScheduledDateGenerator();
    private final LoanAccountDomainService loanAccountDomainService;
    private final LoanRepaymentScheduleInstallmentRepository repaymentScheduleInstallmentRepository;

    private final NoteRepository noteRepository;
    private final LoanRepaymentReminderRepository loanRepaymentReminderRepository;
    private final LoanArrearsAgingService loanArrearsAgingService;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final LoanChargeRepository loanChargeRepository;
    private final ChargeRepositoryWrapper chargeRepositoryWrapper;
    private final LoanWritePlatformService loanWritePlatformService;
    private final FromJsonHelper fromApiJsonHelper;
    private final AprCalculator aprCalculator;
    private final LoanReplayNoteWriter loanReplayNoteWriter;

    @PersistenceContext
    private EntityManager entityManager;


    /**
     * create a new instance of the LoanRescheduleRequest object from the JsonCommand object and persist
     *
     * @return CommandProcessingResult object
     **/
    @Override
    @Transactional
    public CommandProcessingResult create(JsonCommand jsonCommand) {

        try {
            // get the loan id from the JsonCommand object
            final Long loanId = jsonCommand.longValueOfParameterNamed(RescheduleLoansApiConstants.loanIdParamName);

            // Serialize the pending-request check and insert for the same loan.
            this.loanRepositoryWrapper.findOneForUpdate(loanId);

            // use the loan id to get a Loan entity object
            final Loan loan = this.loanAssembler.assembleFrom(loanId);

            final LoanRescheduleRequest loanRescheduleRequest = buildRequest(jsonCommand, loan, true);
            this.loanRescheduleRequestRepository.saveAndFlush(loanRescheduleRequest);

            return new CommandProcessingResultBuilder().withCommandId(jsonCommand.commandId()).withEntityId(loanRescheduleRequest.getId())
                    .withLoanId(loan.getId()).withClientId(loan.getClientId()).withOfficeId(loan.getOfficeId())
                    .withGroupId(loan.getGroupId()).build();
        }

        catch (final JpaSystemException | DataIntegrityViolationException dve) {
            // handle the data integrity violation
            handleDataIntegrityViolation(dve);

            // return an empty command processing result object
            return CommandProcessingResult.empty();
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public BigDecimal projectTotalOutstanding(final JsonCommand jsonCommand, final boolean preserveApprovedDueDates) {
        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        this.entityManager.setFlushMode(FlushModeType.COMMIT);

        final Long loanId = jsonCommand.longValueOfParameterNamed(RescheduleLoansApiConstants.loanIdParamName);
        this.loanRepositoryWrapper.findOneForUpdate(loanId);
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        final LoanRescheduleRequest request = buildRequest(jsonCommand, loan, false);
        final JsonObject approvalParameters = new JsonObject();
        final DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern(jsonCommand.dateFormat()).withLocale(jsonCommand.extractLocale());
        approvalParameters.addProperty(RescheduleLoansApiConstants.approvedOnDateParam,
                DateUtils.getLocalDateOfTenant().format(dateFormatter));
        approvalParameters.addProperty(RescheduleLoansApiConstants.localeParamName, jsonCommand.locale());
        approvalParameters.addProperty(RescheduleLoansApiConstants.dateFormatParamName, jsonCommand.dateFormat());
        final JsonCommand approvalCommand = JsonCommand.fromExistingCommand(jsonCommand, approvalParameters);
        this.loanRescheduleRequestDataValidator.validateForApproveAction(approvalCommand, request);
        calculateReschedule(request, jsonCommand, null, preserveApprovedDueDates);
        return loan.getSummary().getTotalOutstanding();
    }

    private LoanRescheduleRequest buildRequest(final JsonCommand jsonCommand, final Loan loan, final boolean authenticateSubmitter) {
        // validate the request in the JsonCommand object passed as
        // parameter
        this.loanRescheduleRequestDataValidator.validateForCreateAction(jsonCommand, loan);

        // get the reschedule reason code value id from the JsonCommand
        // object
        final Long rescheduleReasonId = jsonCommand.longValueOfParameterNamed(RescheduleLoansApiConstants.rescheduleReasonIdParamName);

        // use the reschedule reason code value id to get a CodeValue entity
        // object
        final CodeValue rescheduleReasonCodeValue = this.codeValueRepositoryWrapper.findOneWithNotFoundDetection(rescheduleReasonId);

        // get the grace on principal integer value from the JsonCommand
        // object
        final Integer graceOnPrincipal = jsonCommand
                .integerValueOfParameterNamed(RescheduleLoansApiConstants.graceOnPrincipalParamName);

        // get the grace on interest integer value from the JsonCommand
        // object
        final Integer graceOnInterest = jsonCommand.integerValueOfParameterNamed(RescheduleLoansApiConstants.graceOnInterestParamName);

        // get the extra terms to be added at the end of the new schedule
        // from the JsonCommand object
        final Integer extraTerms = jsonCommand.integerValueOfParameterNamed(RescheduleLoansApiConstants.extraTermsParamName);

        // get the new interest rate that would be applied to the new loan
        // schedule
        final BigDecimal interestRate = jsonCommand
                .bigDecimalValueOfParameterNamed(RescheduleLoansApiConstants.newInterestRateParamName);

        // get the reschedule reason comment text from the JsonCommand
        // object
        final String rescheduleReasonComment = jsonCommand
                .stringValueOfParameterNamed(RescheduleLoansApiConstants.rescheduleReasonCommentParamName);

        // get the recalculate interest option
        final Boolean recalculateInterest = jsonCommand
                .booleanObjectValueOfParameterNamed(RescheduleLoansApiConstants.recalculateInterestParamName);

        final LocalDate endDate = jsonCommand.localDateValueOfParameterNamed(RescheduleLoansApiConstants.endDateParamName);
        final BigDecimal emi = jsonCommand.bigDecimalValueOfParameterNamed(RescheduleLoansApiConstants.emiParamName);

        // initialize set the value to null
        LocalDate submittedOnDate = null;

        BigDecimal newPrincipalDueFixedAmount = null;

        if (jsonCommand.hasParameter(RescheduleLoansApiConstants.newPrincipalDueFixedAmount)) {

            newPrincipalDueFixedAmount = jsonCommand
                    .bigDecimalValueOfParameterNamed(RescheduleLoansApiConstants.newPrincipalDueFixedAmount);
        } else if (jsonCommand.hasParameter(RescheduleLoansApiConstants.newFixedPrincipalPercentagePerInstallment)) {
            newPrincipalDueFixedAmount = fixedPrincipalAmountFromPercentage(loan, jsonCommand
                    .bigDecimalValueOfParameterNamed(RescheduleLoansApiConstants.newFixedPrincipalPercentagePerInstallment));
        }

        // check if the parameter is in the JsonCommand object
        if (jsonCommand.hasParameter(RescheduleLoansApiConstants.submittedOnDateParamName)) {
            // create a LocalDate object from the "submittedOnDate" Date
            // string
            submittedOnDate = jsonCommand.localDateValueOfParameterNamed(RescheduleLoansApiConstants.submittedOnDateParamName);
        }

        // initially set the value to null
        LocalDate rescheduleFromDate = null;

        // start point of the rescheduling exercise
        Integer rescheduleFromInstallment = null;

        // initially set the value to null
        LocalDate adjustedDueDate = null;

        // check if the parameter is in the JsonCommand object
        if (jsonCommand.hasParameter(RescheduleLoansApiConstants.rescheduleFromDateParamName)) {
            // create a LocalDate object from the "rescheduleFromDate" Date
            // string
            LocalDate localDate = jsonCommand.localDateValueOfParameterNamed(RescheduleLoansApiConstants.rescheduleFromDateParamName);

            if (localDate != null) {
                // get installment by due date
                LoanRepaymentScheduleInstallment installment = loan.getRepaymentScheduleInstallment(localDate);

                if (installment != null) {
                    rescheduleFromInstallment = installment.getInstallmentNumber();
                } else {
                    // CGLT-857: DB column reschedule_from_installment is NOT NULL — derive next installment.
                    rescheduleFromInstallment = RescheduleFromInstallmentResolver
                            .resolveInstallmentNumber(loan.getRepaymentScheduleInstallments(), localDate)
                            .orElseThrow(LoanRescheduleRequestWritePlatformServiceImpl::installmentDoesNotExistValidationException);
                }

                // update the value of the "rescheduleFromDate" variable
                rescheduleFromDate = localDate;
            }
        }

        if (jsonCommand.hasParameter(RescheduleLoansApiConstants.adjustedDueDateParamName)) {
            // create a LocalDate object from the "adjustedDueDate" Date
            // string
            adjustedDueDate = jsonCommand.localDateValueOfParameterNamed(RescheduleLoansApiConstants.adjustedDueDateParamName);
        }

        // Get repayment frequency and repayment every parameters
        final Integer repaymentEvery = jsonCommand.integerValueOfParameterNamed(RescheduleLoansApiConstants.repaymentEveryParamName);
        final Integer repaymentFrequencyType = jsonCommand.integerValueOfParameterNamed(RescheduleLoansApiConstants.repaymentFrequencyTypeParamName);
        final Boolean preserveLoanTermDuration = jsonCommand.booleanPrimitiveValueOfParameterNamed(RescheduleLoansApiConstants.preserveLoanTermDurationParamName);

        final Boolean recalculateEvenIfObligationsMet = jsonCommand
                .booleanObjectValueOfParameterNamed(RescheduleLoansApiConstants.recalculateEvenIfObligationsMetParamName);

        final LoanRescheduleRequest loanRescheduleRequest = LoanRescheduleRequest.instance(loan,
                LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue(), rescheduleFromInstallment, rescheduleFromDate,
                recalculateInterest, rescheduleReasonCodeValue, rescheduleReasonComment, submittedOnDate,
                authenticateSubmitter ? this.platformSecurityContext.authenticatedUser() : null, null, null, null, null);
        loanRescheduleRequest.setRecalculateEvenIfObligationsMet(Boolean.TRUE.equals(recalculateEvenIfObligationsMet));

        // update reschedule request to term variations mapping
        List<LoanRescheduleRequestToTermVariationMapping> loanRescheduleRequestToTermVariationMappings = new ArrayList<>();
        final Boolean isActive = false;
        final boolean isSpecificToInstallment = false;
        BigDecimal decimalValue = null;
        LocalDate dueDate = null;
        // create term variations for flat and declining balance loans
        createLoanTermVariationsForRegularLoans(loan, graceOnPrincipal, graceOnInterest, extraTerms, interestRate, rescheduleFromDate,
                adjustedDueDate, loanRescheduleRequest, loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment,
                decimalValue, dueDate, endDate, emi, newPrincipalDueFixedAmount, repaymentEvery, repaymentFrequencyType);

        // read optional parameter from request
        final JsonElement chargeHandlingObject = jsonCommand.jsonElement(RescheduleLoansApiConstants.overdueChargeHandlingParamName);
        if (chargeHandlingObject != null && !chargeHandlingObject.isJsonNull()) {
            final JsonObject chargeHandlingjson = chargeHandlingObject.getAsJsonObject();

            String chargeHandlingParam = chargeHandlingjson.get("name").getAsString();

            String chargeHandlingEnum;

            if (RescheduleLoansApiConstants.IGNORE_CHARGES.equalsIgnoreCase(chargeHandlingParam)) {
                chargeHandlingEnum = "IGNORE";
            } else if (RescheduleLoansApiConstants.CARRY_CHARGES_FORWARD.equalsIgnoreCase(chargeHandlingParam)) {
                chargeHandlingEnum = "CARRY";
            } else {
                chargeHandlingEnum = "";
            }

            ChargeHandlingOption chargeHandling = ChargeHandlingOption.fromString(chargeHandlingEnum);

            Long carryForwardChargeId = jsonCommand.longValueOfParameterNamed(
                    RescheduleLoansApiConstants.carryForwardChargeIdParamName);
            LocalDate carryForwardChargeDueDate = jsonCommand.localDateValueOfParameterNamed(
                    RescheduleLoansApiConstants.carryForwardChargeDueDateParamName);

            loanRescheduleRequest.setChargeHandling(chargeHandling);
            loanRescheduleRequest.setCarryForwardChargeId(carryForwardChargeId);
            loanRescheduleRequest.setCarryForwardChargeDueDate(carryForwardChargeDueDate);
        }

        // Set the repayment frequency and every fields
        if (repaymentEvery != null) {
            loanRescheduleRequest.setRepaymentEvery(repaymentEvery);
        }
        if (repaymentFrequencyType != null) {
            loanRescheduleRequest.setRepaymentFrequencyType(repaymentFrequencyType);
        }
        if (preserveLoanTermDuration != null) {
            loanRescheduleRequest.setPreserveLoanTermDuration(preserveLoanTermDuration);
        }
        return loanRescheduleRequest;
    }

    private void createLoanTermVariationsForRegularLoans(final Loan loan, final Integer graceOnPrincipal, final Integer graceOnInterest,
            final Integer extraTerms, final BigDecimal interestRate, LocalDate rescheduleFromDate, LocalDate adjustedDueDate,
            final LoanRescheduleRequest loanRescheduleRequest,
            List<LoanRescheduleRequestToTermVariationMapping> loanRescheduleRequestToTermVariationMappings, final Boolean isActive,
            final boolean isSpecificToInstallment, BigDecimal decimalValue, LocalDate dueDate, LocalDate endDate, final BigDecimal emi,
            final BigDecimal newPrincipalDueFixedAmount, final Integer repaymentEvery, final Integer repaymentFrequencyType) {

        if (rescheduleFromDate != null && endDate != null && emi != null) {
            createEMIVariation(loan, rescheduleFromDate, loanRescheduleRequest, loanRescheduleRequestToTermVariationMappings, isActive,
                    endDate, emi);
        }

        if (rescheduleFromDate != null && newPrincipalDueFixedAmount != null) {
            createFixedPrincipalVariation(loan, rescheduleFromDate, loanRescheduleRequest, loanRescheduleRequestToTermVariationMappings,
                    isActive, newPrincipalDueFixedAmount);
        }

        if (rescheduleFromDate != null && adjustedDueDate != null) {
            LoanTermVariations parent = null;
            final Integer termType = LoanTermVariationType.DUE_DATE.getValue();
            LocalDate originalDueDate = loan.fetchRepaymentScheduleInstallment(
                    RescheduleFromInstallmentResolver.resolveInstallmentNumber(loan.getRepaymentScheduleInstallments(), rescheduleFromDate)
                            .orElseThrow(LoanRescheduleRequestWritePlatformServiceImpl::installmentDoesNotExistValidationException))
                    .getDueDate();
            createLoanTermVariations(loanRescheduleRequest, termType, loan, originalDueDate, adjustedDueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, decimalValue, parent);
        }

        if (rescheduleFromDate != null && interestRate != null) {
            LoanTermVariations parent = null;
            final Integer termType = LoanTermVariationType.INTEREST_RATE_FROM_INSTALLMENT.getValue();
            createLoanTermVariations(loanRescheduleRequest, termType, loan, rescheduleFromDate, dueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, interestRate, parent);
        }

        if (rescheduleFromDate != null && graceOnPrincipal != null) {
            final Integer termType = LoanTermVariationType.GRACE_ON_PRINCIPAL.getValue();
            LoanTermVariations parent = null;
            parent = createLoanTermVariations(loanRescheduleRequest, termType, loan, rescheduleFromDate, dueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, BigDecimal.valueOf(graceOnPrincipal),
                    parent);

            BigDecimal extraTermsBasedOnGracePeriods = BigDecimal.valueOf(graceOnPrincipal);
            createLoanTermVariations(loanRescheduleRequest, LoanTermVariationType.EXTEND_REPAYMENT_PERIOD.getValue(), loan,
                    rescheduleFromDate, dueDate, loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment,
                    extraTermsBasedOnGracePeriods, parent);

        }

        if (rescheduleFromDate != null && graceOnInterest != null) {
            LoanTermVariations parent = null;
            final Integer termType = LoanTermVariationType.GRACE_ON_INTEREST.getValue();
            createLoanTermVariations(loanRescheduleRequest, termType, loan, rescheduleFromDate, dueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, BigDecimal.valueOf(graceOnInterest),
                    parent);
        }

        if (rescheduleFromDate != null && extraTerms != null && extraTerms != 0) {
            LoanTermVariations parent = null;
            final Integer termType = LoanTermVariationType.EXTEND_REPAYMENT_PERIOD.getValue();
            createLoanTermVariations(loanRescheduleRequest, termType, loan, rescheduleFromDate, dueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, BigDecimal.valueOf(extraTerms),
                    parent);
        }

        // The new cadence applies as soon as the adjusted installment is generated.
        final LocalDate frequencyEffectiveDate = adjustedDueDate == null ? rescheduleFromDate : adjustedDueDate;
        // Create term variations for repayment every and repayment frequency type
        if (rescheduleFromDate != null && repaymentEvery != null) {
            LoanTermVariations parent = null;
            final Integer termType = LoanTermVariationType.REPAYMENT_EVERY.getValue();
            createLoanTermVariations(loanRescheduleRequest, termType, loan, frequencyEffectiveDate, dueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, BigDecimal.valueOf(repaymentEvery),
                    parent);
        }

        if (rescheduleFromDate != null && repaymentFrequencyType != null) {
            LoanTermVariations parent = null;
            final Integer termType = LoanTermVariationType.REPAYMENT_FREQUENCY.getValue();
            createLoanTermVariations(loanRescheduleRequest, termType, loan, frequencyEffectiveDate, dueDate,
                    loanRescheduleRequestToTermVariationMappings, isActive, isSpecificToInstallment, BigDecimal.valueOf(repaymentFrequencyType),
                    parent);
        }

        loanRescheduleRequest.updateLoanRescheduleRequestToTermVariationMappings(loanRescheduleRequestToTermVariationMappings);
    }

    /**
     * Persist repayment cadence on {@code m_loan} so Account Detail matches the approved schedule (not stale product
     * fields after a frequency reschedule).
     */
    void syncLoanRepaymentCadenceFromRescheduleRequest(final Loan loan, final LoanRescheduleRequest loanRescheduleRequest) {
        if (loan == null || loanRescheduleRequest == null || loan.repaymentScheduleDetail() == null) {
            return;
        }
        if (loanRescheduleRequest.getRepaymentEvery() != null) {
            loan.repaymentScheduleDetail().setRepayEvery(loanRescheduleRequest.getRepaymentEvery());
        }
        if (loanRescheduleRequest.getRepaymentFrequencyType() != null) {
            loan.repaymentScheduleDetail().setRepaymentPeriodFrequencyType(
                    org.apache.fineract.portfolio.common.domain.PeriodFrequencyType.fromInt(loanRescheduleRequest.getRepaymentFrequencyType()));
        }
        syncLoanRepaymentCount(loan);
    }

    private void syncLoanRepaymentCount(final Loan loan) {
        final List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        if (installments != null && !installments.isEmpty()) {
            loan.updateNumberOfRepayments((int) installments.stream()
                    .filter(installment -> loan.getExpectedMaturityDate() == null
                            || !installment.getDueDate().isAfter(loan.getExpectedMaturityDate()))
                    .count());
        }
    }

    private void createEMIVariation(Loan loan, LocalDate rescheduleFromDate, LoanRescheduleRequest loanRescheduleRequest,
            List<LoanRescheduleRequestToTermVariationMapping> loanRescheduleRequestToTermVariationMappings, Boolean isActive,
            LocalDate endDate, BigDecimal emi) {
        LoanTermVariations parent = null;
        LocalDate rescheduleFromLocDate = rescheduleFromDate;
        LocalDate endDateLocDate = endDate;
        final Integer termType = LoanTermVariationType.EMI_AMOUNT.getValue();
        List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        for (LoanRepaymentScheduleInstallment installment : installments) {
            if (installment.getDueDate().isEqual(rescheduleFromLocDate) || installment.getDueDate().isEqual(endDateLocDate)
                    || (installment.getDueDate().isAfter(rescheduleFromLocDate) && installment.getDueDate().isBefore(endDateLocDate))) {
                createLoanTermVariations(loanRescheduleRequest, termType, loan, installment.getDueDate(), installment.getDueDate(),
                        loanRescheduleRequestToTermVariationMappings, isActive, true, emi, parent);
            }
            if (installment.getDueDate().isAfter(endDateLocDate)) {
                break;
            }
        }
    }

    static BigDecimal fixedPrincipalAmountFromPercentage(final Loan loan, final BigDecimal percentage) {
        return loan.getPrincpal().percentageOf(percentage, MoneyHelper.getRoundingMode()).getAmount();
    }

    private void createFixedPrincipalVariation(Loan loan, LocalDate rescheduleFromDate, LoanRescheduleRequest loanRescheduleRequest,
            List<LoanRescheduleRequestToTermVariationMapping> loanRescheduleRequestToTermVariationMappings, Boolean isActive,
            BigDecimal principalAmount) {
        LoanTermVariations parent = null;
        LocalDate rescheduleFromLocDate = rescheduleFromDate;
        final Integer termType = LoanTermVariationType.PRINCIPAL_DUE_FIXED_AMOUNT.getValue();
        List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        for (LoanRepaymentScheduleInstallment installment : installments) {
            if (installment.getDueDate().isEqual(rescheduleFromLocDate) || installment.getDueDate().isAfter(rescheduleFromLocDate)) {
                createLoanTermVariations(loanRescheduleRequest, termType, loan, installment.getDueDate(), installment.getDueDate(),
                        loanRescheduleRequestToTermVariationMappings, isActive, true, principalAmount, parent);
            }
        }
    }

    private LoanTermVariations createLoanTermVariations(LoanRescheduleRequest loanRescheduleRequest, final Integer termType,
            final Loan loan, LocalDate rescheduleFromDate, LocalDate adjustedDueDate,
            List<LoanRescheduleRequestToTermVariationMapping> loanRescheduleRequestToTermVariationMappings, final Boolean isActive,
            final boolean isSpecificToInstallment, final BigDecimal decimalValue, LoanTermVariations parent) {
        LoanTermVariations loanTermVariation = new LoanTermVariations(termType, rescheduleFromDate, decimalValue, adjustedDueDate,
                isSpecificToInstallment, loan, loan.getLoanStatus(), isActive, parent);
        loan.getLoanTermVariations().add(loanTermVariation);
        loanRescheduleRequestToTermVariationMappings
                .add(LoanRescheduleRequestToTermVariationMapping.createNew(loanRescheduleRequest, loanTermVariation));
        return loanTermVariation;
    }

    private LoanRescheduleRequest lockRequestForDecision(final Long requestId) {
        final Long loanId = this.loanRescheduleRequestRepository.findLoanIdByRequestId(requestId)
                .orElseThrow(() -> new LoanRescheduleRequestNotFoundException(requestId));
        // Create, approve and reject acquire the same loan lock before locking requests.
        this.loanRepositoryWrapper.findOneForUpdate(loanId);
        return this.loanRescheduleRequestRepository.findRequestForUpdate(requestId)
                .orElseThrow(() -> new LoanRescheduleRequestNotFoundException(requestId));
    }

    @Override
    @Transactional
    public CommandProcessingResult approve(final JsonCommand jsonCommand) {
        return approve(jsonCommand, false);
    }

    @Override
    @Transactional
    public CommandProcessingResult approve(final JsonCommand jsonCommand, final boolean preserveApprovedDueDates) {
        try {
            final Long loanRescheduleRequestId = jsonCommand.entityId();

            final LoanRescheduleRequest loanRescheduleRequest = lockRequestForDecision(loanRescheduleRequestId);

            // validate the request in the JsonCommand object passed as
            // parameter
            this.loanRescheduleRequestDataValidator.validateForApproveAction(jsonCommand, loanRescheduleRequest);

            final AppUser appUser = this.platformSecurityContext.authenticatedUser();
            final Map<String, Object> changes = new LinkedHashMap<>();

            LocalDate approvedOnDate = jsonCommand.localDateValueOfParameterNamed("approvedOnDate");
            final DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern(jsonCommand.dateFormat())
                    .withLocale(jsonCommand.extractLocale());

            changes.put("locale", jsonCommand.locale());
            changes.put("dateFormat", jsonCommand.dateFormat());
            changes.put("approvedOnDate", approvedOnDate.format(dateTimeFormatter));
            changes.put("approvedByUserId", appUser.getId());

            Loan loan = loanRescheduleRequest.getLoan();
            changes.put("previousRepaymentSchedule", repaymentScheduleAuditSnapshot(loan));
            final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
            final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());

            final Collection<LoanRepaymentScheduleHistory> loanRepaymentScheduleHistoryList = this.loanScheduleHistoryWritePlatformService
                    .createLoanScheduleArchive(loan.getRepaymentScheduleInstallments(), loan, loanRescheduleRequest);
            loanRepaymentScheduleHistoryList.forEach(history -> history.supersededOn(approvedOnDate));

            final RescheduleCalculation calculation = calculateReschedule(loanRescheduleRequest, jsonCommand, changes, preserveApprovedDueDates);
            final ChangedTransactionDetail changedTransactionDetail = calculation.changedTransactions();

            this.loanRepaymentScheduleHistoryRepository.saveAll(loanRepaymentScheduleHistoryList);

            loan.updateRescheduledByUser(appUser);
            loan.updateRescheduledOnDate(DateUtils.getBusinessLocalDate());

            // update the status of the request
            loanRescheduleRequest.approve(appUser, approvedOnDate);

            if (calculation.carryForwardCharge() != null) {
                this.loanChargeRepository.saveAndFlush(calculation.carryForwardCharge());
                loanRescheduleRequest.setCreatedCarryForwardChargeId(calculation.carryForwardCharge().getId());
            }

            // update the loan object
            loan = saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    // update loan with references to the newly created
                    // transactions
                    loan.addLoanTransaction(mapEntry.getValue());
                    this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
                this.loanReplayNoteWriter.record(loan, changedTransactionDetail, "loan reschedule approval");
            }
            prepareTransactionChargePaymentLinesForJournal(loan, existingTransactionIds, existingReversedTransactionIds,
                    calculation.chargePaymentSnapshots());
            postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);

            this.loanAccountDomainService.recalculateAccruals(loan, true);
            this.loanRescheduleRequestRepository.flush();
            this.loanArrearsAgingService.refreshLoanArrearsAgeingDetails(loan);

            return new CommandProcessingResultBuilder().withCommandId(jsonCommand.commandId()).withEntityId(loanRescheduleRequestId)
                    .withLoanId(loanRescheduleRequest.getLoan().getId()).with(changes).withClientId(loan.getClientId())
                    .withOfficeId(loan.getOfficeId()).withGroupId(loan.getGroupId()).build();
        }

        catch (final JpaSystemException | DataIntegrityViolationException dve) {
            // handle the data integrity violation
            handleDataIntegrityViolation(dve);

            // return an empty command processing result object
            return CommandProcessingResult.empty();
        }
    }

    private record RescheduleCalculation(ChangedTransactionDetail changedTransactions,
            Map<Long, List<ChargePaymentLineSnapshot>> chargePaymentSnapshots, LoanCharge carryForwardCharge) {}

    private RescheduleCalculation calculateReschedule(final LoanRescheduleRequest loanRescheduleRequest, final JsonCommand jsonCommand,
            final Map<String, Object> changes, final boolean preserveApprovedDueDates) {
        final Loan loan = loanRescheduleRequest.getLoan();
        final List<LocalDate> approvedDueDates = preserveApprovedDueDates ? loan.getContractualRepaymentDueDates() : List.of();
        final ChargeHandlingOption chargeHandling = loanRescheduleRequest.getChargeHandling();
        final BigDecimal totalChargesOutstanding = sumOutstandingOverdueCharges(loan, loanRescheduleRequest.getRescheduleFromDate());

        final ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan,
                loanRescheduleRequest.getRescheduleFromDate());

        final LoanApplicationTerms loanApplicationTerms = loan.constructLoanApplicationTerms(scheduleGeneratorDTO);

        LocalDate rescheduleFromDate = null;
        Set<LoanTermVariations> activeLoanTermVariations = loan.getActiveLoanTermVariations();
        LoanTermVariations dueDateVariationInCurrentRequest = loanRescheduleRequest.getDueDateTermVariationIfExists();
        if (dueDateVariationInCurrentRequest != null && activeLoanTermVariations != null) {
            LocalDate fromScheduleDate = dueDateVariationInCurrentRequest.fetchTermApplicaDate();
            LocalDate currentScheduleDate = fromScheduleDate;
            LocalDate modifiedScheduleDate = dueDateVariationInCurrentRequest.fetchDateValue();
            Map<LocalDate, LocalDate> changeMap = new HashMap<>();
            changeMap.put(currentScheduleDate, modifiedScheduleDate);
            for (LoanTermVariations activeLoanTermVariation : activeLoanTermVariations) {
                if (activeLoanTermVariation.getTermType().isDueDateVariation()
                        && activeLoanTermVariation.fetchDateValue().equals(dueDateVariationInCurrentRequest.fetchTermApplicaDate())) {
                    activeLoanTermVariation.markAsInactive();
                    rescheduleFromDate = activeLoanTermVariation.fetchTermApplicaDate();
                    dueDateVariationInCurrentRequest.setTermApplicableFrom(rescheduleFromDate);
                } else if (!activeLoanTermVariation.fetchTermApplicaDate().isBefore(fromScheduleDate)) {
                    while (currentScheduleDate.isBefore(activeLoanTermVariation.fetchTermApplicaDate())) {
                        currentScheduleDate = this.scheduledDateGenerator.generateNextRepaymentDate(currentScheduleDate,
                                loanApplicationTerms, false);
                        modifiedScheduleDate = this.scheduledDateGenerator.generateNextRepaymentDate(modifiedScheduleDate,
                                loanApplicationTerms, false);
                        changeMap.put(currentScheduleDate, modifiedScheduleDate);
                    }
                    if (changeMap.containsKey(activeLoanTermVariation.fetchTermApplicaDate())) {
                        activeLoanTermVariation.setTermApplicableFrom(changeMap.get(activeLoanTermVariation.fetchTermApplicaDate()));
                    }
                }
            }
        }
        if (rescheduleFromDate == null) {
            rescheduleFromDate = loanRescheduleRequest.getRescheduleFromDate();
        }
        for (LoanRescheduleRequestToTermVariationMapping mapping : loanRescheduleRequest
                .getLoanRescheduleRequestToTermVariationMappings()) {
            mapping.getLoanTermVariations().updateIsActive(!loanRescheduleRequest.isLegacyPreserveTermExtension(
                    mapping.getLoanTermVariations()));
        }
        applyInterestRateChangeToLoan(loan, loanRescheduleRequest, loanApplicationTerms);
        final List<LoanTermVariationsData> loanTermVariations = new ArrayList<>();
        loan.constructLoanTermVariations(scheduleGeneratorDTO.getFloatingRateDTO(), null, loanTermVariations);
        final Set<Long> requestVariationIds = new HashSet<>();
        for (LoanRescheduleRequestToTermVariationMapping mapping : loanRescheduleRequest
                .getLoanRescheduleRequestToTermVariationMappings()) {
            requestVariationIds.add(mapping.getLoanTermVariations().getId());
        }
        if (loanTermVariations.removeIf(variation -> variation.getTermVariationType() == LoanTermVariationType.EXTEND_REPAYMENT_PERIOD
                && !requestVariationIds.contains(variation.getId()))) {
            loanApplicationTerms.updateNumberOfRepayments(loan.getRepaymentScheduleInstallments().size());
        }
        loanApplicationTerms.getLoanTermVariations().setExceptionData(loanTermVariations);

        final RoundingMode roundingMode = MoneyHelper.getRoundingMode();
        final MathContext mathContext = new MathContext(8, roundingMode);
        final LoanRepaymentScheduleTransactionProcessor loanRepaymentScheduleTransactionProcessor = this.loanRepaymentScheduleTransactionProcessorFactory
                .determineProcessor(loan.transactionProcessingStrategy());
        final LoanScheduleGenerator loanScheduleGenerator = this.loanScheduleFactory.create(loanApplicationTerms.getInterestMethod());
        final LoanLifecycleStateMachine loanLifecycleStateMachine = null;
        loan.setHelpers(loanLifecycleStateMachine, this.loanSummaryWrapper, this.loanRepaymentScheduleTransactionProcessorFactory);
        loanRescheduleRequest.configurePreservedTerm(loanApplicationTerms);
        if (preserveApprovedDueDates) {
            loanApplicationTerms.preserveRepaymentDueDates(approvedDueDates);
        }
        final LoanScheduleDTO loanScheduleDTO = loanScheduleGenerator.rescheduleNextInstallments(mathContext, loanApplicationTerms, loan,
                loanApplicationTerms.getHolidayDetailDTO(), loanRepaymentScheduleTransactionProcessor, rescheduleFromDate);

        final Map<Long, List<ChargePaymentLineSnapshot>> chargePaymentSnapshots = changes == null ? Map.of()
                : snapshotChargePaymentLines(loan);
        if (preserveApprovedDueDates && chargeHandling == ChargeHandlingOption.IGNORE
                && loanApplicationTerms.getInterestMethod() == InterestMethod.FLAT
                && !loanApplicationTerms.isInterestRecalculationEnabled()) {
            updateInterestKeepingPaymentAllocations(loan, loanScheduleDTO, approvedDueDates, rescheduleFromDate);
            loanRescheduleRequest.setPreservedPaymentAllocations(true);
            if (changes != null) {
                changes.put("approvedRepaymentSchedule", repaymentScheduleAuditSnapshot(loan));
            }
            return new RescheduleCalculation(null, chargePaymentSnapshots, null);
        }
        loan.replaceRepaymentScheduleForReschedule(loanScheduleDTO);
        if (preserveApprovedDueDates && !approvedDueDates.equals(loan.getContractualRepaymentDueDates())) {
            throw approvedDueDatesChanged();
        }
        syncLoanRepaymentCadenceFromRescheduleRequest(loan, loanRescheduleRequest);
        loan.recalculateAllCharges(chargeHandling == ChargeHandlingOption.IGNORE);
        if (changes != null) {
            changes.put("previousLoanTerm", Map.of("frequency", loan.getTermFrequency(), "unit", loan.getTermPeriodFrequencyType()));
        }
        if (!Boolean.TRUE.equals(loanRescheduleRequest.getPreserveLoanTermDuration())
                && (loanRescheduleRequest.getRepaymentEvery() != null || loanRescheduleRequest.getRepaymentFrequencyType() != null)) {
            loan.updateTermFromRescheduledCadence(loanApplicationTerms.getNumberOfRepayments(),
                    loanApplicationTerms.getRepaymentEvery(), loanApplicationTerms.getRepaymentPeriodFrequencyType());
        }
        if (changes != null) {
            changes.put("approvedLoanTerm", Map.of("frequency", loan.getTermFrequency(), "unit", loan.getTermPeriodFrequencyType()));
            changes.put("approvedRepaymentSchedule", repaymentScheduleAuditSnapshot(loan));
        }
        final ChangedTransactionDetail changedTransactionDetail = loan.processTransactions();

        LoanCharge carryForwardCharge = null;
        if (chargeHandling == ChargeHandlingOption.CARRY) {
            final List<String> carriedChargeIds = inactivateOutstandingOverdueCharges(loan, loanRescheduleRequest.getRescheduleFromDate());
            loanRescheduleRequest.setCarriedOverdueChargeIds(String.join(",", carriedChargeIds));
            carryForwardCharge = addCarryForwardCharge(loan, loanRescheduleRequest.getCarryForwardChargeId(),
                    loanRescheduleRequest.getCarryForwardChargeDueDate(), jsonCommand, totalChargesOutstanding);
        }
        return new RescheduleCalculation(changedTransactionDetail, chargePaymentSnapshots, carryForwardCharge);
    }

    private static void updateInterestKeepingPaymentAllocations(final Loan loan, final LoanScheduleDTO schedule,
            final List<LocalDate> approvedDueDates, final LocalDate rescheduleFrom) {
        final Map<LocalDate, LoanRepaymentScheduleInstallment> generatedByDueDate = new HashMap<>();
        for (final LoanRepaymentScheduleInstallment installment : schedule.getInstallments()) {
            final LocalDate dueDate = installment.getDueDate();
            if (approvedDueDates.contains(dueDate) && !dueDate.isBefore(rescheduleFrom)
                    && generatedByDueDate.put(dueDate, installment) != null) {
                throw approvedDueDatesChanged();
            }
        }
        final Map<Integer, BigDecimal> interestByInstallment = new HashMap<>();
        final MonetaryCurrency currency = loan.getCurrency();
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            final LocalDate dueDate = installment.getDueDate();
            if (dueDate.isBefore(rescheduleFrom) || !approvedDueDates.contains(dueDate)
                    || installment.isRecalculatedInterestComponent()) {
                continue;
            }
            final LoanRepaymentScheduleInstallment generated = generatedByDueDate.get(dueDate);
            if (generated == null) {
                throw approvedDueDatesChanged();
            }
            final Money accounted = installment.getInterestCharged(currency).minus(installment.getInterestOutstanding(currency));
            final Money scheduledInterest = generated.getInterestCharged(currency);
            final Money interest = scheduledInterest.isLessThan(accounted) ? accounted : scheduledInterest;
            if (!interest.isEqualTo(installment.getInterestCharged(currency))) {
                interestByInstallment.put(installment.getInstallmentNumber(), interest.getAmount());
            }
        }
        loan.updateInterestForPreservedSchedule(interestByInstallment);
    }

    private static GeneralPlatformDomainRuleException approvedDueDatesChanged() {
        return new GeneralPlatformDomainRuleException("error.msg.loan.reschedule.approved.due.dates.changed",
                "The rate change could not preserve all approved repayment due dates. Review this loan manually.");
    }

    private static List<Map<String, Object>> repaymentScheduleAuditSnapshot(final Loan loan) {
        final var currency = loan.getCurrency();
        return loan.getRepaymentScheduleInstallments().stream().map(installment -> Map.<String, Object>of(
                "installment", installment.getInstallmentNumber(), "dueDate", installment.getDueDate().toString(),
                "principal", installment.getPrincipal(currency).getAmount(),
                "interest", installment.getInterestCharged(currency).getAmount())).toList();
    }

    private static PlatformApiDataValidationException installmentDoesNotExistValidationException() {
        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        final DataValidatorBuilder dataValidatorBuilder = new DataValidatorBuilder(dataValidationErrors).resource(
                RescheduleLoansApiConstants.ENTITY_NAME.toLowerCase(Locale.ROOT));
        dataValidatorBuilder.reset().parameter(RescheduleLoansApiConstants.rescheduleFromDateParamName)
                .failWithCode("repayment.schedule.installment.does.not.exist", "Repayment schedule installment does not exist");
        return new PlatformApiDataValidationException(dataValidationErrors);
    }

    private Loan saveAndFlushLoanWithDataIntegrityViolationChecks(final Loan loan) {
        try {
            List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
            for (LoanRepaymentScheduleInstallment installment : installments) {
                if (installment.getId() == null) {
                    this.repaymentScheduleInstallmentRepository.save(installment);
                }
            }
            if (loan.getTotal_extensions() != null) {
                loan.setTotal_extensions(loan.getTotal_extensions() + 1);
            } else {
                loan.setTotal_extensions(1);
            }
            return this.loanRepositoryWrapper.saveAndFlush(loan);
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
            throw e;
        }
    }

    private void postJournalEntries(Loan loan, List<Long> existingTransactionIds, List<Long> existingReversedTransactionIds) {
        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);
        boolean isAccountTransfer = false;
        final Map<String, Object> accountingBridgeData = loan.deriveAccountingBridgeData(applicationCurrency.toData(),
                existingTransactionIds, existingReversedTransactionIds, isAccountTransfer);
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(accountingBridgeData);
    }

    @Override
    @Transactional
    public CommandProcessingResult reject(JsonCommand jsonCommand) {

        try {
            final Long loanRescheduleRequestId = jsonCommand.entityId();

            final LoanRescheduleRequest loanRescheduleRequest = lockRequestForDecision(loanRescheduleRequestId);

            // validate the request in the JsonCommand object passed as
            // parameter
            this.loanRescheduleRequestDataValidator.validateForRejectAction(jsonCommand, loanRescheduleRequest);

            final AppUser appUser = this.platformSecurityContext.authenticatedUser();
            final Map<String, Object> changes = new LinkedHashMap<>();

            LocalDate rejectedOnDate = jsonCommand.localDateValueOfParameterNamed("rejectedOnDate");
            final DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern(jsonCommand.dateFormat())
                    .withLocale(jsonCommand.extractLocale());

            changes.put("locale", jsonCommand.locale());
            changes.put("dateFormat", jsonCommand.dateFormat());
            changes.put("rejectedOnDate", rejectedOnDate.format(dateTimeFormatter));
            changes.put("rejectedByUserId", appUser.getId());

            if (!changes.isEmpty()) {
                loanRescheduleRequest.reject(appUser, rejectedOnDate);
                Set<LoanRescheduleRequestToTermVariationMapping> loanRescheduleRequestToTermVariationMappings = loanRescheduleRequest
                        .getLoanRescheduleRequestToTermVariationMappings();
                for (LoanRescheduleRequestToTermVariationMapping loanRescheduleRequestToTermVariationMapping : loanRescheduleRequestToTermVariationMappings) {
                    loanRescheduleRequestToTermVariationMapping.getLoanTermVariations().markAsInactive();
                }
            }

            return new CommandProcessingResultBuilder().withCommandId(jsonCommand.commandId()).withEntityId(loanRescheduleRequestId)
                    .withLoanId(loanRescheduleRequest.getLoan().getId()).with(changes)
                    .withClientId(loanRescheduleRequest.getLoan().getClientId()).withOfficeId(loanRescheduleRequest.getLoan().getOfficeId())
                    .withGroupId(loanRescheduleRequest.getLoan().getGroupId()).build();
        }

        catch (final JpaSystemException | DataIntegrityViolationException dve) {
            // handle the data integrity violation
            handleDataIntegrityViolation(dve);

            // return an empty command processing result object
            return CommandProcessingResult.empty();
        }
    }

    @Override
    @Transactional
    public CommandProcessingResult undo(JsonCommand jsonCommand) {
        try {
            this.platformSecurityContext.authenticatedUser();
            this.loanRescheduleRequestDataValidator.validateForUndoAction(jsonCommand);
            final var loanId = jsonCommand.entityId();
            final var loan = loanRepositoryWrapper.findOneForUpdate(loanId);
            final var loanRescheduleRequests = loanRescheduleRequestRepository.findPendingForUpdate(loanId,
                    LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue());

            if (loanRescheduleRequests.isEmpty()) {
                throw new LoanRescheduleRequestNotFoundException();
            }

            loanRescheduleRequests.stream()
                    .peek(loanRescheduleRequest -> loanRescheduleRequest.getLoanRescheduleRequestToTermVariationMappings().stream()
                            .forEach(loanRescheduleRequestToTermVariationMapping -> loanRescheduleRequestToTermVariationMapping
                                    .getLoanTermVariations().markAsInactive()))
                    .forEach(LoanRescheduleRequest::undo);
            loanRescheduleRequestRepository.saveAllAndFlush(loanRescheduleRequests);
            final var noteText = jsonCommand.stringValueOfParameterNamed(RescheduleLoansApiConstants.notesParamName);
            var note = Note.loanNote(loan, noteText);
            this.noteRepository.save(note);
            return new CommandProcessingResultBuilder().withCommandId(jsonCommand.commandId()).withEntityId(loanId).withLoanId(loanId)
                    .build();
        }

        catch (final JpaSystemException | DataIntegrityViolationException dve) {
            // handle the data integrity violation
            handleDataIntegrityViolation(dve);

            // return an empty command processing result object
            return CommandProcessingResult.empty();
        }
    }

    @Override
    @Transactional
    public CommandProcessingResult undoApproved(final Long rescheduleRequestId, final String noteText,
            final BigDecimal originalInterestRatePerPeriod) {
        final LoanRescheduleRequest loanRescheduleRequest = this.loanRescheduleRequestRepository.findById(rescheduleRequestId)
                .orElseThrow(() -> new LoanRescheduleRequestNotFoundException(rescheduleRequestId));
        if (LoanStatus.UNDO_LOAN_RESCHEDULE.getValue().equals(loanRescheduleRequest.getStatusEnum())) {
            return new CommandProcessingResultBuilder().withEntityId(rescheduleRequestId)
                    .withLoanId(loanRescheduleRequest.getLoan().getId()).build();
        }
        if (!LoanStatus.APPROVED.getValue().equals(loanRescheduleRequest.getStatusEnum())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.reschedule.undo.invalid.status",
                    "Only an approved reschedule request can be rolled back");
        }
        Loan loan = this.loanAssembler.assembleFrom(loanRescheduleRequest.getLoan().getId());
        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());
        if (loanRescheduleRequest.getLoanRescheduleRequestToTermVariationMappings() != null) {
            for (final LoanRescheduleRequestToTermVariationMapping mapping : loanRescheduleRequest
                    .getLoanRescheduleRequestToTermVariationMappings()) {
                mapping.getLoanTermVariations().markAsInactive();
            }
        }
        this.loanScheduleHistoryWritePlatformService.archiveSupersededSchedule(loan, DateUtils.getBusinessLocalDate());
        final List<LoanRepaymentScheduleHistory> archive = this.loanRepaymentScheduleHistoryRepository
                .findByRescheduleRequestId(rescheduleRequestId);
        if (archive.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.reschedule.undo.archive.missing",
                    "The original repayment schedule could not be found for reschedule request " + rescheduleRequestId);
        }
        final Map<Long, List<ChargePaymentLineSnapshot>> chargePaymentSnapshots = snapshotChargePaymentLines(loan);
        if (originalInterestRatePerPeriod != null) {
            loan.repaymentScheduleDetail().updateNominalInterestRate(originalInterestRatePerPeriod, this.aprCalculator);
        }
        final ChangedTransactionDetail changedTransactionDetail;
        if (Boolean.TRUE.equals(loanRescheduleRequest.getPreservedPaymentAllocations())) {
            restoreInterestKeepingPaymentAllocations(loan, archive);
            changedTransactionDetail = null;
        } else {
            final List<LoanRepaymentScheduleInstallment> restored = new ArrayList<>();
            for (final LoanRepaymentScheduleHistory history : archive) {
                restored.add(new LoanRepaymentScheduleInstallment(loan, history.getInstallmentNumber(), history.getFromDate(),
                        history.getDueDate(), history.getPrincipal(), history.getInterestCharged(), history.getFeeChargesCharged(),
                        history.getPenaltyCharges(), false, null));
            }
            restoreChargesAfterRescheduleUndo(loan, loanRescheduleRequest);
            loan.replaceRepaymentScheduleForReschedule(restored);
            syncLoanRepaymentCount(loan);
            loan.recalculateAllCharges(loanRescheduleRequest.getChargeHandling() == ChargeHandlingOption.IGNORE);
            changedTransactionDetail = loan.processTransactions();
        }
        loanRescheduleRequest.undo();
        loan.updateRescheduledOnDate(null);
        loan.updateRescheduledByUser(null);
        loan = this.loanRepositoryWrapper.saveAndFlush(loan);
        this.loanRescheduleRequestRepository.saveAndFlush(loanRescheduleRequest);
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                loan.addLoanTransaction(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
            this.loanReplayNoteWriter.record(loan, changedTransactionDetail, "loan reschedule rollback");
        }
        prepareTransactionChargePaymentLinesForJournal(loan, existingTransactionIds, existingReversedTransactionIds,
                chargePaymentSnapshots);
        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        this.loanAccountDomainService.recalculateAccruals(loan, true);
        this.loanRescheduleRequestRepository.flush();
        this.loanArrearsAgingService.refreshLoanArrearsAgeingDetails(loan);
        if (noteText != null && !noteText.isBlank()) {
            this.noteRepository.save(Note.loanNote(loan, noteText));
        }
        return new CommandProcessingResultBuilder().withEntityId(rescheduleRequestId).withLoanId(loan.getId()).build();
    }

    /**
     * handles the data integrity violation exception for loan reschedule write services
     *
     * @param dve
     *            data integrity violation exception
     *
     **/
    private void handleDataIntegrityViolation(final NonTransientDataAccessException dve) {

        LOG.error("Error occured.", dve);
        final Throwable mostSpecificCause = dve.getMostSpecificCause();
        final String causeMessage = mostSpecificCause != null && mostSpecificCause.getMessage() != null
                ? mostSpecificCause.getMessage() : dve.getMessage();
        throw new PlatformDataIntegrityException("error.msg.loan.reschedule.unknown.data.integrity.issue",
                "Unable to persist loan reschedule request: " + causeMessage, dve);
    }

    /**
     * Approve inactivates overdue charges after the reschedule-from date and may add a carry-forward charge. Undo must
     * reverse that before the archived schedule is restored, otherwise restored fee amounts have no matching active
     * charges and journal reversal fails with an advanced-accounting charge-sum mismatch.
     */
    private void restoreChargesAfterRescheduleUndo(final Loan loan, final LoanRescheduleRequest request) {
        if (request.getChargeHandling() != ChargeHandlingOption.CARRY) {
            return;
        }
        final String snapshot = request.getCarriedOverdueChargeIds();
        if (snapshot == null) {
            throw carryForwardRollbackReviewRequired();
        }
        final Set<Long> carriedChargeIds = new HashSet<>();
        if (!snapshot.isEmpty()) {
            for (final String id : snapshot.split(",", -1)) {
                carriedChargeIds.add(Long.valueOf(id));
            }
        }
        final Long createdChargeId = request.getCreatedCarryForwardChargeId();
        LoanCharge createdCharge = null;
        final List<LoanCharge> originalCharges = new ArrayList<>();
        for (final LoanCharge charge : loan.getLoanCharges()) {
            if (createdChargeId != null && createdChargeId.equals(charge.getId())) {
                createdCharge = charge;
            } else if (carriedChargeIds.contains(charge.getId())) {
                originalCharges.add(charge);
            }
        }
        if (originalCharges.size() != carriedChargeIds.size() || (createdChargeId != null && createdCharge == null)) {
            throw carryForwardRollbackReviewRequired();
        }
        if (createdCharge != null) {
            if (!createdCharge.isActive() || createdCharge.isPaidOrPartiallyPaid(loan.getCurrency()) || createdCharge.isWaived()) {
                throw carryForwardRollbackReviewRequired();
            }
            createdCharge.markAsInactive();
        }
        for (final LoanCharge charge : originalCharges) {
            charge.setActive(true);
        }
    }

    private static GeneralPlatformDomainRuleException carryForwardRollbackReviewRequired() {
        return new GeneralPlatformDomainRuleException("error.msg.loan.reschedule.carry.forward.rollback.manual.review",
                "The carry-forward charges cannot be safely restored. Review this loan manually before rollback.");
    }

    private BigDecimal sumOutstandingOverdueCharges(final Loan loan, final LocalDate rescheduleDate) {
        BigDecimal totalChargesOutstanding = BigDecimal.ZERO;
        if (loan.getLoanCharges() == null || rescheduleDate == null) {
            return totalChargesOutstanding;
        }
        for (final LoanCharge charge : loan.getLoanCharges()) {
            if (charge.isActive() && charge.isOverdueInstallmentCharge() && charge.isChargePending() && charge.getDueLocalDate() != null
                    && charge.getDueLocalDate().isAfter(rescheduleDate)) {
                totalChargesOutstanding = totalChargesOutstanding.add(charge.amountOutstanding());
            }
        }
        return totalChargesOutstanding;
    }

    private static void restoreInterestKeepingPaymentAllocations(final Loan loan, final List<LoanRepaymentScheduleHistory> archive) {
        final Map<Integer, LoanRepaymentScheduleHistory> before = new HashMap<>();
        for (final LoanRepaymentScheduleHistory entry : archive) {
            before.put(entry.getInstallmentNumber(), entry);
        }
        if (before.size() != loan.getRepaymentScheduleInstallments().size()) {
            throw approvedDueDatesChanged();
        }
        final Map<Integer, BigDecimal> interestByInstallment = new HashMap<>();
        final MonetaryCurrency currency = loan.getCurrency();
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            final LoanRepaymentScheduleHistory entry = before.get(installment.getInstallmentNumber());
            if (entry == null || !entry.getDueDate().equals(installment.getDueDate())
                    || !Objects.equals(entry.getFromDate(), installment.getFromDate())) {
                throw approvedDueDatesChanged();
            }
            if (Money.of(currency, entry.getInterestCharged()).isNotEqualTo(installment.getInterestCharged(currency))) {
                interestByInstallment.put(entry.getInstallmentNumber(), entry.getInterestCharged());
            }
        }
        loan.updateInterestForPreservedSchedule(interestByInstallment);
    }

    private List<String> inactivateOutstandingOverdueCharges(final Loan loan, final LocalDate rescheduleDate) {
        final List<String> carriedChargeIds = new ArrayList<>();
        if (loan.getLoanCharges() == null || rescheduleDate == null) {
            return carriedChargeIds;
        }
        for (final LoanCharge charge : loan.getLoanCharges()) {
            if (charge.isActive() && charge.isOverdueInstallmentCharge() && charge.isChargePending() && charge.getDueLocalDate() != null
                    && charge.getDueLocalDate().isAfter(rescheduleDate)) {
                carriedChargeIds.add(charge.getId().toString());
                charge.markAsInactive();
            }
        }
        return carriedChargeIds;
    }

    private Map<Long, List<ChargePaymentLineSnapshot>> snapshotChargePaymentLines(final Loan loan) {
        final Map<Long, List<ChargePaymentLineSnapshot>> snapshots = new HashMap<>();
        if (loan.getLoanTransactions() == null) {
            return snapshots;
        }
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction == null || transaction.getId() == null || transaction.isReversed()) {
                continue;
            }
            final List<ChargePaymentLineSnapshot> lines = new ArrayList<>();
            if (transaction.getLoanChargesPaid() != null) {
                for (final LoanChargePaidBy paidBy : transaction.getLoanChargesPaid()) {
                    if (paidBy == null || paidBy.getLoanCharge() == null || paidBy.getLoanCharge().getId() == null
                            || paidBy.getAmount() == null) {
                        continue;
                    }
                    lines.add(new ChargePaymentLineSnapshot(paidBy.getLoanCharge().getId(), paidBy.getAmount(),
                            paidBy.getInstallmentNumber(), paidBy.getLoanCharge().isPenaltyCharge()));
                }
            }
            snapshots.put(transaction.getId(), lines);
        }
        return snapshots;
    }

    /**
     * Before journal posting: restore charge-payment lines on newly reversed transactions from the pre-replay
     * snapshot, then rebuild missing lines on non-reversed transactions. Never reclassifies fees into overpayment.
     */
    private void prepareTransactionChargePaymentLinesForJournal(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds, final Map<Long, List<ChargePaymentLineSnapshot>> chargePaymentSnapshots) {
        final MonetaryCurrency currency = loan.getCurrency();
        final Set<Long> existingIds = existingTransactionIds == null ? Set.of() : new HashSet<>(existingTransactionIds);
        final Set<Long> alreadyReversed = existingReversedTransactionIds == null ? Set.of()
                : new HashSet<>(existingReversedTransactionIds);

        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction == null || transaction.getId() == null || !transaction.isReversed()) {
                continue;
            }
            if (!existingIds.contains(transaction.getId()) || alreadyReversed.contains(transaction.getId())) {
                continue;
            }
            final Money fee = transaction.getFeeChargesPortion(currency);
            final Money penalty = transaction.getPenaltyChargesPortion(currency);
            if (!fee.isGreaterThanZero() && !penalty.isGreaterThanZero()) {
                continue;
            }
            final List<ChargePaymentLineSnapshot> snapshot = chargePaymentSnapshots == null ? null
                    : chargePaymentSnapshots.get(transaction.getId());
            boolean restored = transaction.restoreChargePaymentLinesFromSnapshot(loan.getLoanCharges(), snapshot);
            try {
                restored |= transaction.rebuildMissingChargePaymentLines(currency, loan.getLoanCharges());
            } catch (final IllegalStateException ex) {
                throw new PlatformDataIntegrityException("error.msg.loan.reschedule.charge.payment.rebuild.failed",
                        "Unable to restore charge payment lines for newly reversed transaction before journaling. Loan: "
                                + loan.getId() + ", transaction: " + transaction.getId() + ". " + ex.getMessage(),
                        loan.getId(), transaction.getId());
            }
            if (!restored && (transaction.getLoanChargesPaid() == null || transaction.getLoanChargesPaid().isEmpty())) {
                throw new PlatformDataIntegrityException("error.msg.loan.reschedule.charge.payment.rebuild.failed",
                        "Newly reversed transaction has fee/penalty portions but no charge payment lines. Loan: " + loan.getId()
                                + ", transaction: " + transaction.getId(),
                        loan.getId(), transaction.getId());
            }
            LOG.warn("Restored charge payment lines for newly reversed loan {} transaction {} (fee {}, penalty {})", loan.getId(),
                    transaction.getId(), fee.getAmount(), penalty.getAmount());
        }

        rebuildTransactionChargePaymentLinesForJournal(loan, existingIds);
    }

    /**
     * Before journal posting, rebuild missing {@code LoanChargePaidBy} rows on non-reversed transactions so they match
     * posted fee/penalty portions. Never reclassifies fees into overpayment.
     */
    private void rebuildTransactionChargePaymentLinesForJournal(final Loan loan, final Set<Long> existingIds) {
        final MonetaryCurrency currency = loan.getCurrency();
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction == null || transaction.isReversed() || (transaction.getId() != null && existingIds.contains(transaction.getId()))) {
                continue;
            }
            final int before = transaction.getLoanChargesPaid() == null ? 0 : transaction.getLoanChargesPaid().size();
            try {
                if (transaction.rebuildMissingChargePaymentLines(currency, loan.getLoanCharges())) {
                    final int after = transaction.getLoanChargesPaid() == null ? 0 : transaction.getLoanChargesPaid().size();
                    LOG.warn(
                            "Rebuilt charge payment lines for loan {} transaction {}: lines {} -> {}, fee portion {}, penalty portion {}",
                            loan.getId(), transaction.getId(), before, after, transaction.getFeeChargesPortion(currency).getAmount(),
                            transaction.getPenaltyChargesPortion(currency).getAmount());
                }
            } catch (final IllegalStateException ex) {
                throw new PlatformDataIntegrityException("error.msg.loan.reschedule.charge.payment.rebuild.failed",
                        "Unable to rebuild charge payment lines before journaling. Loan: " + loan.getId() + ", transaction: "
                                + transaction.getId() + ". " + ex.getMessage(),
                        loan.getId(), transaction.getId());
            }
        }
    }

    private LoanCharge addCarryForwardCharge(final Loan loan, final Long chargeDefinitionId, final LocalDate dueDate,
            final JsonCommand command, final BigDecimal totalOutstanding) {
        if (totalOutstanding.signum() <= 0) {
            return null;
        }
        final Charge chargeDefinition = this.chargeRepositoryWrapper.findOneWithNotFoundDetection(chargeDefinitionId);
        final JsonObject chargeParameters = new JsonObject();
        chargeParameters.addProperty("amount", totalOutstanding);
        chargeParameters.addProperty("dueDate", dueDate.toString());
        chargeParameters.addProperty("locale", command.locale());
        chargeParameters.addProperty("dateFormat", command.dateFormat());

        final JsonCommand chargeCommand = JsonCommand.fromExistingCommand(command, chargeParameters);
        final LoanCharge charge = LoanCharge.createNewFromJson(loan, chargeDefinition, chargeCommand, dueDate);
        loan.addLoanCharge(charge);
        return charge;
    }

    private void applyInterestRateChangeToLoan(final Loan loan, final LoanRescheduleRequest loanRescheduleRequest,
            final LoanApplicationTerms loanApplicationTerms) {
        if (loanRescheduleRequest.getLoanRescheduleRequestToTermVariationMappings() == null) {
            return;
        }
        for (final LoanRescheduleRequestToTermVariationMapping mapping : loanRescheduleRequest
                .getLoanRescheduleRequestToTermVariationMappings()) {
            final LoanTermVariations variation = mapping.getLoanTermVariations();
            if (variation == null || !variation.getTermType().isInterestRateFromInstallment() || variation.getTermValue() == null) {
                continue;
            }
            final BigDecimal periodRate = variation.getTermValue();
            loan.repaymentScheduleDetail().updateNominalInterestRate(periodRate, this.aprCalculator);
            final BigDecimal annualRate = loan.repaymentScheduleDetail().getAnnualNominalInterestRate();
            if (annualRate != null && annualRate.compareTo(periodRate) != 0) {
                variation.setDecimalValue(annualRate);
            }
            loanApplicationTerms.updateInterestRatePerPeriod(periodRate);
            loanApplicationTerms.updateAnnualNominalInterestRate(annualRate);
            break;
        }
    }

}
