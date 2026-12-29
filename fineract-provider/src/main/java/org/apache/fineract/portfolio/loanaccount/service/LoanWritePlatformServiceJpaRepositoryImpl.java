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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.accounting.closure.domain.GLClosure;
import org.apache.fineract.accounting.closure.domain.GLClosureRepository;
import org.apache.fineract.accounting.common.AccountingConstants;
import org.apache.fineract.accounting.glaccount.domain.GLAccount;
import org.apache.fineract.accounting.glaccount.domain.GLAccountRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.accounting.producttoaccountmapping.domain.PortfolioProductType;
import org.apache.fineract.accounting.producttoaccountmapping.domain.ProductToGLAccountMapping;
import org.apache.fineract.accounting.producttoaccountmapping.domain.ProductToGLAccountMappingRepository;
import org.apache.fineract.infrastructure.codes.domain.CodeValue;
import org.apache.fineract.infrastructure.codes.domain.CodeValueRepositoryWrapper;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.InvalidJsonException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.exception.PlatformServiceUnavailableException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.dataqueries.data.EntityTables;
import org.apache.fineract.infrastructure.dataqueries.data.StatusEnum;
import org.apache.fineract.infrastructure.dataqueries.service.EntityDatatableChecksWritePlatformService;
import org.apache.fineract.infrastructure.dataqueries.service.ReadWriteNonCoreDataService;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.notification.service.ActiveMqNotificationDomainServiceImpl;
import org.apache.fineract.organisation.holiday.domain.Holiday;
import org.apache.fineract.organisation.holiday.domain.HolidayRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.staff.domain.Staff;
import org.apache.fineract.organisation.teller.data.CashierTransactionDataValidator;
import org.apache.fineract.organisation.workingdays.domain.WorkingDays;
import org.apache.fineract.organisation.workingdays.domain.WorkingDaysRepositoryWrapper;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.data.AccountTransferDTO;
import org.apache.fineract.portfolio.account.data.PortfolioAccountData;
import org.apache.fineract.portfolio.account.domain.AccountAssociationType;
import org.apache.fineract.portfolio.account.domain.AccountAssociations;
import org.apache.fineract.portfolio.account.domain.AccountAssociationsRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferRecurrenceType;
import org.apache.fineract.portfolio.account.domain.AccountTransferRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferStandingInstruction;
import org.apache.fineract.portfolio.account.domain.AccountTransferTransaction;
import org.apache.fineract.portfolio.account.domain.AccountTransferType;
import org.apache.fineract.portfolio.account.domain.StandingInstructionPriority;
import org.apache.fineract.portfolio.account.domain.StandingInstructionStatus;
import org.apache.fineract.portfolio.account.domain.StandingInstructionType;
import org.apache.fineract.portfolio.account.service.AccountAssociationsReadPlatformService;
import org.apache.fineract.portfolio.account.service.AccountTransfersReadPlatformService;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.accountdetails.domain.AccountType;
import org.apache.fineract.portfolio.address.service.ClientAddressLocationValidator;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanAcceptTransferBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanAdjustTransactionBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanApplyOverdueChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanCloseAsRescheduleBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanCloseBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanDisbursalBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanInitiateTransferBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanInterestRecalculationBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanReassignOfficerBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanRejectTransferBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanRemoveOfficerBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanUndoApprovalBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanUndoDisbursalBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanUndoLastDisbursalBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanWithdrawTransferBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.charge.LoanAddChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.charge.LoanDeleteChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.charge.LoanUpdateChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.charge.LoanWaiveChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.charge.LoanWaiveChargeUndoBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.transaction.LoanUndoWrittenOffBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.transaction.LoanWaiveInterestBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.transaction.LoanWrittenOffPostBusinessEvent;
import org.apache.fineract.portfolio.businessevent.domain.loan.transaction.LoanWrittenOffPreBusinessEvent;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.calendar.domain.Calendar;
import org.apache.fineract.portfolio.calendar.domain.CalendarEntityType;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstance;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.calendar.domain.CalendarRepository;
import org.apache.fineract.portfolio.calendar.domain.CalendarType;
import org.apache.fineract.portfolio.calendar.exception.CalendarParameterUpdateNotSupportedException;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargePaymentMode;
import org.apache.fineract.portfolio.charge.domain.ChargeRepositoryWrapper;
import org.apache.fineract.portfolio.charge.exception.ChargeCannotBeUpdatedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeAddedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeDeletedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeDeletedException.LoanChargeCannotBeDeletedReason;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBePayedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeUpdatedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeUpdatedException.LoanChargeCannotBeUpdatedReason;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeWaivedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason;
import org.apache.fineract.portfolio.charge.exception.LoanChargeNotFoundException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeWaiveCannotBeReversedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeWaiveCannotBeReversedException.LoanChargeWaiveCannotUndoReason;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.exception.ClientNotActiveException;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagement;
import org.apache.fineract.portfolio.collateralmanagement.exception.LoanCollateralAmountNotSufficientException;
import org.apache.fineract.portfolio.collectionsheet.command.CollectionSheetBulkDisbursalCommand;
import org.apache.fineract.portfolio.collectionsheet.command.CollectionSheetBulkRepaymentCommand;
import org.apache.fineract.portfolio.collectionsheet.command.SingleDisbursalCommand;
import org.apache.fineract.portfolio.collectionsheet.command.SingleRepaymentCommand;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.group.domain.Group;
import org.apache.fineract.portfolio.group.exception.GroupNotActiveException;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.command.LoanUpdateCommand;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.LoanChargeData;
import org.apache.fineract.portfolio.loanaccount.data.LoanChargePaidByData;
import org.apache.fineract.portfolio.loanaccount.data.LoanInstallmentChargeData;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.data.SupplierDisbursementSnapshot;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.DefaultLoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.GLIMAccountInfoRepository;
import org.apache.fineract.portfolio.loanaccount.domain.GroupLoanIndividualMonitoringAccount;
import org.apache.fineract.portfolio.loanaccount.domain.HistoricalPenaltyWaiverResult;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.excessrefund.service.ExcessRefundDirectCbrGuard;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargeRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecision;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagement;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementChargeAdjustmentAudit;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementChargeAdjustmentAuditRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDueDiligenceInfo;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDueDiligenceInfoRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanEvent;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanOverdueInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentReminder;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentReminderRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleTransactionProcessorFactory;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanSubStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanSummaryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTrancheDisbursementCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.TrancheReleaseRules;
import org.apache.fineract.portfolio.loanaccount.domain.PartialWriteOffAudit;
import org.apache.fineract.portfolio.loanaccount.domain.PartialWriteOffAuditRepository;
import org.apache.fineract.portfolio.loanaccount.domain.ResidualLoanAdjustmentAudit;
import org.apache.fineract.portfolio.loanaccount.domain.ResidualLoanAdjustmentAuditRepository;
import org.apache.fineract.portfolio.loanaccount.exception.DateMismatchException;
import org.apache.fineract.portfolio.loanaccount.exception.GLIMLoanCannotBeDisbursedDirectlyException;
import org.apache.fineract.portfolio.loanaccount.exception.InstallmentNotFoundException;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidLoanTransactionTypeException;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidPaidInAdvanceAmountException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanForeclosureException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanMultiDisbursementException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanOfficerAssignmentException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanOfficerUnassignmentException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanTransactionNotFoundException;
import org.apache.fineract.portfolio.loanaccount.exception.MultiDisbursementDataNotAllowedException;
import org.apache.fineract.portfolio.loanaccount.exception.MultiDisbursementDataRequiredException;
import org.apache.fineract.portfolio.loanaccount.guarantor.service.GuarantorDomainService;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanRepaymentConfirmationData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanRepaymentScheduleData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.OverdueLoanScheduleData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.DefaultScheduledDateGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModel;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleModelPeriod;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.ScheduledDateGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleHistoryWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanApplicationCommandFromApiJsonHelper;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanEventApiJsonValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanUpdateCommandFromApiJsonDeserializer;
import org.apache.fineract.portfolio.loanproduct.data.LoanOverdueDTO;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.exception.InvalidCurrencyException;
import org.apache.fineract.portfolio.loanproduct.exception.LinkedAccountRequiredException;
import org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.paymentdetail.PaymentDetailConstants;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.paymentdetail.service.PaymentDetailWritePlatformService;
import org.apache.fineract.portfolio.paymenttype.domain.PaymentType;
import org.apache.fineract.portfolio.paymenttype.domain.PaymentTypeRepositoryWrapper;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.domain.PostDatedChecks;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.domain.PostDatedChecksRepository;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.service.RepaymentWithPostDatedChecksAssembler;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.apache.fineract.portfolio.transfer.api.TransferApiConstants;
import org.apache.fineract.useradministration.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
@RequiredArgsConstructor
public class LoanWritePlatformServiceJpaRepositoryImpl implements LoanWritePlatformService {

    private static final Logger LOG = LoggerFactory.getLogger(LoanWritePlatformServiceJpaRepositoryImpl.class);
    private final PlatformSecurityContext context;
    private final ThirdPartySupplierDisbursementGuard thirdPartySupplierDisbursementGuard;
    private final SupplierDisbursementAuditService supplierDisbursementAuditService;
    private final LoanEventApiJsonValidator loanEventApiJsonValidator;
    private final LoanUpdateCommandFromApiJsonDeserializer loanUpdateCommandFromApiJsonDeserializer;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanAccountDomainService loanAccountDomainService;
    private final NoteRepository noteRepository;
    private final LoanTransactionRepository loanTransactionRepository;
    private final LoanAssembler loanAssembler;
    private final ChargeRepositoryWrapper chargeRepository;
    private final LoanChargeRepository loanChargeRepository;
    private final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository;
    private final JournalEntryWritePlatformService journalEntryWritePlatformService;
    private final CalendarInstanceRepository calendarInstanceRepository;
    private final PaymentDetailWritePlatformService paymentDetailWritePlatformService;
    private final HolidayRepositoryWrapper holidayRepository;
    private final ConfigurationDomainService configurationDomainService;
    private final GLClosureRepository glClosureRepository;
    private final WorkingDaysRepositoryWrapper workingDaysRepository;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final AccountTransfersReadPlatformService accountTransfersReadPlatformService;
    private final AccountAssociationsReadPlatformService accountAssociationsReadPlatformService;
    private final LoanChargeReadPlatformService loanChargeReadPlatformService;
    private final LoanReadPlatformService loanReadPlatformService;
    private final FromJsonHelper fromApiJsonHelper;
    private final AccountTransferRepository accountTransferRepository;
    private final CalendarRepository calendarRepository;
    private final LoanScheduleHistoryWritePlatformService loanScheduleHistoryWritePlatformService;
    private final LoanApplicationCommandFromApiJsonHelper loanApplicationCommandFromApiJsonHelper;
    private final AccountAssociationsRepository accountAssociationRepository;
    private final AccountTransferDetailRepository accountTransferDetailRepository;
    private final BusinessEventNotifierService businessEventNotifierService;
    private final GuarantorDomainService guarantorDomainService;
    private final LoanUtilService loanUtilService;
    private final LoanDailyLateFeeService loanDailyLateFeeService;
    private final LoanArrearsAgingService loanArrearsAgingService;
    private final LoanSummaryWrapper loanSummaryWrapper;
    private final EntityDatatableChecksWritePlatformService entityDatatableChecksWritePlatformService;
    private final LoanRepaymentScheduleTransactionProcessorFactory transactionProcessingStrategy;
    private final CodeValueRepositoryWrapper codeValueRepository;
    private final CashierTransactionDataValidator cashierTransactionDataValidator;
    private final GLIMAccountInfoRepository glimRepository;
    private final LoanRepository loanRepository;
    private final RepaymentWithPostDatedChecksAssembler repaymentWithPostDatedChecksAssembler;
    private final PostDatedChecksRepository postDatedChecksRepository;
    private final LoanRepaymentReminderRepository loanRepaymentReminderRepository;
    private final LoanDecisionStateUtilService loanDecisionStateUtilService;
    private final LoanDecisionRepository loanDecisionRepository;
    private final DisbursementRequestService disbursementRequestService;
    private final LoanApplicationCommandFromApiJsonHelper fromApiJsonDeserializer;
    private final JournalEntryRepository journalEntryRepository;
    private final GLAccountRepository glAccountRepository;
    private final ProductToGLAccountMappingRepository productToGLAccountMappingRepository;
    private final LoanDisbursementChargeAdjustmentAuditRepository loanDisbursementChargeAdjustmentAuditRepository;
    private final LoanDueDiligenceInfoRepository loanDueDiligenceInfoRepository;
    private final ReadWriteNonCoreDataService readWriteNonCoreDataService;
    private final PaymentTypeRepositoryWrapper paymentTypeRepositoryWrapper;
    private final EntityDisbursementDefaultsService entityDisbursementDefaultsService;
    private final PartialWriteOffAuditRepository partialWriteOffAuditRepository;
    private final ResidualLoanAdjustmentAuditRepository residualLoanAdjustmentAuditRepository;
    private final ClientAddressLocationValidator clientAddressLocationValidator;
    private final ExcessRefundDirectCbrGuard excessRefundDirectCbrGuard;
    private final LoanReplayNoteWriter loanReplayNoteWriter;

    @Autowired
    private ActiveMqNotificationDomainServiceImpl activeMqNotificationDomainService;
    @Autowired
    private Environment env;
    private final ReentrantLock lock = new ReentrantLock();

    private LoanLifecycleStateMachine defaultLoanLifecycleStateMachine() {
        final List<LoanStatus> allowedLoanStatuses = Arrays.asList(LoanStatus.values());
        return new DefaultLoanLifecycleStateMachine(allowedLoanStatuses);
    }

    @Transactional
    @Override
    public CommandProcessingResult disburseGLIMLoan(final Long loanId, final JsonCommand command) {
        final Long parentLoanId = loanId;
        Boolean isExtendLoanLifeCycleConfig = loanDecisionStateUtilService.isExtendLoanLifeCycleConfig();

        // Block Bulk disbursement. Disbursement should be done on individual loans

        if (parentLoanId != null) {
            throw new GLIMLoanCannotBeDisbursedDirectlyException(parentLoanId);
        }

        GroupLoanIndividualMonitoringAccount parentLoan = glimRepository.findById(parentLoanId).orElseThrow();
        List<Loan> childLoans = this.loanRepository.findByGlimId(loanId);
        CommandProcessingResult result = null;
        int count = 0;
        for (Loan loan : childLoans) {
            if (isExtendLoanLifeCycleConfig) {
                result = disburseLoanApplicationAssociatedToGLIM(loan.getId(), command, false);
            } else {
                result = disburseLoan(loan.getId(), command, false, Boolean.TRUE);
            }
            if (result.getLoanId() != null) {
                count++;
                // if all the child loans are approved, mark the parent loan as
                // approved

                if (count == parentLoan.getChildAccountsCount()) {
                    parentLoan.setLoanStatus(LoanStatus.ACTIVE.getValue());
                    glimRepository.save(parentLoan);
                }
            }
        }
        updateGlimActualPrincipal(parentLoan);
        return result;
    }

    private void updateGlimActualPrincipal(GroupLoanIndividualMonitoringAccount parentLoan) {
        final Collection<Integer> loanStatuses = new ArrayList<>(Arrays.asList(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue(),
                LoanStatus.APPROVED.getValue(), LoanStatus.ACTIVE.getValue()));
        List<Loan> activeChild = this.loanRepository.findLoanByGlimIdAndLoanStatus(parentLoan.getId(), loanStatuses);
        if (!CollectionUtils.isEmpty(activeChild)) {
            BigDecimal sum = activeChild.stream().filter(Loan::isDisbursed).map(Loan::getNetDisbursalAmount).reduce(BigDecimal.ZERO,
                    BigDecimal::add);

            parentLoan.setActualPrincipalAmount(sum);
            glimRepository.save(parentLoan);

        }
    }

    @Transactional
    @Override
    public CommandProcessingResult disburseLoan(final Long loanId, final JsonCommand command, Boolean isAccountTransfer,
            Boolean isGlimBulkDisbursement) {

        final AppUser currentUser = getAppUserIfPresent();

        this.loanEventApiJsonValidator.validateDisbursement(command.json(), isAccountTransfer);

        if (command.parameterExists("postDatedChecks")) {
            // validate with post dated checks for the disbursement
            this.loanEventApiJsonValidator.validateDisbursementWithPostDatedChecks(command.json(), loanId);
        }

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (loan.getClient() != null) {
            this.clientAddressLocationValidator.validateClientHasLocation(loan.getClient().getId());
        }

        this.thirdPartySupplierDisbursementGuard.assertPartnerInstructionReceivedBeforeStaffDisbursement(loan);

        this.loanDecisionStateUtilService.validateLoanReviewApplicationStateIsFiredBeforeDisbursal(loan, command);
        if (loan.loanProduct().isDisallowExpectedDisbursements()) {
            // create artificial 'tranche/expected disbursal' as current disburse code expects it for multi-disbursal
            // products
            final LocalDate artificialExpectedDate = loan.getExpectedDisbursedOnLocalDate();
            LoanDisbursementDetails disbursementDetail = new LoanDisbursementDetails(artificialExpectedDate, null,
                    loan.getDisbursedAmount(), null);
            disbursementDetail.updateLoan(loan);
            loan.getDisbursementDetails().add(disbursementDetail);
        }

        // Get disbursedAmount
        final BigDecimal disbursedAmount = loan.getDisbursedAmount();
        final Set<LoanCollateralManagement> loanCollateralManagements = loan.getLoanCollateralManagements();

        // Get relevant loan collateral modules
        if ((loanCollateralManagements != null && loanCollateralManagements.size() != 0)
                && AccountType.fromInt(loan.getLoanType()).isIndividualAccount()) {

            BigDecimal totalCollateral = BigDecimal.valueOf(0);

            for (LoanCollateralManagement loanCollateralManagement : loanCollateralManagements) {
                BigDecimal quantity = loanCollateralManagement.getQuantity();
                BigDecimal pctToBase = loanCollateralManagement.getClientCollateralManagement().getCollaterals().getPctToBase();
                BigDecimal basePrice = loanCollateralManagement.getClientCollateralManagement().getCollaterals().getBasePrice();
                totalCollateral = totalCollateral.add(quantity.multiply(basePrice).multiply(pctToBase).divide(BigDecimal.valueOf(100)));
            }

            // Validate the loan collateral value against the disbursedAmount
            if (disbursedAmount.compareTo(totalCollateral) > 0) {
                throw new LoanCollateralAmountNotSufficientException(disbursedAmount);
            }
        }

        final LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");

        // validate ActualDisbursement Date Against Expected Disbursement Date
        LoanProduct loanProduct = loan.loanProduct();
        if (loanProduct.syncExpectedWithDisbursementDate()) {
            syncExpectedDateWithActualDisbursementDate(loan, actualDisbursementDate);
        }

        for (final LoanCharge loanCharge : loan.charges()) {
            if (loanCharge.isDisburseToSavings()) {
                loanCharge.setDueDate(actualDisbursementDate);
            }
        }
        checkClientOrGroupActive(loan);

        final LocalDate nextPossibleRepaymentDate = loan.getNextPossibleRepaymentDateForRescheduling();
        final LocalDate rescheduledRepaymentDate = command.localDateValueOfParameterNamed("adjustRepaymentDate");

        entityDatatableChecksWritePlatformService.runTheCheckForProduct(loanId, EntityTables.LOAN.getName(),
                StatusEnum.DISBURSE.getCode().longValue(), EntityTables.LOAN.getForeignKeyColumnNameOnDatatable(), loan.productId());

        LocalDate recalculateFrom = null;
        if (!loan.isMultiDisburmentLoan()) {
            loan.setActualDisbursementDate(actualDisbursementDate);
        }
        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        // validate actual disbursement date against meeting date
        final CalendarInstance calendarInstance = this.calendarInstanceRepository.findCalendarInstaneByEntityId(loan.getId(),
                CalendarEntityType.LOANS.getValue());
        if (loan.isSyncDisbursementWithMeeting()) {
            this.loanEventApiJsonValidator.validateDisbursementDateWithMeetingDate(actualDisbursementDate, calendarInstance,
                    scheduleGeneratorDTO.isSkipRepaymentOnFirstDayofMonth(), scheduleGeneratorDTO.getNumberOfdays());
        }

        businessEventNotifierService.notifyPreBusinessEvent(new LoanDisbursalBusinessEvent(loan));

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        final Map<String, Object> changes = new LinkedHashMap<>();

        this.entityDisbursementDefaultsService.applyDisbursementDefaults(loan, actualDisbursementDate, command, changes);

        PaymentDetail paymentDetail = this.paymentDetailWritePlatformService.createPaymentDetail(command, changes);
        if (paymentDetail != null) {
            final LoanDisbursementDetails postingDetail = loan.getNextUndisbursedDisbursementDetail();
            final String storedMfiCode = postingDetail == null ? null : postingDetail.getMfiCode();
            final String postingMfiCode = this.loanEventApiJsonValidator.resolveDisbursementPaymentMfiCode(
                    command.parameterExists(LoanApiConstants.mfiCodeParameterName), paymentDetail.getMfiCode(), storedMfiCode);
            paymentDetail.setMfiCode(postingMfiCode);
            if (postingMfiCode != null) {
                changes.put(LoanApiConstants.mfiCodeParameterName, postingMfiCode);
            }
            paymentDetail = this.paymentDetailWritePlatformService.persistPaymentDetail(paymentDetail);
        }
        if (paymentDetail != null && paymentDetail.getPaymentType() != null && paymentDetail.getPaymentType().isCashPayment()) {
            BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");
            this.cashierTransactionDataValidator.validateOnLoanDisbursal(currentUser, loan.getCurrencyCode(), transactionAmount);
        }
        final Boolean isPaymnetypeApplicableforDisbursementCharge = configurationDomainService
                .isPaymnetypeApplicableforDisbursementCharge();

        // Recalculate first repayment date based in actual disbursement date.
        updateLoanCounters(loan, actualDisbursementDate);
        Money amountBeforeAdjust = loan.getPrincpal();
        loan.validateAccountStatus(LoanEvent.LOAN_DISBURSED);
        validateTrancheManualReviewAllowsDisbursement(loan);
        boolean canDisburse = loan.canDisburse(actualDisbursementDate);
        ChangedTransactionDetail changedTransactionDetail = null;
        if (canDisburse) {

            // Get netDisbursalAmount from disbursal screen field.
            final BigDecimal netDisbursalAmount = command
                    .bigDecimalValueOfParameterNamed(LoanApiConstants.disbursementNetDisbursalAmountParameterName);
            if (netDisbursalAmount != null) {
                loan.setNetDisbursalAmount(netDisbursalAmount);
            }
            Money disburseAmount = loan.adjustDisburseAmount(command, actualDisbursementDate);
            Money amountToDisburse = disburseAmount.copy();
            boolean recalculateSchedule = amountBeforeAdjust.isNotEqualTo(loan.getPrincpal());
            final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");

            if (loan.isTopup() && loan.getClientId() != null) {
                final Long loanIdToClose = loan.getTopupLoanDetails().getLoanIdToClose();
                final Loan loanToClose = this.loanRepositoryWrapper.findNonClosedLoanThatBelongsToClient(loanIdToClose, loan.getClientId());
                if (loanToClose == null) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.to.be.closed.with.topup.is.not.active",
                            "Loan to be closed with this topup is not active.");
                }
                final LocalDate lastUserTransactionOnLoanToClose = loanToClose.getLastUserTransactionDate();
                if (loan.getDisbursementDate().isBefore(lastUserTransactionOnLoanToClose)) {
                    throw new GeneralPlatformDomainRuleException(
                            "error.msg.loan.disbursal.date.should.be.after.last.transaction.date.of.loan.to.be.closed",
                            "Disbursal date of this loan application " + loan.getDisbursementDate()
                                    + " should be after last transaction date of loan to be closed " + lastUserTransactionOnLoanToClose);
                }

                BigDecimal loanOutstanding = this.loanReadPlatformService
                        .retrieveLoanPrePaymentTemplate(LoanTransactionType.REPAYMENT, loanIdToClose, actualDisbursementDate).getAmount();
                final BigDecimal firstDisbursalAmount = loan.getFirstDisbursalAmount();
                if (loanOutstanding.compareTo(firstDisbursalAmount) > 0) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.amount.less.than.outstanding.of.loan.to.be.closed",
                            "Topup loan amount should be greater than outstanding amount of loan to be closed.");
                }

                amountToDisburse = disburseAmount.minus(loanOutstanding);

                disburseLoanToLoan(loan, command, loanOutstanding);
            }
            if (loan.getClient() != null) {
                // Update Generic Loan Cycle
                Integer loanCounter = loanReadPlatformService.retriveGenericLoanCycle(loan.getClient().getId());
                loan.setGenericLoanCounter(loanCounter + 1); // + 1 this loan which is not disbursed yet
            }

            if (isAccountTransfer) {
                disburseLoanToSavings(loan, command, amountToDisburse, paymentDetail);
                existingTransactionIds.addAll(loan.findExistingTransactionIds());
                existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());
            } else {
                existingTransactionIds.addAll(loan.findExistingTransactionIds());
                existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());
                LoanTransaction disbursementTransaction = LoanTransaction.disbursement(loan.getOffice(), amountToDisburse, paymentDetail,
                        actualDisbursementDate, txnExternalId);
                disbursementTransaction.updateLoan(loan);
                loan.addLoanTransaction(disbursementTransaction);
            }

            if (loan.getRepaymentScheduleInstallments().size() == 0) {
                /*
                 * If no schedule, generate one (applicable to non-tranche multi-disbursal loans)
                 */
                recalculateSchedule = true;
            }
            archiveScheduleBeforeLaterTranche(loan, actualDisbursementDate);
            regenerateScheduleOnDisbursement(command, loan, recalculateSchedule, scheduleGeneratorDTO, nextPossibleRepaymentDate,
                    rescheduledRepaymentDate);
            if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
                createAndSaveLoanScheduleArchive(loan, scheduleGeneratorDTO);
            }
            if (isPaymnetypeApplicableforDisbursementCharge) {
                changedTransactionDetail = loan.disburse(currentUser, command, changes, scheduleGeneratorDTO, paymentDetail);
            } else {
                changedTransactionDetail = loan.disburse(currentUser, command, changes, scheduleGeneratorDTO, null);
            }

            loan.adjustNetDisbursalAmount(amountToDisburse.getAmount());
        }
        if (!changes.isEmpty()) {
            saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

            final String noteText = command.stringValueOfParameterNamed("note");
            if (StringUtils.isNotBlank(noteText)) {
                final Note note = Note.loanNote(loan, noteText);
                this.noteRepository.save(note);
            }

            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
                recordReplay(loan, changedTransactionDetail, "loan disbursement");
            }

            // auto create standing instruction
            createStandingInstruction(loan);

            if (loan.getLoanType().equals(AccountType.GLIM.getValue())) {
                GroupLoanIndividualMonitoringAccount parentLoan = glimRepository.findById(loan.getGlimId()).orElseThrow();
                updateGlimActualPrincipal(parentLoan);
            }

            postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
            this.thirdPartySupplierDisbursementGuard.completeOpenInstructionsAfterDisburse(loan);
        }

        final Set<LoanCharge> loanCharges = loan.charges();
        final Map<Long, BigDecimal> disBuLoanCharges = new HashMap<>();
        for (final LoanCharge loanCharge : loanCharges) {
            if (loanCharge.isDueAtDisbursement() && loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()
                    && loanCharge.isChargePending()) {
                disBuLoanCharges.put(loanCharge.getId(), loanCharge.amountOutstanding());
            }
        }

        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        for (final Map.Entry<Long, BigDecimal> entrySet : disBuLoanCharges.entrySet()) {
            final PortfolioAccountData savingAccountData = this.accountAssociationsReadPlatformService.retriveLoanLinkedAssociation(loanId);
            final SavingsAccount fromSavingsAccount = null;
            final boolean isRegularTransaction = true;
            final boolean isExceptionForBalanceCheck = false;
            final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(actualDisbursementDate, entrySet.getValue(),
                    PortfolioAccountType.SAVINGS, PortfolioAccountType.LOAN, savingAccountData.accountId(), loanId, "Loan Charge Payment",
                    locale, fmt, null, null, LoanTransactionType.REPAYMENT_AT_DISBURSEMENT.getValue(), entrySet.getKey(), null,
                    AccountTransferType.CHARGE_PAYMENT.getValue(), null, null, null, null, null, fromSavingsAccount, isRegularTransaction,
                    isExceptionForBalanceCheck);
            this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);
        }

        updateRecurringCalendarDatesForInterestRecalculation(loan);
        this.loanAccountDomainService.recalculateAccruals(loan);

        // Post Dated Checks
        if (command.parameterExists("postDatedChecks")) {
            // get repayment with post dates checks to update
            Set<PostDatedChecks> postDatedChecks = this.repaymentWithPostDatedChecksAssembler.fromParsedJson(command.json(), loan);
            updatePostDatedChecks(postDatedChecks);
        }

        businessEventNotifierService.notifyPostBusinessEvent(new LoanDisbursalBusinessEvent(loan));

        Long entityId = loan.getId();

        // During a disbursement, the entityId should be the disbursement transaction id
        if (!isAccountTransfer) {
            entityId = loan.getLoanTransactions().get(loan.getLoanTransactions().size() - 1).getId();
        }

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loan.getId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withSubEntityId(entityId).withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult updateDisbursement(Long loanId, JsonCommand command) {
        final String resultCode = command.stringValueOfParameterNamed("resultCode");

        LOG.info("Update Disbursement for Loan Id: " + loanId + " with Result Code: " + resultCode);

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (Integer.valueOf(resultCode) != 200 || Integer.valueOf(resultCode) != 202) {
            loan.setLoanSubStatus(null);
        }
        loan.handleRejectDisbursementRequest();
        this.saveLoanWithDataIntegrityViolationChecks(loan);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loan.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .build();
    }

    public CommandProcessingResult disburseLoanApplicationAssociatedToGLIM(final Long loanId, final JsonCommand command,
            Boolean isAccountTransfer) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (loan.status().isRejected()) {
            return new CommandProcessingResultBuilder() //
                    .withCommandId(command.commandId()) //
                    .withOfficeId(loan.getOfficeId()) //
                    .withClientId(loan.getClientId()) //
                    .withGroupId(loan.getGroupId()) //
                    .withLoanId(loanId) //
                    .build();
        }
        return disburseLoan(loan.getId(), command, isAccountTransfer, Boolean.TRUE);
    }

    private void addOverdueChargeToLoanAccountInArrears(Long loanId) {
        syncDailyLateFeesForLoan(loanId, DateUtils.getBusinessLocalDate());
    }

    private void updatePostDatedChecks(Set<PostDatedChecks> postDatedChecks) {
        this.postDatedChecksRepository.saveAll(postDatedChecks);
    }

    void archiveScheduleBeforeLaterTranche(final Loan loan, final LocalDate actualDisbursementDate) {
        if (loan.status().isActive()) {
            this.loanScheduleHistoryWritePlatformService.archiveSupersededSchedule(loan, actualDisbursementDate);
        }
    }

    private void createAndSaveLoanScheduleArchive(final Loan loan, ScheduleGeneratorDTO scheduleGeneratorDTO) {
        LoanRescheduleRequest loanRescheduleRequest = null;
        LoanScheduleModel loanScheduleModel = loan.regenerateScheduleModel(scheduleGeneratorDTO);
        List<LoanRepaymentScheduleInstallment> installments = retrieveRepaymentScheduleFromModel(loanScheduleModel);
        this.loanScheduleHistoryWritePlatformService.createAndSaveLoanScheduleArchive(installments, loan, loanRescheduleRequest);
    }

    /**
     * create standing instruction for disbursed loan
     *
     * @param loan
     *            the disbursed loan
     *
     **/
    private void createStandingInstruction(Loan loan) {

        if (loan.shouldCreateStandingInstructionAtDisbursement()) {
            AccountAssociations accountAssociations = this.accountAssociationRepository.findByLoanIdAndType(loan.getId(),
                    AccountAssociationType.LINKED_ACCOUNT_ASSOCIATION.getValue());

            if (accountAssociations != null) {

                SavingsAccount linkedSavingsAccount = accountAssociations.linkedSavingsAccount();

                // name is auto-generated
                final String name = "To loan " + loan.getAccountNumber() + " from savings " + linkedSavingsAccount.getAccountNumber();
                final Office fromOffice = loan.getOffice();
                final Client fromClient = loan.getClient();
                final Office toOffice = loan.getOffice();
                final Client toClient = loan.getClient();
                final Integer priority = StandingInstructionPriority.MEDIUM.getValue();
                final Integer transferType = AccountTransferType.LOAN_REPAYMENT.getValue();
                final Integer instructionType = StandingInstructionType.DUES.getValue();
                final Integer status = StandingInstructionStatus.ACTIVE.getValue();
                final Integer recurrenceType = AccountTransferRecurrenceType.AS_PER_DUES.getValue();
                final LocalDate validFrom = DateUtils.getBusinessLocalDate();

                AccountTransferDetails accountTransferDetails = AccountTransferDetails.savingsToLoanTransfer(fromOffice, fromClient,
                        linkedSavingsAccount, toOffice, toClient, loan, transferType);

                AccountTransferStandingInstruction accountTransferStandingInstruction = AccountTransferStandingInstruction.create(
                        accountTransferDetails, name, priority, instructionType, status, null, validFrom, null, recurrenceType, null, null,
                        null);
                accountTransferDetails.updateAccountTransferStandingInstruction(accountTransferStandingInstruction);

                this.accountTransferDetailRepository.save(accountTransferDetails);
            }
        }
    }

    private void updateRecurringCalendarDatesForInterestRecalculation(final Loan loan) {

        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()
                && loan.loanInterestRecalculationDetails().getRestFrequencyType().isSameAsRepayment()) {
            final CalendarInstance calendarInstanceForInterestRecalculation = this.calendarInstanceRepository
                    .findByEntityIdAndEntityTypeIdAndCalendarTypeId(loan.loanInterestRecalculationDetailId(),
                            CalendarEntityType.LOAN_RECALCULATION_REST_DETAIL.getValue(), CalendarType.COLLECTION.getValue());

            Calendar calendarForInterestRecalculation = calendarInstanceForInterestRecalculation.getCalendar();
            calendarForInterestRecalculation.updateStartAndEndDate(loan.getDisbursementDate(), loan.getMaturityDate());
            this.calendarRepository.save(calendarForInterestRecalculation);
        }

    }

    private static LoanTransaction latestLivePayment(final Loan loan, final LoanTransaction fallback) {
        final LoanTransaction latest = loan.getLatestLivePayment();
        return latest == null ? fallback : latest;
    }

    private void saveAndFlushLoanWithDataIntegrityViolationChecks(final Loan loan) {
        try {
            this.loanRepositoryWrapper.saveAndFlush(loan);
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

    /****
     * TODO Vishwas: Pair with Ashok and re-factor collection sheet code-base
     *
     * May of the changes made to disburseLoan aren't being made here, should refactor to reuse disburseLoan ASAP
     *****/
    @Transactional
    @Override
    public Map<String, Object> bulkLoanDisbursal(final JsonCommand command, final CollectionSheetBulkDisbursalCommand bulkDisbursalCommand,
            Boolean isAccountTransfer) {
        final AppUser currentUser = getAppUserIfPresent();

        final SingleDisbursalCommand[] disbursalCommand = bulkDisbursalCommand.getDisburseTransactions();
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (disbursalCommand == null) {
            return changes;
        }

        final LocalDate nextPossibleRepaymentDate = null;
        final LocalDate rescheduledRepaymentDate = null;

        for (final SingleDisbursalCommand singleLoanDisbursalCommand : disbursalCommand) {
            final Loan loan = this.loanAssembler.assembleFrom(singleLoanDisbursalCommand.getLoanId());
            final LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");

            this.entityDisbursementDefaultsService.applyDisbursementDefaults(loan, actualDisbursementDate, command, changes);

            // validate ActualDisbursement Date Against Expected Disbursement
            // Date
            LoanProduct loanProduct = loan.loanProduct();
            if (loanProduct.syncExpectedWithDisbursementDate()) {
                syncExpectedDateWithActualDisbursementDate(loan, actualDisbursementDate);
            }
            checkClientOrGroupActive(loan);
            businessEventNotifierService.notifyPreBusinessEvent(new LoanDisbursalBusinessEvent(loan));

            final List<Long> existingTransactionIds = new ArrayList<>();
            final List<Long> existingReversedTransactionIds = new ArrayList<>();

            final PaymentDetail paymentDetail = this.paymentDetailWritePlatformService.createAndPersistPaymentDetail(command, changes);

            // Bulk disbursement should happen on meeting date (mostly from
            // collection sheet).
            // FIXME: AA - this should be first meeting date based on
            // disbursement date and next available meeting dates
            // assuming repayment schedule won't regenerate because expected
            // disbursement and actual disbursement happens on same date
            loan.validateAccountStatus(LoanEvent.LOAN_DISBURSED);
            updateLoanCounters(loan, actualDisbursementDate);
            boolean canDisburse = loan.canDisburse(actualDisbursementDate);
            ChangedTransactionDetail changedTransactionDetail = null;
            if (canDisburse) {
                Money amountBeforeAdjust = loan.getPrincpal();
                Money disburseAmount = loan.adjustDisburseAmount(command, actualDisbursementDate);
                boolean recalculateSchedule = amountBeforeAdjust.isNotEqualTo(loan.getPrincpal());
                final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");
                if (isAccountTransfer) {
                    disburseLoanToSavings(loan, command, disburseAmount, paymentDetail);
                    existingTransactionIds.addAll(loan.findExistingTransactionIds());
                    existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());

                } else {
                    existingTransactionIds.addAll(loan.findExistingTransactionIds());
                    existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());
                    LoanTransaction disbursementTransaction = LoanTransaction.disbursement(loan.getOffice(), disburseAmount, paymentDetail,
                            actualDisbursementDate, txnExternalId);
                    disbursementTransaction.updateLoan(loan);
                    loan.addLoanTransaction(disbursementTransaction);
                }
                LocalDate recalculateFrom = null;
                final ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
                archiveScheduleBeforeLaterTranche(loan, actualDisbursementDate);
                regenerateScheduleOnDisbursement(command, loan, recalculateSchedule, scheduleGeneratorDTO, nextPossibleRepaymentDate,
                        rescheduledRepaymentDate);
                if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
                    createAndSaveLoanScheduleArchive(loan, scheduleGeneratorDTO);
                }
                if (configurationDomainService.isPaymnetypeApplicableforDisbursementCharge()) {
                    changedTransactionDetail = loan.disburse(currentUser, command, changes, scheduleGeneratorDTO, paymentDetail);
                } else {
                    changedTransactionDetail = loan.disburse(currentUser, command, changes, scheduleGeneratorDTO, null);
                }
            }
            if (!changes.isEmpty()) {

                saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

                final String noteText = command.stringValueOfParameterNamed("note");
                if (StringUtils.isNotBlank(noteText)) {
                    final Note note = Note.loanNote(loan, noteText);
                    this.noteRepository.save(note);
                }
                if (changedTransactionDetail != null) {
                    for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings()
                            .entrySet()) {
                        this.loanTransactionRepository.save(mapEntry.getValue());
                        this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                    }
                    recordReplay(loan, changedTransactionDetail, "GLIM loan disbursement");
                }
                postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
            }
            final Set<LoanCharge> loanCharges = loan.charges();
            final Map<Long, BigDecimal> disBuLoanCharges = new HashMap<>();
            for (final LoanCharge loanCharge : loanCharges) {
                if (loanCharge.isDueAtDisbursement() && loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()
                        && loanCharge.isChargePending()) {
                    disBuLoanCharges.put(loanCharge.getId(), loanCharge.amountOutstanding());
                }
            }
            final Locale locale = command.extractLocale();
            final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
            for (final Map.Entry<Long, BigDecimal> entrySet : disBuLoanCharges.entrySet()) {
                final PortfolioAccountData savingAccountData = this.accountAssociationsReadPlatformService
                        .retriveLoanLinkedAssociation(loan.getId());
                final SavingsAccount fromSavingsAccount = null;
                final boolean isRegularTransaction = true;
                final boolean isExceptionForBalanceCheck = false;
                final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(actualDisbursementDate, entrySet.getValue(),
                        PortfolioAccountType.SAVINGS, PortfolioAccountType.LOAN, savingAccountData.accountId(), loan.getId(),
                        "Loan Charge Payment", locale, fmt, null, null, LoanTransactionType.REPAYMENT_AT_DISBURSEMENT.getValue(),
                        entrySet.getKey(), null, AccountTransferType.CHARGE_PAYMENT.getValue(), null, null, null, null, null,
                        fromSavingsAccount, isRegularTransaction, isExceptionForBalanceCheck);
                this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);
            }
            updateRecurringCalendarDatesForInterestRecalculation(loan);
            loanAccountDomainService.recalculateAccruals(loan);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanDisbursalBusinessEvent(loan));
        }

        return changes;
    }

    @Transactional
    @Override
    public CommandProcessingResult undoGLIMLoanDisbursal(final Long loanId, final JsonCommand command) {
        // GroupLoanIndividualMonitoringAccount
        // glimAccount=glimRepository.findOne(loanId);
        final Long parentLoanId = loanId;
        GroupLoanIndividualMonitoringAccount parentLoan = glimRepository.findById(parentLoanId).orElseThrow();
        List<Loan> childLoans = this.loanRepository.findByGlimId(loanId);
        CommandProcessingResult result = null;
        int count = 0;
        for (Loan loan : childLoans) {
            result = undoLoanDisbursal(loan.getId(), command);
            if (result.getLoanId() != null) {
                count++;
                // if all the child loans are approved, mark the parent loan as
                // approved
                if (count == parentLoan.getChildAccountsCount()) {
                    parentLoan.setLoanStatus(LoanStatus.APPROVED.getValue());
                    glimRepository.save(parentLoan);
                }
            }
        }
        return result;
    }

    @Transactional
    @Override
    public CommandProcessingResult undoLoanDisbursal(final Long loanId, final JsonCommand command) {

        final AppUser currentUser = getAppUserIfPresent();
        final Loan loan = this.loanAssembler.assembleFrom(loanId);

        // A top-up disbursal first settles the loan it tops up, which closes that loan. Undoing the disbursal therefore
        // has to reopen it. The references needed for that (the topped-up loan and the amount transferred to it) are
        // cleared off the top-up loan by undoDisbursal(), so they are captured while the loan is still disbursed.
        final Long toppedUpLoanId = loan.isTopup() && loan.getTopupLoanDetails() != null
                ? loan.getTopupLoanDetails().getLoanIdToClose()
                : null;
        final BigDecimal topupSettlementAmount = loan.isTopup() && loan.getTopupLoanDetails() != null
                ? loan.getTopupLoanDetails().getTopupAmount()
                : null;
        final LocalDate topupDisbursementDate = toppedUpLoanId == null ? null : loan.getDisbursementDate();
        if (loan.isTopup()) {
            validateTopupUndoReason(command);
            validateTopupUndoHasNoLaterActivity(loan, toppedUpLoanId);
        }

        for (final LoanCharge loanCharge : loan.charges()) {
            if (loanCharge.isDisburseToSavings()) {
                loanCharge.setDueDate(loan.getExpectedDisbursedOnLocalDate());
            }
        }
        checkClientOrGroupActive(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanUndoDisbursalBusinessEvent(loan));
        removeLoanCycle(loan);
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        //
        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);

        final LocalDate recalculateFrom = null;
        loan.setActualDisbursementDate(null);
        loan.setGenericLoanCounter(null); // Reset Generic Loan Counter on un-disbursal
        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        // Remove post dated checks if added.
        loan.removePostDatedChecks();

        final Map<String, Object> changes = loan.undoDisbursal(scheduleGeneratorDTO, existingTransactionIds,
                existingReversedTransactionIds);

        if (!changes.isEmpty()) {
            if (loan.getLoanType().equals(AccountType.GLIM.getValue())) {
                GroupLoanIndividualMonitoringAccount parentLoan = glimRepository.findById(loan.getGlimId()).orElseThrow();
                updateGlimActualPrincipal(parentLoan);
            }
            saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
            rebuildAndSyncDailyLateFeesForLoan(loanId, loan.getExpectedDisbursedOnLocalDate(), DateUtils.getBusinessLocalDate());
            // A top-up loan is disbursed by transferring (part of) its principal to the loan it tops up: that transfer
            // leg is what closed the topped-up loan, so it is reversed and the loan is reopened before the remaining
            // transfers of this loan are reversed.
            final boolean toppedUpLoanReopened = toppedUpLoanId != null && reopenToppedUpLoan(loanId, toppedUpLoanId);
            this.accountTransfersWritePlatformService.reverseAllTransactions(loanId, PortfolioAccountType.LOAN, loan);
            if (toppedUpLoanReopened) {
                changes.put("reopenedLoanId", toppedUpLoanId);
                resetTopupNetDisbursalAmount(loan, command, toppedUpLoanId, topupSettlementAmount, topupDisbursementDate);
                saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
            }
            String noteText = null;
            if (command.hasParameter("note")) {
                noteText = command.stringValueOfParameterNamed("note");
                if (StringUtils.isNotBlank(noteText)) {
                    changes.put("note", noteText);
                    final Note note = Note.loanNote(loan, noteText);
                    this.noteRepository.save(note);
                }
            }
            boolean isAccountTransfer = false;
            final Map<String, Object> accountingBridgeData = loan.deriveAccountingBridgeData(applicationCurrency.toData(),
                    existingTransactionIds, existingReversedTransactionIds, isAccountTransfer);
            journalEntryWritePlatformService.createJournalEntriesForLoan(accountingBridgeData);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanUndoDisbursalBusinessEvent(loan));
        }

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loan.getId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    /**
     * Undoing the disbursal of a top-up loan has to give back the loan the top-up settled. That settlement is the
     * loan-to-loan transfer leg which repaid (and thereby closed) the topped-up loan, so the leg is reversed here and
     * the loan is rebuilt from its remaining transactions: installments become outstanding again, summary and status
     * return to the pre top-up position and the reversal is posted to the ledger.
     *
     * @return true when a settlement was reversed and the topped-up loan was reopened
     */
    private boolean reopenToppedUpLoan(final Long topupLoanId, final Long toppedUpLoanId) {
        final Loan toppedUpLoan = this.loanAssembler.assembleFrom(toppedUpLoanId);

        // Snapshot before reversing anything, so the reversal is picked up by the accounting bridge.
        final List<Long> existingTransactionIds = new ArrayList<>(toppedUpLoan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(toppedUpLoan.findExistingReversedTransactionIds());

        final boolean wasClosed = toppedUpLoan.status().isClosed();
        boolean settlementReversed = false;
        for (final AccountTransferTransaction accountTransfer : this.accountTransferRepository.findAllByLoanId(topupLoanId)) {
            final LoanTransaction settlement = accountTransfer.getToLoanTransaction();
            if (settlement == null || settlement.getLoan() == null || !toppedUpLoanId.equals(settlement.getLoan().getId())
                    || settlement.isReversed()) {
                continue;
            }
            // reverse the instance held by the loan, so the rebuild below sees the reversal
            final LoanTransaction settlementOnLoan = findLoanTransactionById(toppedUpLoan, settlement.getId());
            (settlementOnLoan != null ? settlementOnLoan : settlement).reverse();
            accountTransfer.reverse();
            this.accountTransferRepository.save(accountTransfer);
            settlementReversed = true;
        }

        // A closed loan with no settlement transfer to reverse has not been reopened. Rebuilding it here would leave
        // it closed while the caller reported reopenedLoanId.
        if (!settlementReversed) {
            return false;
        }

        // Rebuild the loan from its remaining transactions. Accrual rows are kept: they are already posted to the
        // ledger and the FK on acc_gl_journal_entry.loan_transaction_id forbids deleting them.
        final ChangedTransactionDetail reopenedReplay = toppedUpLoan.restoreLoanScheduleAndTransactionsPreservingAccruals();
        final boolean reopened = !toppedUpLoan.status().isClosed();
        if (wasClosed && reopened && toppedUpLoan.getLoanSubStatus() != null) {
            // the loan is active again, so it is no longer foreclosed or pending disbursement
            toppedUpLoan.setLoanSubStatus(null);
        }
        saveAndFlushLoanWithDataIntegrityViolationChecks(toppedUpLoan);
        recordReplay(toppedUpLoan, reopenedReplay, "reopen topped-up loan");
        toppedUpLoan.takeLatestReplayDetail();

        final ApplicationCurrency toppedUpLoanCurrency = this.applicationCurrencyRepository
                .findOneWithNotFoundDetection(toppedUpLoan.getCurrency());
        final Map<String, Object> accountingBridgeData = toppedUpLoan.deriveAccountingBridgeData(toppedUpLoanCurrency.toData(),
                existingTransactionIds, existingReversedTransactionIds, false);
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(accountingBridgeData);

        // Closing the loan removes its arrears row, and the loan summary then reports overdue as zero. Rebuild that
        // row from the restored schedule. Do not regenerate daily late fees from the original disbursement date: that
        // posts penalties the loan did not have when the top-up closed it.
        if (reopened) {
            this.loanArrearsAgingService.updateLoanArrearsAgeingDetails(toppedUpLoan);
        }
        return reopened;
    }

    private void validateTopupUndoReason(final JsonCommand command) {
        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource("loan");
        final String noteText = command.stringValueOfParameterNamed("note");
        baseDataValidator.reset().parameter("note").value(noteText).notBlank();
        if (!dataValidationErrors.isEmpty()) {
            throw new PlatformApiDataValidationException(dataValidationErrors);
        }
    }

    /**
     * Undo reverses every live transaction on the top-up loan. A customer repayment, waiver, charge payment, refund or
     * write-off made after disbursement has to be reversed first, otherwise undo silently undoes that activity too.
     * The settlement repayment on the loan being topped up is the top-up itself and does not block the undo.
     */
    private void validateTopupUndoHasNoLaterActivity(final Loan loan, final Long toppedUpLoanId) {
        if (hasBlockingUndoActivity(loan, Set.of())) {
            throw undoBlockedByLaterActivity();
        }
        if (toppedUpLoanId == null) {
            return;
        }
        final Loan toppedUpLoan = this.loanAssembler.assembleFrom(toppedUpLoanId);
        if (hasBlockingUndoActivity(toppedUpLoan, settlementTransactionIds(loan.getId(), toppedUpLoanId))) {
            throw undoBlockedByLaterActivity();
        }
    }

    private GeneralPlatformDomainRuleException undoBlockedByLaterActivity() {
        return new GeneralPlatformDomainRuleException("error.msg.loan.undo.disbursal.repayment.exists",
                "Undo disbursal is not allowed because a repayment or other transaction has been made after disbursement. Reverse that transaction first.");
    }

    private Set<Long> settlementTransactionIds(final Long topupLoanId, final Long toppedUpLoanId) {
        final Set<Long> settlementIds = new HashSet<>();
        for (final AccountTransferTransaction accountTransfer : this.accountTransferRepository.findAllByLoanId(topupLoanId)) {
            final LoanTransaction settlement = accountTransfer.getToLoanTransaction();
            if (settlement != null && settlement.getId() != null && settlement.getLoan() != null
                    && toppedUpLoanId.equals(settlement.getLoan().getId())) {
                settlementIds.add(settlement.getId());
            }
        }
        return settlementIds;
    }

    private boolean hasBlockingUndoActivity(final Loan loan, final Set<Long> ignoredTransactionIds) {
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.getId() != null && ignoredTransactionIds.contains(transaction.getId())) {
                continue;
            }
            if (isBlockingUndoActivity(transaction)) {
                return true;
            }
        }
        return false;
    }

    private boolean isBlockingUndoActivity(final LoanTransaction transaction) {
        return transaction.isRepayment() || transaction.isWaiver() || transaction.isChargePayment()
                || transaction.isRecoveryRepayment() || transaction.isWriteOff() || transaction.isPartialWriteOff()
                || transaction.isRefund() || transaction.isCreditBalanceRefund() || transaction.isRefundForActiveLoan()
                || transaction.isResidualBalanceAdjustment()
                || (transaction.getTypeOf().isPayOff() && transaction.isNotReversed());
    }

    private LoanTransaction findLoanTransactionById(final Loan loan, final Long loanTransactionId) {
        for (final LoanTransaction loanTransaction : loan.getLoanTransactions()) {
            if (loanTransaction.getId() != null && loanTransaction.getId().equals(loanTransactionId)) {
                return loanTransaction;
            }
        }
        return null;
    }

    /**
     * The amount a top-up loan actually disburses to the client is its approved principal less the amount transferred
     * to settle the loan it tops up.
     */
    private void resetTopupNetDisbursalAmount(final Loan loan, final JsonCommand command, final Long toppedUpLoanId,
            final BigDecimal topupSettlementAmount, final LocalDate topupDisbursementDate) {
        BigDecimal settlementAmount = topupSettlementAmount;
        if (settlementAmount == null) {
            LocalDate settlementDate = command.localDateValueOfParameterNamed(LoanApiConstants.disbursementDateParameterName);
            if (settlementDate == null) {
                settlementDate = topupDisbursementDate;
            }
            settlementAmount = this.loanReadPlatformService
                    .retrieveLoanPrePaymentTemplate(LoanTransactionType.REPAYMENT, toppedUpLoanId, settlementDate).getAmount();
        }
        loan.adjustNetDisbursalAmount(loan.getApprovedPrincipal().subtract(settlementAmount));
    }

    @Transactional
    @Override
    public CommandProcessingResult undoLoanForeclosure(final Long loanId, final JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);

        if (loan.getLoanStatus() != 600 || loan.getLoanSubStatus() != 100 || loan.getClosedOnDate() == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.undo.loan.foreclosure.not.allowed",
                    "Undo loan foreclosure is not allowed for this loan");
        }

        LoanTransaction matchingTransaction = loan.getLoanTransactions().stream()
                .filter(loanTransaction -> loan.getClosedOnDate() != null
                        && loan.getClosedOnDate().isEqual(loanTransaction.getTransactionDate()) && loanTransaction.isRepayment())
                .reduce((first, second) -> second) // Get the last matching transaction
                .orElse(null);

        if (matchingTransaction == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.undo.loan.foreclosure.not.allowed.because.transaction.does.not.exist",
                    "Undo loan foreclosure is not allowed for this loan because transaction does not exist");
        }

        if (command == null || StringUtils.isBlank(command.json())) {
            throw new InvalidJsonException();
        }
        this.loanEventApiJsonValidator.validateRequiredTransactionNote(command.json());
        final String note = command.stringValueOfParameterNamed("note");

        Long transactionId = matchingTransaction.getId();

        final LocalDate transactionDate = matchingTransaction.getTransactionDate();
        final BigDecimal transactionAmount = matchingTransaction.getAmount(loan.getCurrency()).getAmount();
        final String txnExternalId = matchingTransaction.getExternalId();
        final String paymentTypeId = null;

        // Build JSON body
        final JsonObject jsonObject = new JsonObject();
        jsonObject.addProperty("transactionDate", transactionDate.toString());
        jsonObject.addProperty("transactionAmount", BigDecimal.ZERO);
        if (txnExternalId != null) {
            jsonObject.addProperty("externalId", txnExternalId);
        }
        jsonObject.addProperty("locale", "en");
        jsonObject.addProperty("dateFormat", "yyyy-MM-dd");
        jsonObject.addProperty("note", note);

        final String jsonBody = jsonObject.toString();

        final JsonElement parsedCommand = this.fromApiJsonHelper.parse(jsonBody);
        JsonCommand adjustmentCommand = JsonCommand.from(jsonBody, parsedCommand, this.fromApiJsonHelper, null, null, null, null, null,
                null, null, null, null, null, null, null);

        return adjustLoanTransaction(loanId, transactionId, adjustmentCommand, Boolean.TRUE);

    }

    @Transactional
    @Override
    public CommandProcessingResult makeGLIMLoanRepayment(final Long loanId, final JsonCommand command) {

        final Long parentLoanId = loanId;

        glimRepository.findById(parentLoanId).orElseThrow();
        validateLoanRepaymentAmountsMustMatch(command);

        JsonArray repayments = command.arrayOfParameterNamed("formDataArray");
        JsonCommand childCommand = null;
        CommandProcessingResult result = null;
        JsonObject jsonObject = null;

        Long[] childLoanId = new Long[repayments.size()];
        for (int i = 0; i < repayments.size(); i++) {
            jsonObject = repayments.get(i).getAsJsonObject();
            log.info("{}", jsonObject.toString());
            childLoanId[i] = jsonObject.get("loanId").getAsLong();
        }
        int j = 0;
        for (JsonElement element : repayments) {
            childCommand = JsonCommand.fromExistingCommand(command, element);
            result = makeLoanRepayment(LoanTransactionType.REPAYMENT, childLoanId[j++], childCommand, false, false);
        }
        return result;
    }

    private static void validateLoanRepaymentAmountsMustMatch(JsonCommand command) {
        final BigDecimal totalTransactionAmount = command.bigDecimalValueOfParameterNamed("totalTransactionAmount");
        final BigDecimal derivedTotalTransactionAmount = command.bigDecimalValueOfParameterNamed("derivedTotalTransactionAmount");
        if (totalTransactionAmount == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.totalTransactionAmount.is.required",
                    "Field totalTransactionAmount is required ");
        }
        if (derivedTotalTransactionAmount == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.derivedTotalTransactionAmount.is.required",
                    "Field derivedTotalTransactionAmount is required ");
        }
        if (totalTransactionAmount.compareTo(derivedTotalTransactionAmount) != 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.transactionAmount.not.equal.to.derivedTransactionAmount",
                    "Transaction amount is not equal to derived transaction amount");
        }
    }

    @Transactional
    @Override
    public CommandProcessingResult makeLoanRepayment(final LoanTransactionType repaymentTransactionType, final Long loanId,
            final JsonCommand command, final boolean isRecoveryRepayment, final boolean isPayOff) {

        lock.lock();
        try {
            final AppUser currentUser = getAppUserIfPresent();
            this.loanRepositoryWrapper.findOneForUpdate(loanId);
            final Loan loan = this.loanAssembler.assembleFrom(loanId);
            if (loan.getLoanStatus() != 300 && isRecoveryRepayment != true) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.not.in.active.status.repayment.or.waiver.is.not.allowed",
                        "Loan is not in active status so repayment or waiver is not allowed");
            }
            // add because pay off feature
            if (command.integerValueOfParameterNamed("paymentTypeId") != null) {
                if (command.integerValueOfParameterNamed("paymentTypeId") == 100 && isRecoveryRepayment != true) {
                    // Route to Waive Interest.
                    // Note This is for Data Migration Only.
                    return waiveInterestOnLoan(command.getLoanId(), command);
                }
            }

            this.loanUtilService.validateRepaymentTransactionType(repaymentTransactionType, isPayOff);
            this.loanEventApiJsonValidator.validateNewRepaymentTransaction(command.json(),
                    repaymentTransactionType.isRepayment() || repaymentTransactionType.isPayOff());

            final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");
            final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");
            if (repaymentTransactionType.isRepayment() && loan.isMultiDisburmentLoan()) {
                final ScheduleGeneratorDTO repaymentScheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, null);
                final BigDecimal maximumRepaymentAmount = loan.fetchPrepaymentDetail(repaymentScheduleGeneratorDTO, transactionDate)
                        .getTotalOutstanding(loan.getCurrency()).getAmount();
                if (transactionAmount.compareTo(maximumRepaymentAmount) > 0) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.repayment.exceeds.disbursed.outstanding",
                            "The repayment amount cannot exceed the outstanding amount of the disbursed tranches.", transactionAmount,
                            maximumRepaymentAmount);
                }
            }
            if (repaymentTransactionType.isPayOff() && loan.isMultiDisburmentLoan()) {
                final ScheduleGeneratorDTO payoffScheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, null);
                final BigDecimal maximumPayoffAmount = loan.fetchPrepaymentDetail(payoffScheduleGeneratorDTO, transactionDate)
                        .getTotalOutstanding(loan.getCurrency()).getAmount();
                if (transactionAmount.compareTo(maximumPayoffAmount) > 0) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.payoff.exceeds.disbursed.outstanding",
                            "The payoff amount cannot exceed the outstanding amount of the disbursed tranches.", transactionAmount,
                            maximumPayoffAmount);
                }
            }
            final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");
            final Long originalTransactionId = isRecoveryRepayment ? command.longValueOfParameterNamed("originalTransactionId") : null;
            final boolean correctedRecoveryRepost = isRecoveryRepayment && originalTransactionId != null;
            if (!isRecoveryRepayment && (originalTransactionId != null || command.parameterExists("correctionDate"))) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.transaction.correction.not.supported",
                        "Correction metadata is only supported for recovery payments on written-off loans.");
            }
            if (isRecoveryRepayment && !correctedRecoveryRepost && command.parameterExists("correctionDate")) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.correction.reference.required",
                        "A correction date is only supported when reposting a reversed recovery payment.");
            }
            final LoanTransaction originalRecoveryTransaction = originalTransactionId == null ? null
                    : validateRecoveryCorrectionReference(loan, originalTransactionId);
            final LocalDate correctionDate = correctedRecoveryRepost
                    ? resolveCorrectionDate(loan, originalRecoveryTransaction.getTransactionDate(),
                            command.localDateValueOfParameterNamed("correctionDate"))
                    : null;

            final Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
            changes.put("transactionAmount", command.stringValueOfParameterNamed("transactionAmount"));
            changes.put("locale", command.locale());
            changes.put("dateFormat", command.dateFormat());
            changes.put("paymentTypeId", command.stringValueOfParameterNamed("paymentTypeId"));
            if (originalTransactionId != null) {
                changes.put("originalTransactionId", originalTransactionId);
            }
            if (correctionDate != null) {
                changes.put("correctionDate", correctionDate.toString());
            }

            final String noteText = command.stringValueOfParameterNamed("note");
            if (StringUtils.isNotBlank(noteText)) {
                changes.put("note", noteText);
            }
            final PaymentDetail paymentDetail = this.paymentDetailWritePlatformService.createAndPersistPaymentDetail(command, changes);
            final Boolean isHolidayValidationDone = false;
            final HolidayDetailDTO holidayDetailDto = null;
            boolean isAccountTransfer = false;
            final CommandProcessingResultBuilder commandProcessingResultBuilder = new CommandProcessingResultBuilder();
            LoanTransaction loanTransaction = makeRepayment(repaymentTransactionType, loan,
                    commandProcessingResultBuilder, transactionDate, transactionAmount, paymentDetail, noteText, txnExternalId,
                    isRecoveryRepayment, isAccountTransfer, holidayDetailDto, isHolidayValidationDone, false,
                    originalRecoveryTransaction == null ? null : originalRecoveryTransaction.getId(), correctionDate,
                    originalRecoveryTransaction != null);

            // Update loan transaction on repayment.
            if (AccountType.fromInt(loan.getLoanType()).isIndividualAccount()) {
                Set<LoanCollateralManagement> loanCollateralManagements = loan.getLoanCollateralManagements();
                for (LoanCollateralManagement loanCollateralManagement : loanCollateralManagements) {
                    loanCollateralManagement.setLoanTransactionData(loanTransaction);
                    ClientCollateralManagement clientCollateralManagement = loanCollateralManagement.getClientCollateralManagement();

                    if (loan.status().isClosed()) {
                        loanCollateralManagement.setIsReleased(true);
                        BigDecimal quantity = loanCollateralManagement.getQuantity();
                        clientCollateralManagement.updateQuantity(clientCollateralManagement.getQuantity().add(quantity));
                        loanCollateralManagement.setClientCollateralManagement(clientCollateralManagement);
                    }
                }
                this.loanAccountDomainService.updateLoanCollateralTransaction(loanCollateralManagements);
            }
            try {
                final LoanRepaymentConfirmationData repaymentConfirmationData = loanReadPlatformService
                        .generateLoanPaymentReceipt(loanTransaction.getId());
                List<LoanRepaymentScheduleData> scheduleDataList = loanReadPlatformService.getLoanRepaymentScheduleData(loanId);
                repaymentConfirmationData.setScheduleDataList(scheduleDataList);

                activeMqNotificationDomainService.buildNotification("ALL_FUNCTION", "LoanRepaymentConfirmation",
                        repaymentConfirmationData.getTransactionId(), this.fromApiJsonHelper.toJson(repaymentConfirmationData), "PENDING",
                        context.authenticatedUser().getId(), currentUser.getOffice().getId(),
                        this.env.getProperty("fineract.activemq.loanRepaymentConfirmationQueue"));
            } catch (Exception ex) {
                throw ex;
                // Don't react to this exception because If messaging fails, RpPayment Transaction shouldn't rollback
            }

            // Settlement surplus remains in overpayment liability for the controlled refund workflow.
            // update account to cache these value. They will be used on GLIM Overview Table and used to post Loan
            // Account
            // to CRB TransUnion
            loan.setLastRepaymentDate(transactionDate);
            loan.setLastRepaymentAmount(transactionAmount);
            loanRepositoryWrapper.saveAndFlush(loan);

            return commandProcessingResultBuilder.withCommandId(command.commandId()) //
                    .withLoanId(loanId) //
                    .with(changes) //
                    .build();
        } finally {
            lock.unlock();
        }
    }

    @Transactional
    @Override
    public Map<String, Object> makeLoanBulkRepayment(final CollectionSheetBulkRepaymentCommand bulkRepaymentCommand) {

        final SingleRepaymentCommand[] repaymentCommand = bulkRepaymentCommand.getLoanTransactions();
        final Map<String, Object> changes = new LinkedHashMap<>();
        final boolean isRecoveryRepayment = false;

        if (repaymentCommand == null) {
            return changes;
        }
        List<Long> transactionIds = new ArrayList<>();
        boolean isAccountTransfer = false;
        HolidayDetailDTO holidayDetailDTO = null;
        Boolean isHolidayValidationDone = false;
        final boolean allowTransactionsOnHoliday = this.configurationDomainService.allowTransactionsOnHolidayEnabled();
        for (final SingleRepaymentCommand singleLoanRepaymentCommand : repaymentCommand) {
            if (singleLoanRepaymentCommand != null) {
                Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(singleLoanRepaymentCommand.getLoanId());
                final List<Holiday> holidays = this.holidayRepository.findByOfficeIdAndGreaterThanDate(loan.getOfficeId(),
                        singleLoanRepaymentCommand.getTransactionDate());
                final WorkingDays workingDays = this.workingDaysRepository.findOne();
                final boolean allowTransactionsOnNonWorkingDay = this.configurationDomainService.allowTransactionsOnNonWorkingDayEnabled();
                boolean isHolidayEnabled = false;
                isHolidayEnabled = this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled();
                holidayDetailDTO = new HolidayDetailDTO(isHolidayEnabled, holidays, workingDays, allowTransactionsOnHoliday,
                        allowTransactionsOnNonWorkingDay);
                loan.validateRepaymentDateIsOnHoliday(singleLoanRepaymentCommand.getTransactionDate(),
                        holidayDetailDTO.isAllowTransactionsOnHoliday(), holidayDetailDTO.getHolidays());
                loan.validateRepaymentDateIsOnNonWorkingDay(singleLoanRepaymentCommand.getTransactionDate(),
                        holidayDetailDTO.getWorkingDays(), holidayDetailDTO.isAllowTransactionsOnNonWorkingDay());
                isHolidayValidationDone = true;
                break;
            }

        }
        for (final SingleRepaymentCommand singleLoanRepaymentCommand : repaymentCommand) {
            if (singleLoanRepaymentCommand != null) {
                final Loan loan = this.loanAssembler.assembleFrom(singleLoanRepaymentCommand.getLoanId());
                final PaymentDetail paymentDetail = singleLoanRepaymentCommand.getPaymentDetail();
                if (paymentDetail != null && paymentDetail.getId() == null) {
                    this.paymentDetailWritePlatformService.persistPaymentDetail(paymentDetail);
                }
                final CommandProcessingResultBuilder commandProcessingResultBuilder = new CommandProcessingResultBuilder();
                LoanTransaction loanTransaction = makeRepayment(LoanTransactionType.REPAYMENT, loan, commandProcessingResultBuilder,
                        bulkRepaymentCommand.getTransactionDate(), singleLoanRepaymentCommand.getTransactionAmount(), paymentDetail,
                        bulkRepaymentCommand.getNote(), null, isRecoveryRepayment, isAccountTransfer, holidayDetailDTO,
                        isHolidayValidationDone);
                transactionIds.add(loanTransaction.getId());
            }
        }
        changes.put("loanTransactions", transactionIds);
        return changes;
    }

    private LoanTransaction makeRepayment(final LoanTransactionType repaymentTransactionType, final Loan loan,
            final CommandProcessingResultBuilder commandProcessingResultBuilder, final LocalDate transactionDate,
            final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText, final String txnExternalId,
            final boolean isRecoveryRepayment, final boolean isAccountTransfer, final HolidayDetailDTO holidayDetailDto,
            final Boolean isHolidayValidationDone) {
        return makeRepayment(repaymentTransactionType, loan, commandProcessingResultBuilder, transactionDate, transactionAmount,
                paymentDetail, noteText, txnExternalId, isRecoveryRepayment, isAccountTransfer, holidayDetailDto, isHolidayValidationDone,
                false, null, null, false);
    }

    private LoanTransaction makeRepayment(final LoanTransactionType repaymentTransactionType, final Loan loan,
            final CommandProcessingResultBuilder commandProcessingResultBuilder, final LocalDate transactionDate,
            final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText, final String txnExternalId,
            final boolean isRecoveryRepayment, final boolean isAccountTransfer, final HolidayDetailDTO holidayDetailDto,
            final Boolean isHolidayValidationDone, final boolean isLoanToLoanTransfer, final Long originalTransactionId,
            final LocalDate correctionDate, final boolean bypassLastTransactionDateValidation) {
        LoanTransaction loanTransaction = this.loanAccountDomainService.makeRepayment(repaymentTransactionType, loan,
                commandProcessingResultBuilder, transactionDate, transactionAmount, paymentDetail, noteText, txnExternalId,
                isRecoveryRepayment, isAccountTransfer, holidayDetailDto, isHolidayValidationDone, isLoanToLoanTransfer,
                originalTransactionId, correctionDate, bypassLastTransactionDateValidation);
        return loanTransaction;
    }

    @Transactional
    @Override
    public CommandProcessingResult adjustLoanTransaction(final Long loanId, final Long transactionId, final JsonCommand command,
            Boolean isUndoForeClosure) {

        AppUser currentUser = getAppUserIfPresent();

        this.loanEventApiJsonValidator.validateTransaction(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (isUndoForeClosure == false && loan.status().isClosed() && loan.getLoanSubStatus() != null
                && loan.getLoanSubStatus().equals(LoanSubStatus.FORECLOSED.getValue())) {
            final String defaultUserMessage = "The loan cannot reopend as it is foreclosed.";
            throw new LoanForeclosureException("loan.cannot.be.reopened.as.it.is.foreclosured", defaultUserMessage, loanId);
        }
        checkClientOrGroupActive(loan);
        final LoanTransaction transactionToAdjust = this.loanTransactionRepository.findById(transactionId)
                .orElseThrow(() -> new LoanTransactionNotFoundException(transactionId));
        if (transactionToAdjust.isRepaymentType() || transactionToAdjust.isRecoveryRepayment() || transactionToAdjust.isPayoff()) {
            this.loanEventApiJsonValidator.validateRepaymentAdjustment(command.json());
        }
        this.loanEventApiJsonValidator.validateRequiredTransactionNote(command.json());
        businessEventNotifierService.notifyPreBusinessEvent(
                new LoanAdjustTransactionBusinessEvent(new LoanAdjustTransactionBusinessEvent.Data(transactionToAdjust)));
        if (this.accountTransfersReadPlatformService.isAccountTransfer(transactionId, PortfolioAccountType.LOAN)) {
            throw new PlatformServiceUnavailableException("error.msg.loan.transfer.transaction.update.not.allowed",
                    "Loan transaction:" + transactionId + " update not allowed as it involves in account transfer", transactionId);
        }
        if (loan.isClosedWrittenOff()) {
            throw new PlatformServiceUnavailableException("error.msg.loan.written.off.update.not.allowed",
                    "Loan transaction:" + transactionId + " update not allowed as loan status is written off", transactionId);
        }

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");
        final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");
        final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("transactionAmount", command.stringValueOfParameterNamed("transactionAmount"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());
        changes.put("paymentTypeId", command.stringValueOfParameterNamed("paymentTypeId"));

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        final Money transactionAmountAsMoney = Money.of(loan.getCurrency(), transactionAmount);
        final PaymentDetail paymentDetail = this.paymentDetailWritePlatformService.createPaymentDetail(command, changes);
        LoanTransaction newTransactionDetail = transactionToAdjust.isPayoff()
                ? LoanTransaction.repaymentType(LoanTransactionType.PAY_OFF, loan.getOffice(), transactionAmountAsMoney, paymentDetail,
                        transactionDate, txnExternalId)
                : LoanTransaction.repayment(loan.getOffice(), transactionAmountAsMoney, paymentDetail, transactionDate, txnExternalId);
        if (transactionToAdjust.isInterestWaiver()) {
            Money unrecognizedIncome = transactionAmountAsMoney.zero();
            Money interestComponent = transactionAmountAsMoney;
            if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
                Money receivableInterest = loan.getReceivableInterest(transactionDate);
                if (transactionAmountAsMoney.isGreaterThan(receivableInterest)) {
                    interestComponent = receivableInterest;
                    unrecognizedIncome = transactionAmountAsMoney.minus(receivableInterest);
                }
            }
            newTransactionDetail = LoanTransaction.waiver(loan.getOffice(), loan, transactionAmountAsMoney, transactionDate,
                    interestComponent, unrecognizedIncome, null);
        }

        LocalDate recalculateFrom = null;

        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            recalculateFrom = transactionToAdjust.getTransactionDate().isAfter(transactionDate) ? transactionDate
                    : transactionToAdjust.getTransactionDate();
        }

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        // Determine if this is a post-transfer correction that should bypass transfer date validation
        boolean bypassTransferDateValidation = false;
        Client client = loan.client();
        if (client != null && client.getOfficeJoiningLocalDate() != null) {
            final LocalDate clientOfficeJoiningDate = client.getOfficeJoiningLocalDate();
            if (transactionToAdjust.getTransactionDate().isBefore(clientOfficeJoiningDate)) {
                bypassTransferDateValidation = true;
            }
        }

        final ChangedTransactionDetail changedTransactionDetail = loan.adjustExistingTransaction(newTransactionDetail,
                defaultLoanLifecycleStateMachine(), transactionToAdjust, existingTransactionIds, existingReversedTransactionIds,
                scheduleGeneratorDTO, bypassTransferDateValidation);

        if (newTransactionDetail.isGreaterThanZero(loan.getPrincpal().getCurrency())) {
            if (paymentDetail != null) {
                this.paymentDetailWritePlatformService.persistPaymentDetail(paymentDetail);
            }
            newTransactionDetail.setOriginalTransactionId(transactionToAdjust.getId());
            this.loanTransactionRepository.saveAndFlush(newTransactionDetail);
        }

        /***
         * TODO Vishwas Batch save is giving me a HibernateOptimisticLockingFailureException, looping and saving for the
         * time being, not a major issue for now as this loop is entered only in edge cases (when a adjustment is made
         * before the latest payment recorded against the loan)
         ***/
        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                // update loan with references to the newly created transactions
                loan.addLoanTransaction(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
        }

        final boolean transactionWasUndone = !newTransactionDetail.isGreaterThanZero(loan.getPrincpal().getCurrency());
        final String adjustmentAction = transactionWasUndone ? "undo" : "update";
        final String adjustmentReason = StringUtils.defaultIfBlank(command.stringValueOfParameterNamed("note"), "unknown");
        recordReplay(loan, changedTransactionDetail,
                adjustmentAction + " of transaction " + transactionId + ". Reason: " + adjustmentReason);

        final LoanTransaction settlingTransaction = newTransactionDetail.isGreaterThanZero(loan.getPrincpal().getCurrency())
                ? newTransactionDetail
                : latestLivePayment(loan, transactionToAdjust);
        final LoanTransaction futureInterestCancellation = loan.reconcileFutureInterestCancellation(settlingTransaction,
                settlingTransaction.getTransactionDate());
        if (futureInterestCancellation != null) {
            this.loanTransactionRepository.saveAndFlush(futureInterestCancellation);
        }
        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        // CGLT-649: symmetric counterpart to the makeLoanRepayment redraw sweep. If reversing/adjusting this
        // repayment has left the loan owing money again (outstanding > 0) while a deposit-redraw is still live,
        // that redraw is now phantom - a loan with arrears cannot hold a redrawable surplus. Unwind it and zero
        // the redraw account so the loan is not stranded in OVERPAID with a withdrawable balance it never funded
        // (root cause of loan 000422992, missed by the CGLT-592 sweep).
        final BigDecimal outstandingAfterAdjustment = loan.getSummary() == null ? null : loan.getSummary().getTotalOutstanding();
        if (outstandingAfterAdjustment != null && outstandingAfterAdjustment.compareTo(BigDecimal.ZERO) > 0) {
            this.loanRepositoryWrapper.reversePhantomRedrawsAndZeroAccount(loan, currentUser, loanId);
        }

        final String noteText = command.stringValueOfParameterNamed("note");
        String enhancedNoteText = noteText;
        if (bypassTransferDateValidation) {
            enhancedNoteText = "[POST-CLIENT-TRANSFER-CORRECTION] Performed By " + currentUser.getDisplayName() + " : "
                    + (noteText != null ? noteText : "Post-transfer adjustment");

        }
        if (StringUtils.isNotBlank(enhancedNoteText)) {
            changes.put("note", enhancedNoteText);
            Note note = null;
            /**
             * If a new transaction is not created, associate note with the transaction to be adjusted
             **/
            if (newTransactionDetail.isGreaterThanZero(loan.getPrincpal().getCurrency())) {
                note = Note.loanTransactionNote(loan, newTransactionDetail, enhancedNoteText);
                this.noteRepository.save(note);
            }
            final String actor = currentUser == null || StringUtils.isBlank(currentUser.getDisplayName()) ? "unknown"
                    : currentUser.getDisplayName();
            final String replacementRef = transactionWasUndone || newTransactionDetail.getId() == null ? "unknown"
                    : newTransactionDetail.getId().toString();
            final String reversalNote = fitTransactionNote("Reversed by " + adjustmentAction + ". Trigger: " + adjustmentAction
                    + " of this transaction. Reason: " + enhancedNoteText + ". Performed by: " + actor + ". Replacement transaction: "
                    + replacementRef + ".");
            this.noteRepository.save(Note.loanTransactionNote(loan, transactionToAdjust, reversalNote));
        }

        Collection<Long> transactionIds = new ArrayList<>();
        List<LoanTransaction> transactions = loan.getLoanTransactions();
        for (LoanTransaction transaction : transactions) {
            if (transaction.isRefund() && transaction.isNotReversed()) {
                transactionIds.add(transaction.getId());
            }
        }

        if (!transactionIds.isEmpty()) {
            this.accountTransfersWritePlatformService.reverseTransfersWithFromAccountTransactions(transactionIds,
                    PortfolioAccountType.LOAN);
            loan.updateLoanSummarAndStatus();
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);

        this.loanAccountDomainService.recalculateAccruals(loan);
        LoanAdjustTransactionBusinessEvent.Data eventData = new LoanAdjustTransactionBusinessEvent.Data(transactionToAdjust);
        if (newTransactionDetail.isRepaymentType() && newTransactionDetail.isGreaterThanZero(loan.getPrincpal().getCurrency())) {
            eventData.setNewTransactionDetail(newTransactionDetail);
        }
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(eventData));

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(transactionId)
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult reverseLoanAccrual(final Long loanId, final Long transactionId, final JsonCommand command) {

        this.loanEventApiJsonValidator.validateAccrualReversal(command.json());
        final LocalDate postingDate = command.localDateValueOfParameterNamed("transactionDate");

        this.loanRepositoryWrapper.findOneForUpdate(loanId);
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);

        // Resolve from the loan's collection so reverse() is visible to deriveAccountingBridgeData /
        // rebuildAccrualDerivedFieldsFromNonReversedAccruals (same persistence-context instance).
        LoanTransaction transactionToReverse = null;
        for (final LoanTransaction loanTransaction : loan.getLoanTransactions()) {
            if (transactionId.equals(loanTransaction.getId())) {
                transactionToReverse = loanTransaction;
                break;
            }
        }
        if (transactionToReverse == null) {
            throw new LoanTransactionNotFoundException(transactionId);
        }
        businessEventNotifierService.notifyPreBusinessEvent(
                new LoanAdjustTransactionBusinessEvent(new LoanAdjustTransactionBusinessEvent.Data(transactionToReverse)));

        if (transactionToReverse.isNotBelongingToLoanOf(loan)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.transaction.loan.mismatch",
                    "The selected transaction does not belong to the specified loan.");
        }
        // isAccrual() also requires not-reversed; check type + reversed separately for clear errors.
        if (!LoanTransactionType.ACCRUAL.equals(transactionToReverse.getTypeOf())) {
            throw new InvalidLoanTransactionTypeException("transaction", "reverse.accrual.is.only.allowed.for.accrual.transactions",
                    "Only accrual transactions can be reversed with this command.");
        }
        if (transactionToReverse.isReversed()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.accrual.already.reversed",
                    "The selected accrual has already been reversed.");
        }
        if (postingDate.isBefore(transactionToReverse.getTransactionDate()) || postingDate.isAfter(DateUtils.getBusinessLocalDate())) {
            throwTransactionValidationError("error.msg.loan.accrual.reversal.date.out.of.range",
                    "The accrual reversal date must be between the original accrual date and the current business date.", "transactionDate",
                    postingDate);
        }

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        existingTransactionIds.addAll(loan.findExistingTransactionIds());
        existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());

        transactionToReverse.reverse();
        transactionToReverse.manuallyAdjustedOrReversed();
        loan.rebuildAccrualDerivedFieldsFromNonReversedAccruals();

        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());
        changes.put("reversedAccrualTransactionId", transactionId);

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanTransactionNote(loan, transactionToReverse, noteText);
            this.noteRepository.save(note);
        }

        // Do not call recalculateAccruals — that can re-post accrual through accrued_till.
        this.journalEntryWritePlatformService.reverseLoanAccrualJournalEntries(
                loanAccountingBridgeData(loan, existingTransactionIds, existingReversedTransactionIds), postingDate);

        final LoanAdjustTransactionBusinessEvent.Data eventData = new LoanAdjustTransactionBusinessEvent.Data(transactionToReverse);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(eventData));

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(transactionId)
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult reverseLoanRecoveryPayment(final Long loanId, final Long transactionId, final JsonCommand command) {

        AppUser currentUser = getAppUserIfPresent();
        this.loanEventApiJsonValidator.validateRecoveryPaymentReversal(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanTransaction transactionToReverse = this.loanTransactionRepository.findById(transactionId)
                .orElseThrow(() -> new LoanTransactionNotFoundException(transactionId));
        businessEventNotifierService.notifyPreBusinessEvent(
                new LoanAdjustTransactionBusinessEvent(new LoanAdjustTransactionBusinessEvent.Data(transactionToReverse)));

        if (transactionToReverse.isNotBelongingToLoanOf(loan)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.transaction.loan.mismatch",
                    "The selected transaction does not belong to the specified loan.");
        }
        if (this.accountTransfersReadPlatformService.isAccountTransfer(transactionId, PortfolioAccountType.LOAN)) {
            throw new PlatformServiceUnavailableException("error.msg.loan.transfer.transaction.update.not.allowed",
                    "Loan transaction:" + transactionId + " update not allowed as it involves in account transfer", transactionId);
        }
        if (!loan.isClosedWrittenOff()) {
            throw new PlatformServiceUnavailableException("error.msg.loan.recovery.payment.reverse.not.allowed",
                    "Recovery payments can only be reversed while the loan remains written off.", transactionId);
        }
        if (!transactionToReverse.isRecoveryRepaymentType()) {
            throw new InvalidLoanTransactionTypeException("transaction",
                    "reverse.recovery.payment.is.only.allowed.for.recovery.transactions",
                    "Only recovery payment transactions can be reversed with this command.");
        }
        if (transactionToReverse.isReversed()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.already.reversed",
                    "The selected recovery payment has already been reversed.");
        }

        final LocalDate reversalDate = command.localDateValueOfParameterNamed("transactionDate");
        validateRecoveryPaymentReversalDate(transactionToReverse, reversalDate);
        final LocalDate correctionDate = resolveCorrectionDate(loan, transactionToReverse.getTransactionDate(),
                command.parameterExists("correctionDate") ? command.localDateValueOfParameterNamed("correctionDate") : null);

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        existingTransactionIds.addAll(loan.findExistingTransactionIds());
        existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());

        transactionToReverse.reverse();
        transactionToReverse.manuallyAdjustedOrReversed();

        LoanTransaction reversalTransaction = LoanTransaction.reversal(transactionToReverse, reversalDate, correctionDate);
        reversalTransaction.updateLoan(loan);
        reversalTransaction = this.loanTransactionRepository.saveAndFlush(reversalTransaction);
        loan.addLoanTransaction(reversalTransaction);
        loan.updateLoanSummaryDerivedFields();

        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());
        if (correctionDate != null) {
            changes.put("correctionDate", correctionDate.toString());
        }

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanTransactionNote(loan, reversalTransaction, noteText);
            this.noteRepository.save(note);
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        this.loanAccountDomainService.recalculateAccruals(loan);

        final LoanAdjustTransactionBusinessEvent.Data eventData = new LoanAdjustTransactionBusinessEvent.Data(transactionToReverse);
        eventData.setNewTransactionDetail(reversalTransaction);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(eventData));

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(reversalTransaction.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult waiveInterestOnLoan(final Long loanId, final JsonCommand command) {

        AppUser currentUser = getAppUserIfPresent();

        this.loanEventApiJsonValidator.validateTransaction(command.json());

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("transactionAmount", command.stringValueOfParameterNamed("transactionAmount"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());
        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");
        final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");
        final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        final Money transactionAmountAsMoney = Money.of(loan.getCurrency(), transactionAmount);
        Money unrecognizedIncome = transactionAmountAsMoney.zero();
        Money interestComponent = transactionAmountAsMoney;
        if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            Money receivableInterest = loan.getReceivableInterest(transactionDate);
            if (transactionAmountAsMoney.isGreaterThan(receivableInterest)) {
                interestComponent = receivableInterest;
                unrecognizedIncome = transactionAmountAsMoney.minus(receivableInterest);

            }
        }
        final LoanTransaction waiveInterestTransaction = LoanTransaction.waiver(loan.getOffice(), loan, interestComponent, transactionDate,
                transactionAmountAsMoney, unrecognizedIncome, txnExternalId);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanWaiveInterestBusinessEvent(waiveInterestTransaction));
        LocalDate recalculateFrom = null;
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            recalculateFrom = transactionDate;
        }

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
        final ChangedTransactionDetail changedTransactionDetail = loan.waiveInterest(waiveInterestTransaction,
                defaultLoanLifecycleStateMachine(), existingTransactionIds, existingReversedTransactionIds, scheduleGeneratorDTO);

        this.loanTransactionRepository.saveAndFlush(waiveInterestTransaction);

        /***
         * TODO Vishwas Batch save is giving me a HibernateOptimisticLockingFailureException, looping and saving for the
         * time being, not a major issue for now as this loop is entered only in edge cases (when a waiver is made
         * before the latest payment recorded against the loan)
         ***/
        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                // update loan with references to the newly created transactions
                loan.addLoanTransaction(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
            recordReplay(loan, changedTransactionDetail, "interest waiver");
        }

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanTransactionNote(loan, waiveInterestTransaction, noteText);
            this.noteRepository.save(note);
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        loanAccountDomainService.recalculateAccruals(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanWaiveInterestBusinessEvent(waiveInterestTransaction));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(waiveInterestTransaction.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult writeOff(final Long loanId, final JsonCommand command) {
        final AppUser currentUser = getAppUserIfPresent();

        this.loanEventApiJsonValidator.validateTransactionWithNoAmount(command.json());

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (command.hasParameter("writeoffReasonId")) {
            Long writeoffReasonId = command.longValueOfParameterNamed("writeoffReasonId");
            CodeValue writeoffReason = this.codeValueRepository
                    .findOneByCodeNameAndIdWithNotFoundDetection(LoanApiConstants.WRITEOFFREASONS, writeoffReasonId);
            changes.put("writeoffReasonId", writeoffReasonId);
            loan.updateWriteOffReason(writeoffReason);
        }

        checkClientOrGroupActive(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanWrittenOffPreBusinessEvent(loan));
        entityDatatableChecksWritePlatformService.runTheCheckForProduct(loanId, EntityTables.LOAN.getName(),
                StatusEnum.WRITE_OFF.getCode().longValue(), EntityTables.LOAN.getForeignKeyColumnNameOnDatatable(), loan.productId());

        removeLoanCycle(loan);

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        updateLoanCounters(loan, loan.getDisbursementDate());

        LocalDate recalculateFrom = null;
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            recalculateFrom = command.localDateValueOfParameterNamed("transactionDate");
        }

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        final ChangedTransactionDetail changedTransactionDetail = loan.closeAsWrittenOff(command, defaultLoanLifecycleStateMachine(),
                changes, existingTransactionIds, existingReversedTransactionIds, currentUser, scheduleGeneratorDTO);
        LoanTransaction writeOff = changedTransactionDetail.getNewTransactionMappings().remove(0L);
        this.loanTransactionRepository.saveAndFlush(writeOff);
        // CGLT-632: record the future unaccrued interest cancelled by this write-off as its own audit transaction.
        final LoanTransaction futureInterestCancellation = loan.reconcileFutureInterestCancellation(writeOff,
                writeOff.getTransactionDate());
        if (futureInterestCancellation != null) {
            this.loanTransactionRepository.saveAndFlush(futureInterestCancellation);
        }
        for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
            this.loanTransactionRepository.save(mapEntry.getValue());
            this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
        }
        recordReplay(loan, changedTransactionDetail, "loan write-off");
        saveLoanWithDataIntegrityViolationChecks(loan);
        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanTransactionNote(loan, writeOff, noteText);
            this.noteRepository.save(note);
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        loanAccountDomainService.recalculateAccruals(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanWrittenOffPostBusinessEvent(writeOff));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(writeOff.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult partialWriteOff(final Long loanId, final JsonCommand command) {
        final AppUser currentUser = getAppUserIfPresent();

        final Loan loan = this.loanAssembler.assembleFrom(loanId);

        this.loanEventApiJsonValidator.validatePartialWriteOffTransactionForLoan(command.json(), loan);

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());

        // Extract write-off components
        final BigDecimal principalPortion = command.bigDecimalValueOfParameterNamed("principalPortion");
        final BigDecimal interestPortion = command.bigDecimalValueOfParameterNamed("interestPortion");
        final BigDecimal feeChargesPortion = command.bigDecimalValueOfParameterNamed("feeChargesPortion");
        final BigDecimal penaltyChargesPortion = command.bigDecimalValueOfParameterNamed("penaltyChargesPortion");
        final String reason = command.stringValueOfParameterNamed("reason");

        // Calculate total write-off amount with null guards
        final BigDecimal totalWriteOffAmount = (principalPortion != null ? principalPortion : BigDecimal.ZERO)
                .add(interestPortion != null ? interestPortion : BigDecimal.ZERO)
                .add(feeChargesPortion != null ? feeChargesPortion : BigDecimal.ZERO)
                .add(penaltyChargesPortion != null ? penaltyChargesPortion : BigDecimal.ZERO);

        changes.put("principalPortion", principalPortion);
        changes.put("interestPortion", interestPortion);
        changes.put("feeChargesPortion", feeChargesPortion);
        changes.put("penaltyChargesPortion", penaltyChargesPortion);
        changes.put("reason", reason);

        checkClientOrGroupActive(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanWrittenOffPreBusinessEvent(loan));

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        final LocalDate writeOffDate = command.localDateValueOfParameterNamed("transactionDate");
        final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");

        // Create partial write-off transaction
        LoanTransaction partialWriteOffTransaction = LoanTransaction.partialWriteoff(loan, loan.getOffice(), writeOffDate,
                totalWriteOffAmount, principalPortion, interestPortion, feeChargesPortion, penaltyChargesPortion, txnExternalId);

        // Capture loan balance before write-off
        final Money loanBalanceBefore = loan.getLoanSummary().getTotalOutstanding(loan.getCurrency());

        loan.applyPartialWriteOff(partialWriteOffTransaction, existingTransactionIds, existingReversedTransactionIds);
        this.loanTransactionRepository.saveAndFlush(partialWriteOffTransaction);

        saveLoanWithDataIntegrityViolationChecks(loan);

        // Capture loan balance after write-off
        final Money loanBalanceAfter = loan.getLoanSummary().getTotalOutstanding(loan.getCurrency());

        // Verify loan status remains active after partial write-off
        if (loan.status().compareTo(LoanStatus.ACTIVE) != 0 && loan.status().compareTo(LoanStatus.OVERPAID) != 0) {
            throw new GeneralPlatformDomainRuleException("error.loan.status.changed.after.partial.writeoff",
                    "Loan status changed unexpectedly after partial write-off. Loan must remain active or overpaid.");
        }

        // Additional safeguard: ensure partial write-off doesn't trigger loan closure logic
        // Even if individual components reach zero, the loan should remain ACTIVE
        if (loan.status().compareTo(LoanStatus.CLOSED_OBLIGATIONS_MET) == 0 || loan.status().compareTo(LoanStatus.CLOSED_WRITTEN_OFF) == 0
                || loan.status().compareTo(LoanStatus.CLOSED_RESCHEDULE_OUTSTANDING_AMOUNT) == 0) {
            throw new GeneralPlatformDomainRuleException("error.loan.status.cannot.be.closed",
                    "Partial write-off cannot close the loan. Loan must remain active.");
        }

        // Create audit record
        final PartialWriteOffAudit audit = PartialWriteOffAudit.create(loan, partialWriteOffTransaction, writeOffDate, principalPortion,
                interestPortion, feeChargesPortion, penaltyChargesPortion, totalWriteOffAmount, loanBalanceBefore.getAmount(),
                loanBalanceAfter.getAmount(), reason, currentUser, loan.getOffice(), command.stringValueOfParameterNamed("note"),
                txnExternalId);

        this.partialWriteOffAuditRepository.save(audit);

        // Save note with reason
        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanTransactionNote(loan, partialWriteOffTransaction, noteText);
            this.noteRepository.save(note);
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        loanAccountDomainService.recalculateAccruals(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanWrittenOffPostBusinessEvent(partialWriteOffTransaction));

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(partialWriteOffTransaction.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult closeLoan(final Long loanId, final JsonCommand command) {

        AppUser currentUser = getAppUserIfPresent();

        this.loanEventApiJsonValidator.validateTransactionWithNoAmount(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanCloseBusinessEvent(loan));

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        updateLoanCounters(loan, loan.getDisbursementDate());

        LocalDate recalculateFrom = null;
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            recalculateFrom = command.localDateValueOfParameterNamed("transactionDate");
        }

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
        ChangedTransactionDetail changedTransactionDetail = loan.close(command, defaultLoanLifecycleStateMachine(), changes,
                existingTransactionIds, existingReversedTransactionIds, scheduleGeneratorDTO);
        final LoanTransaction possibleClosingTransaction = changedTransactionDetail.getNewTransactionMappings().remove(0L);
        if (possibleClosingTransaction != null) {
            this.loanTransactionRepository.saveAndFlush(possibleClosingTransaction);
        }
        for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
            this.loanTransactionRepository.save(mapEntry.getValue());
            this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
        }
        recordReplay(loan, changedTransactionDetail, "loan closure");
        saveLoanWithDataIntegrityViolationChecks(loan);

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanNote(loan, noteText);
            this.noteRepository.save(note);
        }

        if (possibleClosingTransaction != null) {
            postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        }
        loanAccountDomainService.recalculateAccruals(loan);

        businessEventNotifierService.notifyPostBusinessEvent(new LoanCloseBusinessEvent(loan));

        // Update loan transaction on repayment.
        if (AccountType.fromInt(loan.getLoanType()).isIndividualAccount()) {
            Set<LoanCollateralManagement> loanCollateralManagements = loan.getLoanCollateralManagements();
            for (LoanCollateralManagement loanCollateralManagement : loanCollateralManagements) {
                ClientCollateralManagement clientCollateralManagement = loanCollateralManagement.getClientCollateralManagement();

                if (loan.status().isClosed()) {
                    loanCollateralManagement.setIsReleased(true);
                    BigDecimal quantity = loanCollateralManagement.getQuantity();
                    clientCollateralManagement.updateQuantity(clientCollateralManagement.getQuantity().add(quantity));
                    loanCollateralManagement.setClientCollateralManagement(clientCollateralManagement);
                }
            }
            this.loanAccountDomainService.updateLoanCollateralTransaction(loanCollateralManagements);
        }

        // disable all active standing instructions linked to the loan
        this.loanAccountDomainService.disableStandingInstructionsLinkedToClosedLoan(loan);

        CommandProcessingResult result = null;
        if (possibleClosingTransaction != null) {

            result = new CommandProcessingResultBuilder().withCommandId(command.commandId())
                    .withEntityId(possibleClosingTransaction.getId()).withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId())
                    .withGroupId(loan.getGroupId()).withLoanId(loanId).with(changes).build();
        } else {
            result = new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loanId)
                    .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                    .with(changes).build();
        }

        return result;
    }

    @Transactional
    @Override
    public CommandProcessingResult closeAsRescheduled(final Long loanId, final JsonCommand command) {

        this.loanEventApiJsonValidator.validateTransactionWithNoAmount(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        removeLoanCycle(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanCloseAsRescheduleBusinessEvent(loan));

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());

        loan.closeAsMarkedForReschedule(command, defaultLoanLifecycleStateMachine(), changes);

        saveLoanWithDataIntegrityViolationChecks(loan);
        rebuildAndSyncDailyLateFeesForLoan(loanId, command.localDateValueOfParameterNamed("transactionDate"),
                DateUtils.getBusinessLocalDate());

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanNote(loan, noteText);
            this.noteRepository.save(note);
        }
        businessEventNotifierService.notifyPostBusinessEvent(new LoanCloseAsRescheduleBusinessEvent(loan));

        // disable all active standing instructions linked to the loan
        this.loanAccountDomainService.disableStandingInstructionsLinkedToClosedLoan(loan);

        // Update loan transaction on repayment.
        if (AccountType.fromInt(loan.getLoanType()).isIndividualAccount()) {
            Set<LoanCollateralManagement> loanCollateralManagements = loan.getLoanCollateralManagements();
            for (LoanCollateralManagement loanCollateralManagement : loanCollateralManagements) {
                ClientCollateralManagement clientCollateralManagement = loanCollateralManagement.getClientCollateralManagement();

                if (loan.status().isClosed()) {
                    loanCollateralManagement.setIsReleased(true);
                    BigDecimal quantity = loanCollateralManagement.getQuantity();
                    clientCollateralManagement.updateQuantity(clientCollateralManagement.getQuantity().add(quantity));
                    loanCollateralManagement.setClientCollateralManagement(clientCollateralManagement);
                }
            }
            this.loanAccountDomainService.updateLoanCollateralTransaction(loanCollateralManagements);
        }

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    private void validateAddingNewChargeAllowed(List<LoanDisbursementDetails> loanDisburseDetails) {
        boolean pendingDisbursementAvailable = false;
        for (LoanDisbursementDetails disbursementDetail : loanDisburseDetails) {
            if (disbursementDetail.actualDisbursementDate() == null) {
                pendingDisbursementAvailable = true;
                break;
            }
        }
        if (!pendingDisbursementAvailable) {
            throw new ChargeCannotBeUpdatedException("error.msg.charge.cannot.be.updated.no.pending.disbursements.in.loan",
                    "This charge cannot be added, No disbursement is pending");
        }
    }

    @Transactional
    @Override
    public CommandProcessingResult addLoanCharge(final Long loanId, final JsonCommand command) {

        this.loanEventApiJsonValidator.validateAddLoanCharge(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);

        List<LoanDisbursementDetails> loanDisburseDetails = loan.getDisbursementDetails();
        final Long chargeDefinitionId = command.longValueOfParameterNamed("chargeId");
        final Charge chargeDefinition = this.chargeRepository.findOneWithNotFoundDetection(chargeDefinitionId);

        if (loan.isDisbursed() && chargeDefinition.isDisbursementCharge()) {
            // validates whether any pending disbursements are available to
            // apply this charge
            validateAddingNewChargeAllowed(loanDisburseDetails);
        }
        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());

        boolean isAppliedOnBackDate = false;
        LoanCharge loanCharge = null;
        LocalDate recalculateFrom = loan.fetchInterestRecalculateFromDate();
        if (chargeDefinition.isPercentageOfDisbursementAmount()) {
            LoanTrancheDisbursementCharge loanTrancheDisbursementCharge = null;
            for (LoanDisbursementDetails disbursementDetail : loanDisburseDetails) {
                if (disbursementDetail.actualDisbursementDate() == null) {
                    loanCharge = LoanCharge.createNewWithoutLoan(chargeDefinition, disbursementDetail.principal(), null, null, null,
                            disbursementDetail.expectedDisbursementDateAsLocalDate(), null, null);
                    loanTrancheDisbursementCharge = new LoanTrancheDisbursementCharge(loanCharge, disbursementDetail);
                    loanCharge.updateLoanTrancheDisbursementCharge(loanTrancheDisbursementCharge);
                    businessEventNotifierService.notifyPreBusinessEvent(new LoanAddChargeBusinessEvent(loanCharge));
                    validateAddLoanCharge(loan, chargeDefinition, loanCharge);
                    addCharge(loan, chargeDefinition, loanCharge);
                    isAppliedOnBackDate = true;
                    if (recalculateFrom.isAfter(disbursementDetail.expectedDisbursementDateAsLocalDate())) {
                        recalculateFrom = disbursementDetail.expectedDisbursementDateAsLocalDate();
                    }
                }
            }
            loan.addTrancheLoanCharge(chargeDefinition);
        } else {
            loanCharge = LoanCharge.createNewFromJson(loan, chargeDefinition, command);
            businessEventNotifierService.notifyPreBusinessEvent(new LoanAddChargeBusinessEvent(loanCharge));

            validateAddLoanCharge(loan, chargeDefinition, loanCharge);
            isAppliedOnBackDate = addCharge(loan, chargeDefinition, loanCharge);
            if (loanCharge.getDueLocalDate() == null || recalculateFrom.isAfter(loanCharge.getDueLocalDate())) {
                isAppliedOnBackDate = true;
                recalculateFrom = loanCharge.getDueLocalDate();
            }
        }

        boolean reprocessRequired = true;
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            if (isAppliedOnBackDate && loan.isFeeCompoundingEnabledForInterestRecalculation()) {

                runScheduleRecalculation(loan, recalculateFrom);
                reprocessRequired = false;
            }
            updateOriginalSchedule(loan);
        }
        if (reprocessRequired) {
            ChangedTransactionDetail changedTransactionDetail = loan.reprocessTransactions();
            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    // update loan with references to the newly created
                    // transactions
                    loan.addLoanTransaction(mapEntry.getValue());
                    this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
                recordReplay(loan, changedTransactionDetail, "add loan charge");
            }
            saveLoanWithDataIntegrityViolationChecks(loan);
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);

        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled() && isAppliedOnBackDate
                && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
            this.loanAccountDomainService.recalculateAccruals(loan);
        }
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAddChargeBusinessEvent(loanCharge));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loanCharge.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .build();
    }

    private void validateAddLoanCharge(final Loan loan, final Charge chargeDefinition, final LoanCharge loanCharge) {
        if (chargeDefinition.isPenalty()) {
            this.loanDailyLateFeeService.validatePenaltyChargeAgainstCap(loan, loanCharge.amount());
        }
        if (chargeDefinition.isOverdueInstallment()) {
            final String defaultUserMessage = "Installment charge cannot be added to the loan.";
            throw new LoanChargeCannotBeAddedException("loanCharge", "overdue.charge", defaultUserMessage, null,
                    chargeDefinition.getName());
        } else if (loanCharge.getDueLocalDate() != null
                && loanCharge.getDueLocalDate().isBefore(loan.getLastUserTransactionForChargeCalc())) {
            final String defaultUserMessage = "charge with date before last transaction date can not be added to loan.";
            throw new LoanChargeCannotBeAddedException("loanCharge", "date.is.before.last.transaction.date", defaultUserMessage, null,
                    chargeDefinition.getName());
        } else if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {

            if (loanCharge.isInstalmentFee() && loan.status().isActive()) {
                final String defaultUserMessage = "installment charge addition not allowed after disbursement";
                throw new LoanChargeCannotBeAddedException("loanCharge", "installment.charge", defaultUserMessage, null,
                        chargeDefinition.getName());
            }
            final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
            final Set<LoanCharge> loanCharges = new HashSet<>(1);
            loanCharges.add(loanCharge);
            this.loanApplicationCommandFromApiJsonHelper.validateLoanCharges(loanCharges, dataValidationErrors);
            if (!dataValidationErrors.isEmpty()) {
                throw new PlatformApiDataValidationException(dataValidationErrors);
            }
        }

    }

    public void runScheduleRecalculation(final Loan loan, final LocalDate recalculateFrom) {
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            ScheduleGeneratorDTO generatorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
            ChangedTransactionDetail changedTransactionDetail = loan
                    .handleRegenerateRepaymentScheduleWithInterestRecalculation(generatorDTO);
            saveLoanWithDataIntegrityViolationChecks(loan);
            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    // update loan with references to the newly created
                    // transactions
                    loan.addLoanTransaction(mapEntry.getValue());
                    this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
                recordReplay(loan, changedTransactionDetail, "schedule recalculation");
            }

        }
    }

    public void updateOriginalSchedule(Loan loan) {
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            final LocalDate recalculateFrom = null;
            ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
            createLoanScheduleArchive(loan, scheduleGeneratorDTO);
        }

    }

    private boolean addCharge(final Loan loan, final Charge chargeDefinition, final LoanCharge loanCharge) {

        AppUser currentUser = getAppUserIfPresent();
        if (!loan.hasCurrencyCodeOf(chargeDefinition.getCurrencyCode())) {
            final String errorMessage = "Charge and Loan must have the same currency.";
            throw new InvalidCurrencyException("loanCharge", "attach.to.loan", errorMessage);
        }

        if (loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()) {
            final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService
                    .retriveLoanLinkedAssociation(loan.getId());
            if (portfolioAccountData == null) {
                final String errorMessage = loanCharge.name() + "Charge  requires linked savings account for payment";
                throw new LinkedAccountRequiredException("loanCharge.add", errorMessage, loanCharge.name());
            }
        }

        loan.addLoanCharge(loanCharge);

        this.loanChargeRepository.saveAndFlush(loanCharge);

        /**
         * we want to apply charge transactions only for those loans charges that are applied when a loan is active and
         * the loan product uses Upfront Accruals Bug fixed under https://fiterio.atlassian.net/browse/OXY-219
         **/
        if (loan.status().isActive() && loan.isUpfrontAccrualAccountingEnabledOnLoanProduct()) {
            final LoanTransaction applyLoanChargeTransaction = loan.handleChargeAppliedTransaction(loanCharge, null);
            this.loanTransactionRepository.saveAndFlush(applyLoanChargeTransaction);
        }
        boolean isAppliedOnBackDate = false;
        if (loanCharge.getDueLocalDate() == null || DateUtils.getBusinessLocalDate().isAfter(loanCharge.getDueLocalDate())) {
            isAppliedOnBackDate = true;
        }
        return isAppliedOnBackDate;
    }

    @Transactional
    @Override
    public CommandProcessingResult updateLoanCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {

        this.loanEventApiJsonValidator.validateUpdateOfLoanCharge(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be edited only when the loan associated with them are
        // yet to be approved (are in submitted and pending status)
        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new LoanChargeCannotBeUpdatedException(LoanChargeCannotBeUpdatedReason.LOAN_NOT_IN_SUBMITTED_AND_PENDING_APPROVAL_STAGE,
                    loanCharge.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanUpdateChargeBusinessEvent(loanCharge));

        final Map<String, Object> changes = loan.updateLoanCharge(loanCharge, command);

        saveLoanWithDataIntegrityViolationChecks(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanUpdateChargeBusinessEvent(loanCharge));
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult undoWaiveLoanCharge(final JsonCommand command) {

        LoanTransaction loanTransaction = this.loanTransactionRepository.findById(command.entityId())
                .orElseThrow(() -> new LoanTransactionNotFoundException(command.entityId()));

        if (!loanTransaction.getTypeOf().getCode().equals(LoanTransactionType.WAIVE_CHARGES.getCode())) {
            throw new InvalidLoanTransactionTypeException("Undo Waive Charge", "Waive an Installment Charge First",
                    "Transaction is not a waive charge type.");
        }

        Set<LoanChargePaidBy> loanChargePaidBySet = loanTransaction.getLoanChargesPaid();
        Integer installmentNumber = null;
        Long loanChargeId = null;
        final Long loanId = loanTransaction.getLoan().getId();

        for (LoanChargePaidBy loanChargePaidBy : loanChargePaidBySet) {
            installmentNumber = loanChargePaidBy.getInstallmentNumber();
            loanChargeId = loanChargePaidBy.getLoanCharge().getId();
            break;
        }

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.status().isActive()) {
            throw new LoanChargeWaiveCannotBeReversedException(LoanChargeWaiveCannotUndoReason.LOAN_INACTIVE, loanCharge.getId());
        }

        // Validate loan charge is not already paid
        if (loanCharge.isPaid()) {
            throw new LoanChargeWaiveCannotBeReversedException(LoanChargeWaiveCannotUndoReason.ALREADY_PAID, loanCharge.getId());
        }

        final Map<String, Object> changes = new LinkedHashMap<>(3);

        businessEventNotifierService.notifyPreBusinessEvent(new LoanWaiveChargeUndoBusinessEvent(loanCharge));

        if (loanCharge.isInstalmentFee()) {
            LoanInstallmentCharge chargePerInstallment = null;

            // final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
            if (installmentNumber != null) {

                // Get installment charge.
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);

                if (!loanTransaction.isNotReversed()) {
                    throw new LoanChargeWaiveCannotBeReversedException(LoanChargeWaiveCannotUndoReason.ALREADY_REVERSED,
                            loanTransaction.getId());
                }

                // Reverse waived transaction
                loanTransaction.setReversed();

                // Get installment amount waived.
                BigDecimal amountWaived = chargePerInstallment.getAmountWaived(loan.getCurrency()).getAmount();

                // Set manually adjusted value to `1`
                loanTransaction.setManuallyAdjustedOrReversed();

                // Save updated data
                this.loanTransactionRepository.saveAndFlush(loanTransaction);

                // Get installment outstanding amount
                BigDecimal amountOutstandingPerInstallment = chargePerInstallment.getAmountOutstanding();

                // Check whether the installment charge is not waived. If so throw new error
                if (!chargePerInstallment.isWaived() || amountWaived == null) {
                    throw new LoanChargeWaiveCannotBeReversedException(LoanChargeWaiveCannotUndoReason.NOT_WAIVED, loanChargeId);
                }

                // Get loan charge total amount waived
                BigDecimal totalAmountWaved = loanCharge.getAmountWaived(loan.getCurrency()).getAmount();

                // Get loan charge outstanding amount
                BigDecimal amountOutstanding = loanCharge.getAmountOutstanding(loan.getCurrency()).getAmount();

                // Add the amount waived to outstanding amount
                loanCharge.resetOutstandingAmount(amountOutstanding.add(amountWaived));

                // Subtract the amount waived from the existing amount waived.
                loanCharge.setAmountWaived(totalAmountWaved.subtract(amountWaived));

                // Add the amount waived to the outstanding amount of the installment
                chargePerInstallment.resetOutstandingAmount(amountOutstandingPerInstallment.add(amountWaived));

                // Set the amount waived value to ZERO
                chargePerInstallment.resetAmountWaived(BigDecimal.ZERO);

                // Reset waived flag
                chargePerInstallment.undoWaiveFlag();

                // Get the fee charges waived amount per installment
                BigDecimal feeChargesWaivedAmount = chargePerInstallment.getInstallment().getFeeChargesWaived(loan.getCurrency())
                        .getAmount();

                // Subtract the amount waived from the existing fee charges waived amount.
                chargePerInstallment.getInstallment().setFeeChargesWaived(feeChargesWaivedAmount.subtract(amountWaived));

                // Set the last modification date.
                chargePerInstallment.getInstallment().setLastModifiedDate(DateUtils.getLocalDateTimeOfSystem());

                // Update loan charge.
                loanCharge.setInstallmentLoanCharge(chargePerInstallment, chargePerInstallment.getInstallment().getInstallmentNumber());

                if (loanCharge.getAmount(loan.getCurrency()).compareTo(loanCharge.getAmountOutstanding(loan.getCurrency())) == 0
                        && loanCharge.isWaived()) {
                    loanCharge.undoWaived();
                }

                this.loanChargeRepository.saveAndFlush(loanCharge);

                loan.updateLoanSummaryForUndoWaiveCharge(amountWaived);

                changes.put("amount", amountWaived);

            } else {
                throw new InstallmentNotFoundException(command.entityId());
            }
        }

        saveLoanWithDataIntegrityViolationChecks(loan);

        businessEventNotifierService.notifyPostBusinessEvent(new LoanWaiveChargeUndoBusinessEvent(loanCharge));

        LoanTransaction loanTransactionData = this.loanTransactionRepository.getReferenceById(command.entityId());
        changes.put("principalPortion", loanTransactionData.getPrincipalPortion());
        changes.put("interestPortion", loanTransactionData.getInterestPortion(loan.getCurrency()));
        changes.put("feeChargesPortion", loanTransactionData.getFeeChargesPortion(loan.getCurrency()));
        changes.put("penaltyChargesPortion", loanTransactionData.getPenaltyChargesPortion(loan.getCurrency()));
        changes.put("outstandingLoanBalance", loanTransactionData.getOutstandingLoanBalance());
        changes.put("id", loanTransactionData.getId());
        changes.put("date", loanTransactionData.getTransactionDate());

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withLoanId(loanId) //
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult waiveLoanCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {

        AppUser currentUser = getAppUserIfPresent();

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        this.loanEventApiJsonValidator.validateInstallmentChargeTransaction(command.json());
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.status().isActive()) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedReason.LOAN_INACTIVE, loanCharge.getId());
        }

        final boolean residualPenaltyWaiver = isResidualPenaltyWaiver(loanCharge, loan.getCurrency());
        final Money previousAmountWaived = loanCharge.getAmountWaived(loan.getCurrency());
        final Money previousAmountOutstanding = loanCharge.getAmountOutstanding(loan.getCurrency());
        // validate loan charge is not already paid or waived
        if (loanCharge.isWaived() && !residualPenaltyWaiver) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedReason.ALREADY_WAIVED, loanCharge.getId());
        } else if (loanCharge.isPaid()) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedReason.ALREADY_PAID, loanCharge.getId());
        }
        if (residualPenaltyWaiver) {
            validateResidualPenaltyWaiver(command, previousAmountOutstanding);
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanWaiveChargeBusinessEvent(loanCharge));
        Integer loanInstallmentNumber = null;
        if (loanCharge.isInstalmentFee()) {
            LoanInstallmentCharge chargePerInstallment = null;
            if (!StringUtils.isBlank(command.json())) {
                final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
                final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
                if (dueDate != null) {
                    chargePerInstallment = loanCharge.getInstallmentLoanCharge(dueDate);
                } else if (installmentNumber != null) {
                    chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);
                }
            }
            if (chargePerInstallment == null) {
                chargePerInstallment = loanCharge.getUnpaidInstallmentLoanCharge();
            }
            if (chargePerInstallment.isWaived()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_WAIVED, loanCharge.getId());
            } else if (chargePerInstallment.isPaid()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_PAID, loanCharge.getId());
            }
            loanInstallmentNumber = chargePerInstallment.getRepaymentInstallment().getInstallmentNumber();
        }

        final Map<String, Object> changes = new LinkedHashMap<>(3);

        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        LocalDate recalculateFrom = null;
        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        Money accruedCharge = Money.zero(loan.getCurrency());
        if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            Collection<LoanChargePaidByData> chargePaidByDatas = this.loanChargeReadPlatformService
                    .retriveLoanChargesPaidBy(loanCharge.getId(), LoanTransactionType.ACCRUAL, loanInstallmentNumber);
            for (LoanChargePaidByData chargePaidByData : chargePaidByDatas) {
                accruedCharge = accruedCharge.plus(chargePaidByData.getAmount());
            }
        }
        deleteLoanRepaymentRemindersAssociatedToThisLoanAccount(loan);

        final HistoricalPenaltyWaiverResult waiverResult = loan.waiveLoanCharge(loanCharge, defaultLoanLifecycleStateMachine(), changes,
                existingTransactionIds, existingReversedTransactionIds, loanInstallmentNumber, scheduleGeneratorDTO, accruedCharge);
        final LoanTransaction waiveTransaction = waiverResult.getWaiveTransaction();

        this.loanTransactionRepository.saveAndFlush(waiveTransaction);
        final ChangedTransactionDetail changedTransactionDetail = waiverResult.getChangedTransactionDetail();
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.saveAndFlush(mapEntry.getValue());
                loan.addLoanTransaction(mapEntry.getValue());
            }
            recordReplay(loan, changedTransactionDetail, "waive loan charge");
        }
        if (residualPenaltyWaiver) {
            changes.put("residualPenaltyWaiver", true);
            changes.put("previousAmountWaived", previousAmountWaived.getAmount());
            changes.put("previousAmountOutstanding", previousAmountOutstanding.getAmount());
            changes.put("newAmountWaived", loanCharge.getAmountWaived(loan.getCurrency()).getAmount());
            changes.put("newAmountOutstanding", loanCharge.getAmountOutstanding(loan.getCurrency()).getAmount());
            final String reason = residualPenaltyWaiverReason(command);
            changes.put(LoanApiConstants.reasonParamName, reason);
            final Note note = Note.loanTransactionNote(loan, waiveTransaction, reason);
            this.noteRepository.save(note);
        }
        saveLoanWithDataIntegrityViolationChecks(loan);

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);

        businessEventNotifierService.notifyPostBusinessEvent(new LoanWaiveChargeBusinessEvent(loanCharge));

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    private boolean isResidualPenaltyWaiver(final LoanCharge loanCharge, final MonetaryCurrency currency) {
        return loanCharge.isPenaltyCharge() && loanCharge.isWaived() && loanCharge.getAmountOutstanding(currency).isGreaterThanZero();
    }

    private void validateResidualPenaltyWaiver(final JsonCommand command, final Money amountOutstanding) {
        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();

        if (!command.parameterExists(LoanApiConstants.expectedResidualAmountParamName)) {
            dataValidationErrors.add(ApiParameterError.parameterError("validation.msg.loan.charge.waive.expectedResidualAmount.required",
                    "Expected residual amount is mandatory when waiving a residual penalty balance.",
                    LoanApiConstants.expectedResidualAmountParamName));
        } else {
            final BigDecimal expectedResidualAmount = command
                    .bigDecimalValueOfParameterNamed(LoanApiConstants.expectedResidualAmountParamName);
            if (Money.of(amountOutstanding.getCurrency(), expectedResidualAmount).isNotEqualTo(amountOutstanding)) {
                dataValidationErrors.add(
                        ApiParameterError.parameterError("validation.msg.loan.charge.waive.expectedResidualAmount.not.equal.to.outstanding",
                                "Expected residual amount does not match the current outstanding penalty balance.",
                                LoanApiConstants.expectedResidualAmountParamName, expectedResidualAmount, amountOutstanding.getAmount()));
            }
        }

        final String reason = residualPenaltyWaiverReason(command);
        if (StringUtils.isBlank(reason)) {
            dataValidationErrors.add(ApiParameterError.parameterError("validation.msg.loan.charge.waive.reason.required",
                    "Reason is mandatory when waiving a residual penalty balance.", LoanApiConstants.reasonParamName));
        }

        if (!dataValidationErrors.isEmpty()) {
            throw new PlatformApiDataValidationException(dataValidationErrors);
        }
    }

    private String residualPenaltyWaiverReason(final JsonCommand command) {
        if (command.parameterExists(LoanApiConstants.reasonParamName)) {
            return command.stringValueOfParameterNamed(LoanApiConstants.reasonParamName);
        }
        return command.stringValueOfParameterNamed(LoanApiConstants.noteParamName);
    }

    @Transactional
    @Override
    public CommandProcessingResult deleteLoanCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be deleted only when the loan associated with them are
        // yet to be approved (are in submitted and pending status)
        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new LoanChargeCannotBeDeletedException(LoanChargeCannotBeDeletedReason.LOAN_NOT_IN_SUBMITTED_AND_PENDING_APPROVAL_STAGE,
                    loanCharge.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanDeleteChargeBusinessEvent(loanCharge));

        loan.removeLoanCharge(loanCharge);
        saveLoanWithDataIntegrityViolationChecks(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanDeleteChargeBusinessEvent(loanCharge));
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .build();
    }

    @Override
    @Transactional
    public CommandProcessingResult payLoanCharge(final Long loanId, Long loanChargeId, final JsonCommand command,
            final boolean isChargeIdIncludedInJson) {

        this.loanEventApiJsonValidator.validateChargePaymentTransaction(command.json(), isChargeIdIncludedInJson);
        if (isChargeIdIncludedInJson) {
            loanChargeId = command.longValueOfParameterNamed("chargeId");
        }
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.status().isActive()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.LOAN_INACTIVE, loanCharge.getId());
        }

        // validate loan charge is not already paid or waived
        if (loanCharge.isWaived()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_WAIVED, loanCharge.getId());
        } else if (loanCharge.isPaid()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_PAID, loanCharge.getId());
        }

        if (!loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.CHARGE_NOT_ACCOUNT_TRANSFER, loanCharge.getId());
        }

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");

        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        Integer loanInstallmentNumber = null;
        BigDecimal amount = loanCharge.amountOutstanding();
        if (loanCharge.isInstalmentFee()) {
            LoanInstallmentCharge chargePerInstallment = null;
            final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
            final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
            if (dueDate != null) {
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(dueDate);
            } else if (installmentNumber != null) {
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);
            }
            if (chargePerInstallment == null) {
                chargePerInstallment = loanCharge.getUnpaidInstallmentLoanCharge();
            }
            if (chargePerInstallment.isWaived()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_WAIVED, loanCharge.getId());
            } else if (chargePerInstallment.isPaid()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_PAID, loanCharge.getId());
            }
            loanInstallmentNumber = chargePerInstallment.getRepaymentInstallment().getInstallmentNumber();
            amount = chargePerInstallment.getAmountOutstanding();
        }

        final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService.retriveLoanLinkedAssociation(loanId);
        if (portfolioAccountData == null) {
            final String errorMessage = "Charge with id:" + loanChargeId + " requires linked savings account for payment";
            throw new LinkedAccountRequiredException("loanCharge.pay", errorMessage, loanChargeId);
        }
        final SavingsAccount fromSavingsAccount = null;
        final boolean isRegularTransaction = true;
        final boolean isExceptionForBalanceCheck = false;
        final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(transactionDate, amount, PortfolioAccountType.SAVINGS,
                PortfolioAccountType.LOAN, portfolioAccountData.accountId(), loanId, "Loan Charge Payment", locale, fmt, null, null,
                LoanTransactionType.CHARGE_PAYMENT.getValue(), loanChargeId, loanInstallmentNumber,
                AccountTransferType.CHARGE_PAYMENT.getValue(), null, null, null, null, null, fromSavingsAccount, isRegularTransaction,
                isExceptionForBalanceCheck);
        this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .withSavingsId(portfolioAccountData.accountId()).build();
    }

    public void disburseLoanToLoan(final Loan loan, final JsonCommand command, final BigDecimal amount) {

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");

        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        final PaymentDetail topUpPaymentDetail = topUpPaymentDetail(loan);
        final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(transactionDate, amount, PortfolioAccountType.LOAN,
                PortfolioAccountType.LOAN, loan.getId(), loan.getTopupLoanDetails().getLoanIdToClose(), "Loan Topup", locale, fmt,
                topUpPaymentDetail, LoanTransactionType.DISBURSEMENT.getValue(), LoanTransactionType.REPAYMENT.getValue(), txnExternalId,
                loan, null);
        AccountTransferDetails accountTransferDetails = this.accountTransfersWritePlatformService.repayLoanWithTopup(accountTransferDTO);
        loan.getTopupLoanDetails().setAccountTransferDetails(accountTransferDetails.getId());
        loan.getTopupLoanDetails().setTopupAmount(amount);
    }

    private PaymentDetail topUpPaymentDetail(final Loan loan) {
        final Optional<PaymentType> topUpPayment = this.paymentTypeRepositoryWrapper
                .findByName(PaymentDetailConstants.topUpPaymentTypeName);
        if (topUpPayment.isEmpty()) {
            log.warn("Payment type '{}' is missing, so the top-up closure of loan {} is posted without a payment type",
                    PaymentDetailConstants.topUpPaymentTypeName, loan.getTopupLoanDetails().getLoanIdToClose());
            return null;
        }
        final PaymentDetail paymentDetail = PaymentDetail.instance(topUpPayment.get(), null, null, null, loan.getAccountNumber(), null,
                null);
        this.paymentDetailWritePlatformService.persistPaymentDetail(paymentDetail);
        return paymentDetail;
    }

    public void disburseLoanToSavings(final Loan loan, final JsonCommand command, final Money amount, final PaymentDetail paymentDetail) {

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        final String txnExternalId = command.stringValueOfParameterNamedAllowingNull("externalId");

        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService
                .retriveLoanLinkedAssociation(loan.getId());
        if (portfolioAccountData == null) {
            final String errorMessage = "Disburse Loan with id:" + loan.getId() + " requires linked savings account for payment";
            throw new LinkedAccountRequiredException("loan.disburse.to.savings", errorMessage, loan.getId());
        }
        final SavingsAccount fromSavingsAccount = null;
        final boolean isExceptionForBalanceCheck = false;
        final boolean isRegularTransaction = true;
        final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(transactionDate, amount.getAmount(), PortfolioAccountType.LOAN,
                PortfolioAccountType.SAVINGS, loan.getId(), portfolioAccountData.accountId(), "Loan Disbursement", locale, fmt,
                paymentDetail, LoanTransactionType.DISBURSEMENT.getValue(), null, null, null,
                AccountTransferType.ACCOUNT_TRANSFER.getValue(), null, null, txnExternalId, loan, null, fromSavingsAccount,
                isRegularTransaction, isExceptionForBalanceCheck);
        this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);

        // for BNPL loan - transfer to vendor savings account as per bnpl configuration if there are any
        if (loan.getBnplLoan() != null && loan.getBnplLoan()) {
            // get the vendor savings account
            final PortfolioAccountData vendorPortfolioAccountData = this.accountAssociationsReadPlatformService
                    .retriveLoanLinkedVendorAssociation(loan.getId());
            if (vendorPortfolioAccountData == null) {
                final String errorMessage = "Disburse BNPL Loan with id:" + loan.getId()
                        + " requires linked vendor savings account for payment";
                throw new LinkedAccountRequiredException("loan.disburse.to.vendorSavings", errorMessage, loan.getId());
            }

            // get amount to transfer as per bnpl config
            Money bnplVendorAmount = Money.zero(amount.getCurrency());
            final RoundingMode roundingMode = MoneyHelper.getRoundingMode();
            final MathContext mc = new MathContext(8, roundingMode);
            if (Boolean.TRUE.equals(loan.getRequiresEquityContribution())) {
                BigDecimal equityContributionLoanPercentage = loan.getEquityContributionLoanPercentage();
                if (equityContributionLoanPercentage.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal hundredPercentage = new BigDecimal(100);
                    BigDecimal disbursedPercentage = hundredPercentage.subtract(equityContributionLoanPercentage);
                    BigDecimal originalDisbursedAmount = amount.getAmount().multiply(hundredPercentage, mc).divide(disbursedPercentage, mc);
                    bnplVendorAmount = Money.of(loan.getCurrency(), originalDisbursedAmount);
                } else {
                    final String errorMessage = "Disburse BNPL Loan with id:" + loan.getId()
                            + " requires percentage of loan which needs to be transfer to vendor if the loan RequiresEquityContribution has true";
                    throw new LinkedAccountRequiredException("loan.disburse.to.vendorSavings", errorMessage, loan.getId());
                }
            } else {
                // if equity contribution is false, it means full disbursal amount transfer to vendor
                bnplVendorAmount = amount;
            }

            // deduct charge from vendor amount
            BigDecimal pendingDisbursalCharges = BigDecimal.ZERO;
            final Set<LoanCharge> loanCharges = loan.charges();
            for (final LoanCharge loanCharge : loanCharges) {
                if ((loanCharge.isDueAtDisbursement() || loanCharge.isDisburseToSavings()) && loanCharge.isChargePending()) {
                    pendingDisbursalCharges = pendingDisbursalCharges.add(loanCharge.amountOutstanding(), mc);
                }
            }
            Money pendingDisbursalChargeMoney = Money.of(loan.getCurrency(), pendingDisbursalCharges);
            bnplVendorAmount = bnplVendorAmount.minus(pendingDisbursalChargeMoney);

            final AccountTransferDTO vendorAccountTransferDTO = new AccountTransferDTO(transactionDate, bnplVendorAmount.getAmount(),
                    PortfolioAccountType.SAVINGS, PortfolioAccountType.SAVINGS, portfolioAccountData.accountId(),
                    vendorPortfolioAccountData.accountId(), "BNPL Loan amount transfer to vendor", locale, fmt, paymentDetail,
                    LoanTransactionType.BNPL_VENDOR_TRANSFER.getValue(), null, null, null, AccountTransferType.ACCOUNT_TRANSFER.getValue(),
                    null, null, txnExternalId, loan, null, null, isRegularTransaction, isExceptionForBalanceCheck);
            this.accountTransfersWritePlatformService.transferFunds(vendorAccountTransferDTO);
        }
    }

    @Override
    @CronTarget(jobName = JobName.TRANSFER_FEE_CHARGE_FOR_LOANS)
    public void transferFeeCharges() throws JobExecutionException {
        final Collection<LoanChargeData> chargeDatas = this.loanChargeReadPlatformService
                .retrieveLoanChargesForFeePayment(ChargePaymentMode.ACCOUNT_TRANSFER.getValue(), LoanStatus.ACTIVE.getValue());
        final boolean isRegularTransaction = true;
        List<Throwable> errors = new ArrayList<>();
        if (chargeDatas != null) {
            for (final LoanChargeData chargeData : chargeDatas) {
                if (chargeData.isInstallmentFee()) {
                    final Collection<LoanInstallmentChargeData> chargePerInstallments = this.loanChargeReadPlatformService
                            .retrieveInstallmentLoanCharges(chargeData.getId(), true);
                    PortfolioAccountData portfolioAccountData = null;
                    for (final LoanInstallmentChargeData installmentChargeData : chargePerInstallments) {
                        if (!installmentChargeData.getDueDate().isAfter(DateUtils.getBusinessLocalDate())) {
                            if (portfolioAccountData == null) {
                                portfolioAccountData = this.accountAssociationsReadPlatformService
                                        .retriveLoanLinkedAssociation(chargeData.getLoanId());
                            }
                            final SavingsAccount fromSavingsAccount = null;
                            final boolean isExceptionForBalanceCheck = false;
                            final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(DateUtils.getBusinessLocalDate(),
                                    installmentChargeData.getAmountOutstanding(), PortfolioAccountType.SAVINGS, PortfolioAccountType.LOAN,
                                    portfolioAccountData.accountId(), chargeData.getLoanId(), "Loan Charge Payment", null, null, null, null,
                                    LoanTransactionType.CHARGE_PAYMENT.getValue(), chargeData.getId(),
                                    installmentChargeData.getInstallmentNumber(), AccountTransferType.CHARGE_PAYMENT.getValue(), null, null,
                                    null, null, null, fromSavingsAccount, isRegularTransaction, isExceptionForBalanceCheck);
                            transferFeeCharge(accountTransferDTO, errors);
                        }
                    }
                } else if (chargeData.getDueDate() != null && !chargeData.getDueDate().isAfter(DateUtils.getBusinessLocalDate())) {
                    final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService
                            .retriveLoanLinkedAssociation(chargeData.getLoanId());
                    final SavingsAccount fromSavingsAccount = null;
                    final boolean isExceptionForBalanceCheck = false;
                    final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(DateUtils.getBusinessLocalDate(),
                            chargeData.getAmountOutstanding(), PortfolioAccountType.SAVINGS, PortfolioAccountType.LOAN,
                            portfolioAccountData.accountId(), chargeData.getLoanId(), "Loan Charge Payment", null, null, null, null,
                            LoanTransactionType.CHARGE_PAYMENT.getValue(), chargeData.getId(), null,
                            AccountTransferType.CHARGE_PAYMENT.getValue(), null, null, null, null, null, fromSavingsAccount,
                            isRegularTransaction, isExceptionForBalanceCheck);
                    transferFeeCharge(accountTransferDTO, errors);
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    private void transferFeeCharge(final AccountTransferDTO accountTransferDTO, List<Throwable> errors) {
        try {
            this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);
        } catch (RuntimeException e) {
            log.error("Exception while paying charge {} for loan id {}", accountTransferDTO.getChargeId(),
                    accountTransferDTO.getToAccountId(), e);
            errors.add(e);
        }
    }

    private LoanCharge retrieveLoanChargeBy(final Long loanId, final Long loanChargeId) {
        final LoanCharge loanCharge = this.loanChargeRepository.findById(loanChargeId)
                .orElseThrow(() -> new LoanChargeNotFoundException(loanChargeId));

        if (loanCharge.hasNotLoanIdentifiedBy(loanId)) {
            throw new LoanChargeNotFoundException(loanChargeId, loanId);
        }
        return loanCharge;
    }

    @Transactional
    @Override
    public LoanTransaction initiateLoanTransfer(final Loan loan, final LocalDate transferDate) {

        this.loanAssembler.setHelpers(loan);
        checkClientOrGroupActive(loan);
        validateTransactionsForTransfer(loan, transferDate);

        businessEventNotifierService.notifyPreBusinessEvent(new LoanInitiateTransferBusinessEvent(loan));

        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());

        final LoanTransaction newTransferTransaction = LoanTransaction.initiateTransfer(loan.getOffice(), loan, transferDate);
        loan.addLoanTransaction(newTransferTransaction);
        loan.setLoanStatus(LoanStatus.TRANSFER_IN_PROGRESS.getValue());

        this.loanTransactionRepository.saveAndFlush(newTransferTransaction);
        saveLoanWithDataIntegrityViolationChecks(loan);

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanInitiateTransferBusinessEvent(loan));
        return newTransferTransaction;
    }

    @Transactional
    @Override
    public LoanTransaction acceptLoanTransfer(final Loan loan, final LocalDate transferDate, final Office acceptedInOffice,
            final Staff loanOfficer) {
        this.loanAssembler.setHelpers(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanAcceptTransferBusinessEvent(loan));
        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());

        final LoanTransaction newTransferAcceptanceTransaction = LoanTransaction.approveTransfer(acceptedInOffice, loan, transferDate);
        loan.addLoanTransaction(newTransferAcceptanceTransaction);
        if (loan.getTotalOverpaid() != null) {
            loan.setLoanStatus(LoanStatus.OVERPAID.getValue());
        } else {
            loan.setLoanStatus(LoanStatus.ACTIVE.getValue());
        }
        if (loanOfficer != null) {
            loan.reassignLoanOfficer(loanOfficer, transferDate);
        }

        this.loanTransactionRepository.saveAndFlush(newTransferAcceptanceTransaction);
        saveLoanWithDataIntegrityViolationChecks(loan);

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAcceptTransferBusinessEvent(loan));

        return newTransferAcceptanceTransaction;
    }

    @Transactional
    @Override
    public LoanTransaction withdrawLoanTransfer(final Loan loan, final LocalDate transferDate) {
        this.loanAssembler.setHelpers(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanWithdrawTransferBusinessEvent(loan));

        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());

        final LoanTransaction newTransferAcceptanceTransaction = LoanTransaction.withdrawTransfer(loan.getOffice(), loan, transferDate);
        loan.addLoanTransaction(newTransferAcceptanceTransaction);
        loan.setLoanStatus(LoanStatus.ACTIVE.getValue());

        this.loanTransactionRepository.saveAndFlush(newTransferAcceptanceTransaction);
        saveLoanWithDataIntegrityViolationChecks(loan);

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanWithdrawTransferBusinessEvent(loan));

        return newTransferAcceptanceTransaction;
    }

    @Transactional
    @Override
    public void rejectLoanTransfer(final Loan loan) {
        this.loanAssembler.setHelpers(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanRejectTransferBusinessEvent(loan));
        loan.setLoanStatus(LoanStatus.TRANSFER_ON_HOLD.getValue());
        saveLoanWithDataIntegrityViolationChecks(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanRejectTransferBusinessEvent(loan));
    }

    @Transactional
    @Override
    public CommandProcessingResult loanReassignment(final Long loanId, final JsonCommand command) {

        this.loanEventApiJsonValidator.validateUpdateOfLoanOfficer(command.json());

        final Long fromLoanOfficerId = command.longValueOfParameterNamed("fromLoanOfficerId");
        final Long toLoanOfficerId = command.longValueOfParameterNamed("toLoanOfficerId");

        final Staff fromLoanOfficer = this.loanAssembler.findLoanOfficerByIdIfProvided(fromLoanOfficerId);
        final Staff toLoanOfficer = this.loanAssembler.findLoanOfficerByIdIfProvided(toLoanOfficerId);
        final LocalDate dateOfLoanOfficerAssignment = command.localDateValueOfParameterNamed("assignmentDate");

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanReassignOfficerBusinessEvent(loan));
        if (!loan.hasLoanOfficer(fromLoanOfficer)) {
            throw new LoanOfficerAssignmentException(loanId, fromLoanOfficerId);
        }

        loan.reassignLoanOfficer(toLoanOfficer, dateOfLoanOfficerAssignment);

        saveLoanWithDataIntegrityViolationChecks(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanReassignOfficerBusinessEvent(loan));

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult bulkLoanReassignment(final JsonCommand command) {

        this.loanEventApiJsonValidator.validateForBulkLoanReassignment(command.json());

        final Long fromLoanOfficerId = command.longValueOfParameterNamed("fromLoanOfficerId");
        final Long toLoanOfficerId = command.longValueOfParameterNamed("toLoanOfficerId");
        final String[] loanIds = command.arrayValueOfParameterNamed("loans");

        final LocalDate dateOfLoanOfficerAssignment = command.localDateValueOfParameterNamed("assignmentDate");

        final Staff fromLoanOfficer = this.loanAssembler.findLoanOfficerByIdIfProvided(fromLoanOfficerId);
        final Staff toLoanOfficer = this.loanAssembler.findLoanOfficerByIdIfProvided(toLoanOfficerId);

        for (final String loanIdString : loanIds) {
            final Long loanId = Long.valueOf(loanIdString);
            final Loan loan = this.loanAssembler.assembleFrom(loanId);
            businessEventNotifierService.notifyPreBusinessEvent(new LoanReassignOfficerBusinessEvent(loan));
            checkClientOrGroupActive(loan);

            if (!loan.hasLoanOfficer(fromLoanOfficer)) {
                throw new LoanOfficerAssignmentException(loanId, fromLoanOfficerId);
            }

            loan.reassignLoanOfficer(toLoanOfficer, dateOfLoanOfficerAssignment);
            saveLoanWithDataIntegrityViolationChecks(loan);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanReassignOfficerBusinessEvent(loan));
        }
        this.loanRepositoryWrapper.flush();

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult removeLoanOfficer(final Long loanId, final JsonCommand command) {

        final LoanUpdateCommand loanUpdateCommand = this.loanUpdateCommandFromApiJsonDeserializer.commandFromApiJson(command.json());

        loanUpdateCommand.validate();

        final LocalDate dateOfLoanOfficerunAssigned = command.localDateValueOfParameterNamed("unassignedDate");

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);

        if (loan.getLoanOfficer() == null) {
            throw new LoanOfficerUnassignmentException(loanId);
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanRemoveOfficerBusinessEvent(loan));

        loan.removeLoanOfficer(dateOfLoanOfficerunAssigned);

        saveLoanWithDataIntegrityViolationChecks(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanRemoveOfficerBusinessEvent(loan));

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .build();
    }

    private LoanTransaction validateRecoveryCorrectionReference(final Loan loan, final Long originalTransactionId) {
        final LoanTransaction originalTransaction = this.loanTransactionRepository.findById(originalTransactionId)
                .orElseThrow(() -> new LoanTransactionNotFoundException(originalTransactionId));
        if (originalTransaction.isNotBelongingToLoanOf(loan)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.correction.loan.mismatch",
                    "The referenced original recovery payment does not belong to this loan.");
        }
        if (!originalTransaction.isRecoveryRepaymentType()) {
            throw new InvalidLoanTransactionTypeException("originalTransactionId",
                    "recovery.payment.correction.requires.recovery.transaction",
                    "Only recovery payment transactions can be reposted as corrections.");
        }
        if (originalTransaction.isNotReversed()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.correction.requires.reversal",
                    "The original recovery payment must be reversed before a corrected recovery can be reposted.");
        }
        if (this.loanTransactionRepository.existsActiveCorrectedRecoveryTransaction(originalTransactionId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.correction.already.exists",
                    "An active corrected recovery payment already exists for the referenced original recovery payment.");
        }
        return originalTransaction;
    }

    private LocalDate resolveCorrectionDate(final Loan loan, final LocalDate transactionDate, final LocalDate correctionDate) {
        final GLClosure latestGLClosure = this.glClosureRepository.getLatestGLClosureByBranch(loan.getOfficeId());
        if (latestGLClosure != null && !transactionDate.isAfter(latestGLClosure.getClosingDate())) {
            if (!this.configurationDomainService.isCorrectionsInClosedPeriodsAllowed()) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.transaction.closed.period.corrections.not.allowed",
                        "Corrections in closed accounting periods are not allowed.");
            }
            final LocalDate automaticCorrectionDate = latestGLClosure.getClosingDate().plusDays(1);
            if (correctionDate == null) {
                if (automaticCorrectionDate.isAfter(DateUtils.getBusinessLocalDate())) {
                    throwTransactionValidationError("error.msg.loan.transaction.correction.date.cannot.be.future",
                            "The correction date cannot be in the future.", "correctionDate", automaticCorrectionDate);
                }
                return automaticCorrectionDate;
            }
            if (!correctionDate.isAfter(latestGLClosure.getClosingDate())) {
                throwTransactionValidationError("error.msg.loan.transaction.correction.date.must.be.in.open.period",
                        "The correction date must fall after the latest accounting closure date.", "correctionDate", correctionDate,
                        latestGLClosure.getClosingDate());
            }
            if (correctionDate.isAfter(DateUtils.getBusinessLocalDate())) {
                throwTransactionValidationError("error.msg.loan.transaction.correction.date.cannot.be.future",
                        "The correction date cannot be in the future.", "correctionDate", correctionDate);
            }
            return correctionDate;
        }
        if (correctionDate != null) {
            throwTransactionValidationError("error.msg.loan.transaction.correction.date.not.allowed",
                    "A correction date is only allowed when the transaction falls in a closed accounting period.", "correctionDate",
                    correctionDate);
        }
        return null;
    }

    private void validateRecoveryPaymentReversalDate(final LoanTransaction transactionToReverse, final LocalDate reversalDate) {
        if (reversalDate.isBefore(transactionToReverse.getTransactionDate())) {
            throwTransactionValidationError("error.msg.loan.recovery.payment.reverse.date.before.original",
                    "The reversal date cannot be earlier than the original recovery payment date.", "transactionDate", reversalDate,
                    transactionToReverse.getTransactionDate());
        }
        if (reversalDate.isAfter(DateUtils.getBusinessLocalDate())) {
            throwTransactionValidationError("error.msg.loan.recovery.payment.reverse.date.future",
                    "The reversal date cannot be in the future.", "transactionDate", reversalDate);
        }
    }

    private void throwTransactionValidationError(final String errorCode, final String defaultUserMessage, final String parameterName,
            final Object... defaultUserMessageArgs) {
        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        dataValidationErrors.add(ApiParameterError.parameterError(errorCode, defaultUserMessage, parameterName, defaultUserMessageArgs));
        throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.",
                dataValidationErrors);
    }

    private void postJournalEntries(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds) {

        this.journalEntryWritePlatformService.createJournalEntriesForLoan(
                loanAccountingBridgeData(loan, existingTransactionIds, existingReversedTransactionIds));
    }

    private Map<String, Object> loanAccountingBridgeData(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds) {
        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);
        return loan.deriveAccountingBridgeData(applicationCurrency.toData(), existingTransactionIds, existingReversedTransactionIds, false);
    }

    @Transactional
    @Override
    public void applyMeetingDateChanges(final Calendar calendar, final Collection<CalendarInstance> loanCalendarInstances) {

        final Boolean reschedulebasedOnMeetingDates = null;
        final LocalDate presentMeetingDate = null;
        final LocalDate newMeetingDate = null;

        applyMeetingDateChanges(calendar, loanCalendarInstances, reschedulebasedOnMeetingDates, presentMeetingDate, newMeetingDate);

    }

    @Transactional
    @Override
    public void applyMeetingDateChanges(final Calendar calendar, final Collection<CalendarInstance> loanCalendarInstances,
            final Boolean reschedulebasedOnMeetingDates, final LocalDate presentMeetingDate, final LocalDate newMeetingDate) {

        final boolean isHolidayEnabled = this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled();
        final WorkingDays workingDays = this.workingDaysRepository.findOne();
        final AppUser currentUser = getAppUserIfPresent();
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        final Collection<Integer> loanStatuses = new ArrayList<>(Arrays.asList(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue(),
                LoanStatus.APPROVED.getValue(), LoanStatus.ACTIVE.getValue()));
        final Collection<Integer> loanTypes = new ArrayList<>(Arrays.asList(AccountType.GROUP.getValue(), AccountType.JLG.getValue()));
        final Collection<Long> loanIds = new ArrayList<>(loanCalendarInstances.size());
        // loop through loanCalendarInstances to get loan ids
        for (final CalendarInstance calendarInstance : loanCalendarInstances) {
            loanIds.add(calendarInstance.getEntityId());
        }

        final List<Loan> loans = this.loanRepositoryWrapper.findByIdsAndLoanStatusAndLoanType(loanIds, loanStatuses, loanTypes);
        List<Holiday> holidays = null;
        final LocalDate recalculateFrom = null;
        // loop through each loan to reschedule the repayment dates
        for (final Loan loan : loans) {
            if (loan != null) {
                if (loan.getExpectedFirstRepaymentOnDate() != null && loan.getExpectedFirstRepaymentOnDate().equals(presentMeetingDate)) {
                    final String defaultUserMessage = "Meeting calendar date update is not supported since its a first repayment date";
                    throw new CalendarParameterUpdateNotSupportedException("meeting.for.first.repayment.date", defaultUserMessage,
                            loan.getExpectedFirstRepaymentOnDate(), presentMeetingDate);
                }

                Boolean isSkipRepaymentOnFirstMonth = false;
                Integer numberOfDays = 0;
                boolean isSkipRepaymentOnFirstMonthEnabled = configurationDomainService.isSkippingMeetingOnFirstDayOfMonthEnabled();
                if (isSkipRepaymentOnFirstMonthEnabled) {
                    isSkipRepaymentOnFirstMonth = this.loanUtilService.isLoanRepaymentsSyncWithMeeting(loan.group(), calendar);
                    if (isSkipRepaymentOnFirstMonth) {
                        numberOfDays = configurationDomainService.retreivePeroidInNumberOfDaysForSkipMeetingDate().intValue();
                    }
                }

                holidays = this.holidayRepository.findByOfficeIdAndGreaterThanDate(loan.getOfficeId(), loan.getDisbursementDate());
                if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
                    ScheduleGeneratorDTO scheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
                    loan.setHelpers(null, this.loanSummaryWrapper, this.transactionProcessingStrategy);
                    loan.recalculateScheduleFromLastTransaction(scheduleGeneratorDTO, existingTransactionIds,
                            existingReversedTransactionIds);
                    createAndSaveLoanScheduleArchive(loan, scheduleGeneratorDTO);
                } else if (reschedulebasedOnMeetingDates != null && reschedulebasedOnMeetingDates) {
                    loan.updateLoanRepaymentScheduleDates(calendar.getStartDateLocalDate(), calendar.getRecurrence(), isHolidayEnabled,
                            holidays, workingDays, reschedulebasedOnMeetingDates, presentMeetingDate, newMeetingDate,
                            isSkipRepaymentOnFirstMonth, numberOfDays);
                } else {
                    loan.updateLoanRepaymentScheduleDates(calendar.getStartDateLocalDate(), calendar.getRecurrence(), isHolidayEnabled,
                            holidays, workingDays, isSkipRepaymentOnFirstMonth, numberOfDays);
                }

                saveLoanWithDataIntegrityViolationChecks(loan);
            }
        }
    }

    private void removeLoanCycle(final Loan loan) {
        final List<Loan> loansToUpdate;
        if (loan.isGroupLoan()) {
            if (loan.loanProduct().isIncludeInBorrowerCycle()) {
                loansToUpdate = this.loanRepositoryWrapper.getGroupLoansToUpdateLoanCounter(loan.getCurrentLoanCounter(), loan.getGroupId(),
                        AccountType.GROUP.getValue());
            } else {
                loansToUpdate = this.loanRepositoryWrapper.getGroupLoansToUpdateLoanProductCounter(loan.getLoanProductLoanCounter(),
                        loan.getGroupId(), AccountType.GROUP.getValue());
            }

        } else {
            if (loan.loanProduct().isIncludeInBorrowerCycle()) {
                loansToUpdate = this.loanRepositoryWrapper.getClientOrJLGLoansToUpdateLoanCounter(loan.getCurrentLoanCounter(),
                        loan.getClientId());
            } else {
                loansToUpdate = this.loanRepositoryWrapper.getClientLoansToUpdateLoanProductCounter(loan.getLoanProductLoanCounter(),
                        loan.getClientId());
            }

        }
        if (loansToUpdate != null) {
            updateLoanCycleCounter(loansToUpdate, loan);
        }
        loan.updateClientLoanCounter(null);
        loan.updateLoanProductLoanCounter(null);

    }

    private void updateLoanCounters(final Loan loan, final LocalDate actualDisbursementDate) {

        if (loan.isGroupLoan()) {
            final List<Loan> loansToUpdateForLoanCounter = this.loanRepositoryWrapper.getGroupLoansDisbursedAfter(actualDisbursementDate,
                    loan.getGroupId(), AccountType.GROUP.getValue());
            final Integer newLoanCounter = getNewGroupLoanCounter(loan);
            final Integer newLoanProductCounter = getNewGroupLoanProductCounter(loan);
            updateLoanCounter(loan, loansToUpdateForLoanCounter, newLoanCounter, newLoanProductCounter);
        } else {
            final List<Loan> loansToUpdateForLoanCounter = this.loanRepositoryWrapper
                    .getClientOrJLGLoansDisbursedAfter(actualDisbursementDate, loan.getClientId());
            final Integer newLoanCounter = getNewClientOrJLGLoanCounter(loan);
            final Integer newLoanProductCounter = getNewClientOrJLGLoanProductCounter(loan);
            updateLoanCounter(loan, loansToUpdateForLoanCounter, newLoanCounter, newLoanProductCounter);
        }
    }

    private Integer getNewGroupLoanCounter(final Loan loan) {

        Integer maxClientLoanCounter = this.loanRepositoryWrapper.getMaxGroupLoanCounter(loan.getGroupId(), AccountType.GROUP.getValue());
        if (maxClientLoanCounter == null) {
            maxClientLoanCounter = 1;
        } else {
            maxClientLoanCounter = maxClientLoanCounter + 1;
        }
        return maxClientLoanCounter;
    }

    private Integer getNewGroupLoanProductCounter(final Loan loan) {

        Integer maxLoanProductLoanCounter = this.loanRepositoryWrapper.getMaxGroupLoanProductCounter(loan.loanProduct().getId(),
                loan.getGroupId(), AccountType.GROUP.getValue());
        if (maxLoanProductLoanCounter == null) {
            maxLoanProductLoanCounter = 1;
        } else {
            maxLoanProductLoanCounter = maxLoanProductLoanCounter + 1;
        }
        return maxLoanProductLoanCounter;
    }

    private void updateLoanCounter(final Loan loan, final List<Loan> loansToUpdateForLoanCounter, Integer newLoanCounter,
            Integer newLoanProductCounter) {

        final boolean includeInBorrowerCycle = loan.loanProduct().isIncludeInBorrowerCycle();
        for (final Loan loanToUpdate : loansToUpdateForLoanCounter) {
            // Update client loan counter if loan product includeInBorrowerCycle
            // is true
            if (loanToUpdate.loanProduct().isIncludeInBorrowerCycle()) {
                Integer currentLoanCounter = loanToUpdate.getCurrentLoanCounter() == null ? 1 : loanToUpdate.getCurrentLoanCounter();
                if (newLoanCounter > currentLoanCounter) {
                    newLoanCounter = currentLoanCounter;
                }
                loanToUpdate.updateClientLoanCounter(++currentLoanCounter);
            }

            if (loanToUpdate.loanProduct().getId().equals(loan.loanProduct().getId())) {
                Integer loanProductLoanCounter = loanToUpdate.getLoanProductLoanCounter();
                if (newLoanProductCounter > loanProductLoanCounter) {
                    newLoanProductCounter = loanProductLoanCounter;
                }
                loanToUpdate.updateLoanProductLoanCounter(++loanProductLoanCounter);
            }
        }

        if (includeInBorrowerCycle) {
            loan.updateClientLoanCounter(newLoanCounter);
        } else {
            loan.updateClientLoanCounter(null);
        }
        loan.updateLoanProductLoanCounter(newLoanProductCounter);
        this.loanRepositoryWrapper.save(loansToUpdateForLoanCounter);
    }

    private Integer getNewClientOrJLGLoanCounter(final Loan loan) {

        Integer maxClientLoanCounter = this.loanRepositoryWrapper.getMaxClientOrJLGLoanCounter(loan.getClientId());
        if (maxClientLoanCounter == null) {
            maxClientLoanCounter = 1;
        } else {
            maxClientLoanCounter = maxClientLoanCounter + 1;
        }
        return maxClientLoanCounter;
    }

    private Integer getNewClientOrJLGLoanProductCounter(final Loan loan) {

        Integer maxLoanProductLoanCounter = this.loanRepositoryWrapper.getMaxClientOrJLGLoanProductCounter(loan.loanProduct().getId(),
                loan.getClientId());
        if (maxLoanProductLoanCounter == null) {
            maxLoanProductLoanCounter = 1;
        } else {
            maxLoanProductLoanCounter = maxLoanProductLoanCounter + 1;
        }
        return maxLoanProductLoanCounter;
    }

    private void updateLoanCycleCounter(final List<Loan> loansToUpdate, final Loan loan) {

        final Integer currentLoancounter = loan.getCurrentLoanCounter();
        final Integer currentLoanProductCounter = loan.getLoanProductLoanCounter();

        for (final Loan loanToUpdate : loansToUpdate) {
            if (loan.loanProduct().isIncludeInBorrowerCycle()) {
                Integer runningLoancounter = loanToUpdate.getCurrentLoanCounter();
                if (runningLoancounter > currentLoancounter) {
                    loanToUpdate.updateClientLoanCounter(--runningLoancounter);
                }
            }
            if (loan.loanProduct().getId().equals(loanToUpdate.loanProduct().getId())) {
                Integer runningLoanProductCounter = loanToUpdate.getLoanProductLoanCounter();
                if (runningLoanProductCounter > currentLoanProductCounter) {
                    loanToUpdate.updateLoanProductLoanCounter(--runningLoanProductCounter);
                }
            }
        }
        this.loanRepositoryWrapper.save(loansToUpdate);
    }

    @Transactional
    @Override
    @CronTarget(jobName = JobName.APPLY_HOLIDAYS_TO_LOANS)
    public void applyHolidaysToLoans() {

        final boolean isHolidayEnabled = this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled();

        if (!isHolidayEnabled) {
            return;
        }

        final Collection<Integer> loanStatuses = new ArrayList<>(Arrays.asList(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue(),
                LoanStatus.APPROVED.getValue(), LoanStatus.ACTIVE.getValue()));
        // Get all Holidays which are active and not processed
        final List<Holiday> holidays = this.holidayRepository.findUnprocessed();

        // Loop through all holidays
        for (final Holiday holiday : holidays) {
            // All offices to which holiday is applied
            final Set<Office> offices = holiday.getOffices();
            final Collection<Long> officeIds = new ArrayList<>(offices.size());
            for (final Office office : offices) {
                officeIds.add(office.getId());
            }

            // get all loans
            final List<Loan> loans = new ArrayList<>();
            // get all individual and jlg loans
            loans.addAll(this.loanRepositoryWrapper.findByClientOfficeIdsAndLoanStatus(officeIds, loanStatuses));
            // FIXME: AA optimize to get all client and group loans belongs to a
            // office id
            // get all group loans
            loans.addAll(this.loanRepositoryWrapper.findByGroupOfficeIdsAndLoanStatus(officeIds, loanStatuses));

            for (final Loan loan : loans) {
                // apply holiday
                loan.applyHolidayToRepaymentScheduleDates(holiday, this.loanUtilService);
            }
            this.loanRepositoryWrapper.save(loans);
            holiday.processed();
        }
        this.holidayRepository.save(holidays);
    }

    @Transactional
    @CronTarget(jobName = JobName.PROCESS_RESIDUAL_LOAN_CLOSURES)
    public void processResidualLoanClosures() {
        final LocalDate transactionDate = DateUtils.getBusinessLocalDate();
        for (final Long loanId : this.loanRepository.findResidualClosureCandidateIds()) {
            final Loan loan = this.loanAssembler.assembleFrom(loanId);
            final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
            final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());
            final BigDecimal signedResidualBefore = loan.getSignedResidualBalance();
            final LoanTransaction adjustment = loan.applyResidualBalanceAdjustment(transactionDate);
            if (adjustment == null) {
                continue;
            }

            this.loanTransactionRepository.saveAndFlush(adjustment);
            saveLoanWithDataIntegrityViolationChecks(loan);
            this.residualLoanAdjustmentAuditRepository.save(ResidualLoanAdjustmentAudit.automatic(loan, adjustment, signedResidualBefore,
                    loan.getLoanProduct().getResidualClosureThreshold(), DateUtils.getOffsetDateTimeOfTenant()));
            postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
            this.loanAccountDomainService.recalculateAccruals(loan);
        }
    }

    private void checkClientOrGroupActive(final Loan loan) {
        final Client client = loan.client();
        if (client != null) {
            if (client.isNotActive()) {
                throw new ClientNotActiveException(client.getId());
            }
        }
        final Group group = loan.group();
        if (group != null) {
            if (group.isNotActive()) {
                throw new GroupNotActiveException(group.getId());
            }
        }
    }

    @Override
    @Transactional
    public void applyOverdueChargesForLoan(final Long loanId, Collection<OverdueLoanScheduleData> overdueLoanScheduleDatas) {
        this.loanDailyLateFeeService.applyOverdueChargesForLoan(loanId, overdueLoanScheduleDatas);
    }

    @Override
    @Transactional
    public void syncDailyLateFeesForLoan(final Long loanId, final LocalDate effectiveDate) {
        this.loanDailyLateFeeService.syncDailyLateFeesForLoan(loanId, effectiveDate);
    }

    @Override
    @Transactional
    public void rebuildAndSyncDailyLateFeesForLoan(final Long loanId, final LocalDate rebuildFromDate, final LocalDate effectiveDate) {
        this.loanDailyLateFeeService.rebuildAndSyncDailyLateFeesForLoan(loanId, rebuildFromDate, effectiveDate);
    }

    public LoanOverdueDTO applyChargeToOverdueLoanInstallment(final Long loanId, final Long loanChargeId, final Integer periodNumber,
            final JsonCommand command, Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds) {
        boolean runInterestRecalculation = false;
        final Charge chargeDefinition = this.chargeRepository.findOneWithNotFoundDetection(loanChargeId);

        Collection<Integer> frequencyNumbers = loanChargeReadPlatformService.retrieveOverdueInstallmentChargeFrequencyNumber(loanId,
                chargeDefinition.getId(), periodNumber);

        Integer feeFrequency = chargeDefinition.feeFrequency();
        final ScheduledDateGenerator scheduledDateGenerator = new DefaultScheduledDateGenerator();
        Map<Integer, LocalDate> scheduleDates = new HashMap<>();
        final Long penaltyWaitPeriodValue = this.configurationDomainService.retrievePenaltyWaitPeriod();
        final Long penaltyPostingWaitPeriodValue = this.configurationDomainService.retrieveGraceOnPenaltyPostingPeriod();
        final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");

        Long diff = penaltyWaitPeriodValue + 1 - penaltyPostingWaitPeriodValue;
        if (diff < 1) {
            diff = 1L;
        }
        LocalDate startDate = dueDate.plusDays(penaltyWaitPeriodValue.intValue() + 1);
        Loan loanData = this.loanAssembler.assembleFrom(loanId);
        LocalDate endDate = DateUtils.getBusinessLocalDate();
        if (dueDate.isBefore(loanData.getExpectedMaturityDate())) {
            if (chargeDefinition.feeInterval() != null) {
                endDate = scheduledDateGenerator.getRepaymentPeriodDate(PeriodFrequencyType.fromInt(feeFrequency),
                        chargeDefinition.feeInterval(), startDate);
            }
        }
        Integer frequencyNunber = 1;
        if (feeFrequency == null) {
            scheduleDates.put(frequencyNunber++, startDate.minusDays(diff));
        } else {
            while (!startDate.isAfter(endDate) && !startDate.isEqual(endDate)) {
                scheduleDates.put(frequencyNunber++, startDate.minusDays(diff));
                LocalDate scheduleDate = scheduledDateGenerator.getRepaymentPeriodDate(PeriodFrequencyType.fromInt(feeFrequency),
                        chargeDefinition.feeInterval(), startDate);

                startDate = scheduleDate;
            }
        }

        for (Integer frequency : frequencyNumbers) {
            scheduleDates.remove(frequency);
        }

        LoanRepaymentScheduleInstallment installment = null;
        LocalDate lastChargeAppliedDate = dueDate;
        if (!scheduleDates.isEmpty()) {
            if (loan == null) {
                loan = this.loanAssembler.assembleFrom(loanId);
                checkClientOrGroupActive(loan);
                existingTransactionIds.addAll(loan.findExistingTransactionIds());
                existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());
            }
            installment = loan.fetchRepaymentScheduleInstallment(periodNumber);
            lastChargeAppliedDate = installment.getDueDate();
        }
        LocalDate recalculateFrom = DateUtils.getBusinessLocalDate();
        if (loan != null && loan.getLoanProduct().isAccountLevelArrearsToleranceEnable()
                && loan.getLoanProductRelatedDetail().getGraceOnArrearsAgeing() != null
                && loan.getLoanProductRelatedDetail().getGraceOnArrearsAgeing() > 0) {
            LocalDate dateWithGrace = dueDate.plusDays(loan.getLoanProductRelatedDetail().getGraceOnArrearsAgeing());
            if (dateWithGrace.isAfter(DateUtils.getBusinessLocalDate()) || dateWithGrace.isEqual(DateUtils.getBusinessLocalDate())) {

                return new LoanOverdueDTO(null, false, DateUtils.getBusinessLocalDate(), null);
            } else if (dateWithGrace.isBefore(DateUtils.getBusinessLocalDate())) {
                loan.setGraceOnArrearsAging(0);
                this.loanRepositoryWrapper.saveAndFlush(loan);
            }

        }

        if (loan != null) {
            businessEventNotifierService.notifyPreBusinessEvent(new LoanApplyOverdueChargeBusinessEvent(loan));
            for (Map.Entry<Integer, LocalDate> entry : scheduleDates.entrySet()) {

                final LoanCharge loanCharge = LoanCharge.createNewFromJson(loan, chargeDefinition, command, entry.getValue());

                if (BigDecimal.ZERO.compareTo(loanCharge.amount()) == 0) {
                    continue;
                }
                LoanOverdueInstallmentCharge overdueInstallmentCharge = new LoanOverdueInstallmentCharge(loanCharge, installment,
                        entry.getKey());
                loanCharge.updateOverdueInstallmentCharge(overdueInstallmentCharge);

                boolean isAppliedOnBackDate = addCharge(loan, chargeDefinition, loanCharge);
                runInterestRecalculation = runInterestRecalculation || isAppliedOnBackDate;
                if (entry.getValue().isBefore(recalculateFrom)) {
                    recalculateFrom = entry.getValue();
                }
                if (entry.getValue().isAfter(lastChargeAppliedDate)) {
                    lastChargeAppliedDate = entry.getValue();
                }
            }
        }

        return new LoanOverdueDTO(loan, runInterestRecalculation, recalculateFrom, lastChargeAppliedDate);
    }

    @Override
    public CommandProcessingResult undoWriteOff(Long loanId, JsonCommand command) {
        final AppUser currentUser = getAppUserIfPresent();
        if (command != null) {
            this.loanEventApiJsonValidator.validateRequiredTransactionNote(command.json());
        }

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        if (!loan.isClosedWrittenOff()) {
            throw new PlatformServiceUnavailableException("error.msg.loan.status.not.written.off.update.not.allowed",
                    "Loan :" + loanId + " update not allowed as loan status is not written off", loanId);
        }
        final String previousStatus = LoanEnumerations.status(loan.getLoanStatus()).value();
        LocalDate recalculateFrom = null;
        LoanTransaction writeOffTransaction = loan.findWriteOffTransaction();
        businessEventNotifierService.notifyPreBusinessEvent(new LoanUndoWrittenOffBusinessEvent(writeOffTransaction));

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        ChangedTransactionDetail changedTransactionDetail = loan.undoWrittenOff(existingTransactionIds, existingReversedTransactionIds,
                scheduleGeneratorDTO);
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
        }
        final String undoWriteOffReason = command == null ? "unknown"
                : StringUtils.defaultIfBlank(command.stringValueOfParameterNamed("note"), "unknown");
        recordReplay(loan, changedTransactionDetail, "undo write-off. Reason: " + undoWriteOffReason);
        LoanTransaction writeOffReversal = loan.findWriteOffReversalOf(writeOffTransaction);
        if (writeOffReversal != null) {
            writeOffReversal = this.loanTransactionRepository.saveAndFlush(writeOffReversal);
        }
        saveLoanWithDataIntegrityViolationChecks(loan);
        if (writeOffTransaction != null) {
            rebuildAndSyncDailyLateFeesForLoan(loanId, writeOffTransaction.getTransactionDate(), DateUtils.getBusinessLocalDate());
        }

        final Map<String, Object> changes = new LinkedHashMap<>();
        if (writeOffTransaction != null) {
            changes.put("originalTransactionId", writeOffTransaction.getId());
            changes.put("originalTransactionDate", writeOffTransaction.getTransactionDate().toString());
        }
        changes.put("previousStatus", previousStatus);
        changes.put("status", LoanEnumerations.status(loan.getLoanStatus()).value());
        final String noteText = command == null ? null : command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText) && writeOffReversal != null) {
            changes.put("note", noteText);
            this.noteRepository.save(Note.loanTransactionNote(loan, writeOffReversal, noteText));
        }
        if (writeOffTransaction != null) {
            final String actor = currentUser == null || StringUtils.isBlank(currentUser.getDisplayName()) ? "unknown"
                    : currentUser.getDisplayName();
            this.noteRepository.save(Note.loanTransactionNote(loan, writeOffTransaction, fitTransactionNote(
                    "Reversed by undo write-off. Trigger: undo write-off. Reason: " + StringUtils.defaultIfBlank(noteText, "unknown")
                            + ". Performed by: " + actor + ".")));
        }

        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        this.loanAccountDomainService.recalculateAccruals(loan);
        if (writeOffTransaction != null) {
            businessEventNotifierService.notifyPostBusinessEvent(new LoanUndoWrittenOffBusinessEvent(writeOffTransaction));
        }
        final Long writeOffReversalId = writeOffReversal == null ? null : writeOffReversal.getId();
        return new CommandProcessingResultBuilder() //
                .withCommandId(command == null ? null : command.commandId()) //
                .withEntityId(writeOffReversalId) //
                .withTransactionId(writeOffReversalId == null ? null : String.valueOf(writeOffReversalId)) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    private void validateMultiDisbursementData(final JsonCommand command, LocalDate expectedDisbursementDate,
            boolean isDisallowExpectedDisbursements, final LoanProduct loanProduct) {
        final String json = command.json();
        final JsonElement element = this.fromApiJsonHelper.parse(json);

        final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
        final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource("loan");
        final JsonArray disbursementDataArray = command.arrayOfParameterNamed(LoanApiConstants.disbursementDataParameterName);

        if (isDisallowExpectedDisbursements) {
            if (disbursementDataArray != null) {
                final String errorMessage = "For this loan product, disbursement details are not allowed";
                throw new MultiDisbursementDataNotAllowedException(LoanApiConstants.disbursementDataParameterName, errorMessage);
            }
        } else {
            if (disbursementDataArray == null || disbursementDataArray.size() == 0) {
                final String errorMessage = "For this loan product, disbursement details must be provided";
                throw new MultiDisbursementDataRequiredException(LoanApiConstants.disbursementDataParameterName, errorMessage);
            }
        }

        final BigDecimal principal = this.fromApiJsonHelper.extractBigDecimalWithLocaleNamed("approvedLoanAmount", element);

        loanApplicationCommandFromApiJsonHelper.validateLoanMultiDisbursementDate(element, baseDataValidator, expectedDisbursementDate,
                principal, loanProduct);
        if (!dataValidationErrors.isEmpty()) {
            throw new PlatformApiDataValidationException(dataValidationErrors);
        }
    }

    private void validateForAddAndDeleteTranche(final Loan loan) {

        BigDecimal totalDisbursedAmount = BigDecimal.ZERO;
        Collection<LoanDisbursementDetails> loanDisburseDetails = loan.getDisbursementDetails();
        for (LoanDisbursementDetails disbursementDetails : loanDisburseDetails) {
            if (disbursementDetails.actualDisbursementDate() != null) {
                totalDisbursedAmount = totalDisbursedAmount.add(disbursementDetails.principal());
            }
        }
        if (totalDisbursedAmount.compareTo(loan.getApprovedPrincipal()) == 0) {
            final String errorMessage = "loan.disbursement.cannot.be.a.edited";
            throw new LoanMultiDisbursementException(errorMessage);
        }
    }

    @Override
    @Transactional
    public CommandProcessingResult addAndDeleteLoanDisburseDetails(Long loanId, JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final Map<String, Object> actualChanges = new LinkedHashMap<>();
        LocalDate expectedDisbursementDate = loan.getExpectedDisbursedOnLocalDate();
        if (!loan.isMultiDisburmentLoan()) {
            final String errorMessage = "loan.product.does.not.support.multiple.disbursals";
            throw new LoanMultiDisbursementException(errorMessage);
        }
        if (loan.isSubmittedAndPendingApproval() || loan.isClosed() || loan.isClosedWrittenOff() || loan.status().isClosedObligationsMet()
                || loan.status().isOverpaid()) {
            final String errorMessage = "cannot.modify.tranches.if.loan.is.pendingapproval.closed.overpaid.writtenoff";
            throw new LoanMultiDisbursementException(errorMessage);
        }
        validateMultiDisbursementData(command, expectedDisbursementDate, loan.loanProduct().isDisallowExpectedDisbursements(),
                loan.loanProduct());

        this.validateForAddAndDeleteTranche(loan);

        loan.updateDisbursementDetails(command, actualChanges);
        loan.validateTrancheDisbursementDatesAreNotAfterMaturity();

        if (loan.loanProduct().isDisallowExpectedDisbursements()) {
            if (!loan.getDisbursementDetails().isEmpty()) {
                final String errorMessage = "For this loan product, disbursement details are not allowed";
                throw new MultiDisbursementDataNotAllowedException(LoanApiConstants.disbursementDataParameterName, errorMessage);
            }
        } else {
            if (loan.getDisbursementDetails().isEmpty()) {
                final String errorMessage = "For this loan product, disbursement details must be provided";
                throw new MultiDisbursementDataRequiredException(LoanApiConstants.disbursementDataParameterName, errorMessage);
            }
        }

        TrancheReleaseRules.requireTrancheCount(loan.getDisbursementDetails().size(), loan.loanProduct().minTrancheCount(),
                loan.loanProduct().maxTrancheCount());
        LoanDisbursementDetails updateDetails = null;
        return processLoanDisbursementDetail(loan, loanId, command, updateDetails);

    }

    private CommandProcessingResult processLoanDisbursementDetail(final Loan loan, Long loanId, JsonCommand command,
            LoanDisbursementDetails loanDisbursementDetails) {
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();
        existingTransactionIds.addAll(loan.findExistingTransactionIds());
        existingReversedTransactionIds.addAll(loan.findExistingReversedTransactionIds());
        final Map<String, Object> changes = new LinkedHashMap<>();
        LocalDate recalculateFrom = null;
        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        ChangedTransactionDetail changedTransactionDetail = null;
        AppUser currentUser = getAppUserIfPresent();

        if (command.entityId() != null) {

            changedTransactionDetail = loan.updateDisbursementDateAndAmountForTranche(loanDisbursementDetails, command, changes,
                    scheduleGeneratorDTO);
        } else {
            // For multi-disbursement loans, sum the actual disbursed amounts
            // For single disbursement loans, use approved principal
            if (loan.isMultiDisburmentLoan()) {
                Collection<LoanDisbursementDetails> loanDisburseDetails = loan.getDisbursementDetails();
                BigDecimal setAmount = BigDecimal.ZERO;
                for (LoanDisbursementDetails details : loanDisburseDetails) {
                    if (details.actualDisbursementDate() != null) {
                        setAmount = setAmount.add(details.principal());
                    }
                }
                loan.repaymentScheduleDetail().setPrincipal(setAmount);
            } else {
                loan.repaymentScheduleDetail().setPrincipal(loan.getApprovedPrincipal());
            }

            if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
                loan.regenerateRepaymentScheduleWithInterestRecalculation(scheduleGeneratorDTO);
            } else {
                loan.regenerateRepaymentSchedule(scheduleGeneratorDTO);
                loan.processPostDisbursementTransactions();
            }
        }

        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (command.entityId() != null && changedTransactionDetail != null) {
            for (Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
            recordReplay(loan, changedTransactionDetail, "disbursement detail update");
        }
        if (loan.repaymentScheduleDetail().isInterestRecalculationEnabled()) {
            createLoanScheduleArchive(loan, scheduleGeneratorDTO);
        }
        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        this.loanAccountDomainService.recalculateAccruals(loan);
        return new CommandProcessingResultBuilder() //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes).build();
    }

    @Override
    @Transactional
    public CommandProcessingResult updateDisbursementDateAndAmountForTranche(final Long loanId, final Long disbursementId,
            final JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        LoanDisbursementDetails loanDisbursementDetails = loan.fetchLoanDisbursementsById(disbursementId);
        this.loanEventApiJsonValidator.validateUpdateDisbursementDateAndAmount(command.json(), loanDisbursementDetails);

        final AppUser currentUser = getAppUserIfPresent();
        this.thirdPartySupplierDisbursementGuard.assertManualRecipientEditAllowed(loan, command, currentUser);
        if (this.thirdPartySupplierDisbursementGuard.allowsManualRecipientEdit(loan, currentUser)) {
            final Long paymentTypeId = command.longValueOfParameterNamed("paymentTypeId");
            if (paymentTypeId != null) {
                loanDisbursementDetails.setPaymentType(this.paymentTypeRepositoryWrapper.findOneWithNotFoundDetection(paymentTypeId));
            }
            final Integer paymentTo = command.integerValueOfParameterNamed(LoanApiConstants.paymentToParameterName);
            final String disbursementTypeRaw = command.stringValueOfParameterNamed(LoanApiConstants.disbursementTypeParameterName);
            String disbursementType = StringUtils.upperCase(StringUtils.trimToNull(disbursementTypeRaw));
            if (disbursementType == null && paymentTo != null) {
                final LoanDisbursementDetails.DisbursementType derivedType = LoanDisbursementDetails.DisbursementType
                        .fromPaymentTo(paymentTo);
                disbursementType = derivedType == null ? null : derivedType.name();
            }
            loanDisbursementDetails.setPaymentTo(paymentTo);
            loanDisbursementDetails.setDisbursementType(disbursementType);
            loanDisbursementDetails.setBeneficiaryName(command.stringValueOfParameterNamed(LoanApiConstants.beneficiaryNameParameterName));
            loanDisbursementDetails.setClientPhoneNumber(command.stringValueOfParameterNamed("clientPhoneNumber"));
            loanDisbursementDetails.setClientAccountNumber(command.stringValueOfParameterNamed("clientAccountNumber"));
            loanDisbursementDetails.setClientBankName(command.stringValueOfParameterNamed("clientBankName"));
            loanDisbursementDetails.setMfiCode(command.stringValueOfParameterNamed(LoanApiConstants.mfiCodeParameterName));

            final BigDecimal fxRate = command.bigDecimalValueOfParameterNamed(LoanApiConstants.fxRateParameterName);
            if (fxRate != null && fxRate.compareTo(BigDecimal.ZERO) > 0) {
                loanDisbursementDetails.setFxRate(fxRate);
                loanDisbursementDetails
                        .setUsdAmount(command.bigDecimalValueOfParameterNamed(LoanApiConstants.updatedDisbursementPrincipalParameterName)
                                .divide(fxRate, 6, RoundingMode.HALF_UP));
                loanDisbursementDetails.setFxSource("MANUAL_ENTRY");
                loanDisbursementDetails.setFxTimestamp(DateUtils.getLocalDateTimeOfTenant());
            } else if (!LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType)) {
                loanDisbursementDetails.setFxRate(null);
                loanDisbursementDetails.setUsdAmount(null);
                loanDisbursementDetails.setFxSource(null);
                loanDisbursementDetails.setFxTimestamp(null);
            }
        }

        return processLoanDisbursementDetail(loan, loanId, command, loanDisbursementDetails);

    }

    public LoanTransaction disburseLoanAmountToSavings(final Long loanId, Long loanChargeId, final JsonCommand command,
            final boolean isChargeIdIncludedInJson) {

        LoanTransaction transaction = null;

        this.loanEventApiJsonValidator.validateChargePaymentTransaction(command.json(), isChargeIdIncludedInJson);
        if (isChargeIdIncludedInJson) {
            loanChargeId = command.longValueOfParameterNamed("chargeId");
        }
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.status().isActive()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.LOAN_INACTIVE, loanCharge.getId());
        }

        // validate loan charge is not already paid or waived
        if (loanCharge.isWaived()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_WAIVED, loanCharge.getId());
        } else if (loanCharge.isPaid()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_PAID, loanCharge.getId());
        }

        if (!loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.CHARGE_NOT_ACCOUNT_TRANSFER, loanCharge.getId());
        }

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");

        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        Integer loanInstallmentNumber = null;
        BigDecimal amount = loanCharge.amountOutstanding();
        if (loanCharge.isInstalmentFee()) {
            LoanInstallmentCharge chargePerInstallment = null;
            final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
            final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
            if (dueDate != null) {
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(dueDate);
            } else if (installmentNumber != null) {
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);
            }
            if (chargePerInstallment == null) {
                chargePerInstallment = loanCharge.getUnpaidInstallmentLoanCharge();
            }
            if (chargePerInstallment.isWaived()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_WAIVED, loanCharge.getId());
            } else if (chargePerInstallment.isPaid()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedReason.ALREADY_PAID, loanCharge.getId());
            }
            loanInstallmentNumber = chargePerInstallment.getRepaymentInstallment().getInstallmentNumber();
            amount = chargePerInstallment.getAmountOutstanding();
        }

        final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService.retriveLoanLinkedAssociation(loanId);
        if (portfolioAccountData == null) {
            final String errorMessage = "Charge with id:" + loanChargeId + " requires linked savings account for payment";
            throw new LinkedAccountRequiredException("loanCharge.pay", errorMessage, loanChargeId);
        }
        final SavingsAccount fromSavingsAccount = null;
        final boolean isRegularTransaction = true;
        final boolean isExceptionForBalanceCheck = false;
        final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(transactionDate, amount, PortfolioAccountType.SAVINGS,
                PortfolioAccountType.LOAN, portfolioAccountData.accountId(), loanId, "Loan Charge Payment", locale, fmt, null, null,
                LoanTransactionType.CHARGE_PAYMENT.getValue(), loanChargeId, loanInstallmentNumber,
                AccountTransferType.CHARGE_PAYMENT.getValue(), null, null, null, null, null, fromSavingsAccount, isRegularTransaction,
                isExceptionForBalanceCheck);
        this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);

        return transaction;
    }

    @Transactional
    @Override
    public void recalculateInterest(final long loanId) {
        Loan loan = this.loanAssembler.assembleFrom(loanId);
        LocalDate recalculateFrom = loan.fetchInterestRecalculateFromDate();
        businessEventNotifierService.notifyPreBusinessEvent(new LoanInterestRecalculationBusinessEvent(loan));
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        ScheduleGeneratorDTO generatorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        ChangedTransactionDetail changedTransactionDetail = loan.recalculateScheduleFromLastTransaction(generatorDTO,
                existingTransactionIds, existingReversedTransactionIds);

        saveLoanWithDataIntegrityViolationChecks(loan);

        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                // update loan with references to the newly created
                // transactions
                loan.addLoanTransaction(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
            recordReplay(loan, changedTransactionDetail, "interest recalculation");
        }
        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        loanAccountDomainService.recalculateAccruals(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanInterestRecalculationBusinessEvent(loan));
    }

    @Override
    public CommandProcessingResult recoverFromGuarantor(final Long loanId) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        this.guarantorDomainService.transaferFundsFromGuarantor(loan);
        return new CommandProcessingResultBuilder().withLoanId(loanId).build();
    }

    private void updateLoanTransaction(final Long loanTransactionId, final LoanTransaction newLoanTransaction) {
        final AccountTransferTransaction transferTransaction = this.accountTransferRepository.findByToLoanTransactionId(loanTransactionId);
        if (transferTransaction != null) {
            transferTransaction.updateToLoanTransaction(newLoanTransaction);
            this.accountTransferRepository.save(transferTransaction);
        }
    }

    private void createLoanScheduleArchive(final Loan loan, final ScheduleGeneratorDTO scheduleGeneratorDTO) {
        createAndSaveLoanScheduleArchive(loan, scheduleGeneratorDTO);

    }

    private void regenerateScheduleOnDisbursement(final JsonCommand command, final Loan loan, final boolean recalculateSchedule,
            final ScheduleGeneratorDTO scheduleGeneratorDTO, final LocalDate nextPossibleRepaymentDate,
            final LocalDate rescheduledRepaymentDate) {
        final LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        BigDecimal emiAmount = command.bigDecimalValueOfParameterNamed(LoanApiConstants.emiAmountParameterName);
        loan.regenerateScheduleOnDisbursement(scheduleGeneratorDTO, recalculateSchedule, actualDisbursementDate, emiAmount,
                nextPossibleRepaymentDate, rescheduledRepaymentDate);
    }

    private List<LoanRepaymentScheduleInstallment> retrieveRepaymentScheduleFromModel(LoanScheduleModel model) {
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

    @Override
    public CommandProcessingResult creditBalanceRefund(Long loanId, JsonCommand command) {
        this.loanEventApiJsonValidator.validateNewRefundTransaction(command.json());
        this.excessRefundDirectCbrGuard.assertDirectCbrAllowed(loanId);

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");
        final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");
        final String noteText = command.stringValueOfParameterNamedAllowingNull("note");
        final String externalId = command.stringValueOfParameterNamedAllowingNull("externalId");

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("transactionAmount", command.stringValueOfParameterNamed("transactionAmount"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());

        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
        }
        if (StringUtils.isNotBlank(externalId)) {
            changes.put("externalId", externalId);
        }

        final CommandProcessingResultBuilder commandProcessingResultBuilder = this.loanAccountDomainService.creditBalanceRefund(loanId,
                transactionDate, transactionAmount, noteText, externalId);

        return commandProcessingResultBuilder //
                .withCommandId(command.commandId()).with(changes) //
                .build();

    }

    @Override
    public CommandProcessingResult runCloneJobForLoanPenalty(Long loanId) {
        Loan loan = this.loanAssembler.assembleFrom(loanId);
        addOverdueChargeToLoanAccountInArrears(loan.getId());
        return new CommandProcessingResultBuilder().withEntityId(loan.getId()) //
                .withLoanId(loanId).build();
    }

    @Override
    public CommandProcessingResult payOffLoan(Long loanId, JsonCommand command) {
        final boolean isRecoveryPayment = false;
        final boolean isPayOff = true;
        CommandProcessingResult result = this.makeLoanRepayment(LoanTransactionType.PAY_OFF, command.getLoanId(), command,
                isRecoveryPayment, isPayOff);
        return result;
    }

    @Override
    @Transactional
    public CommandProcessingResult makeLoanRefund(Long loanId, JsonCommand command) {

        this.loanEventApiJsonValidator.validateNewRefundTransaction(command.json());

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");

        // checkRefundDateIsAfterAtLeastOneRepayment(loanId, transactionDate);

        final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");
        checkIfLoanIsPaidInAdvance(loanId, transactionAmount);

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        changes.put("transactionAmount", command.stringValueOfParameterNamed("transactionAmount"));
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
        }

        final PaymentDetail paymentDetail = null;

        final CommandProcessingResultBuilder commandProcessingResultBuilder = new CommandProcessingResultBuilder();

        this.loanAccountDomainService.makeRefundForActiveLoan(loanId, commandProcessingResultBuilder, transactionDate, transactionAmount,
                paymentDetail, noteText, null);

        return commandProcessingResultBuilder.withCommandId(command.commandId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();

    }

    private void checkIfLoanIsPaidInAdvance(final Long loanId, final BigDecimal transactionAmount) {
        BigDecimal overpaid = this.loanReadPlatformService.retrieveTotalPaidInAdvance(loanId).getPaidInAdvance();

        if (overpaid == null || overpaid.compareTo(BigDecimal.ZERO) == 0 ? Boolean.TRUE
                : Boolean.FALSE || transactionAmount.floatValue() > overpaid.floatValue()) {
            if (overpaid == null) {
                overpaid = BigDecimal.ZERO;
            }
            throw new InvalidPaidInAdvanceAmountException(overpaid.toPlainString());
        }
    }

    private void recordReplay(final Loan loan, final ChangedTransactionDetail detail, final String trigger) {
        if (this.loanReplayNoteWriter != null) {
            this.loanReplayNoteWriter.record(loan, detail, trigger);
        }
    }

    private String fitTransactionNote(final String note) {
        if (StringUtils.isBlank(note)) {
            return "unknown";
        }
        return note.length() <= 1000 ? note : note.substring(0, 997) + "...";
    }

    private AppUser getAppUserIfPresent() {
        AppUser user = null;
        if (this.context != null) {
            user = this.context.getAuthenticatedUserIfPresent();
        }
        return user;
    }

    @Override
    @Transactional
    public CommandProcessingResult undoLastLoanDisbursal(Long loanId, JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        final LocalDate recalculateFromDate = loan.getLastRepaymentDate();
        validateIsMultiDisbursalLoanAndDisbursedMoreThanOneTranche(loan);
        checkClientOrGroupActive(loan);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanUndoLastDisbursalBusinessEvent(loan));

        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFromDate);

        this.loanScheduleHistoryWritePlatformService.archiveSupersededSchedule(loan, DateUtils.getBusinessLocalDate());
        final Map<String, Object> changes = loan.undoLastDisbursal(scheduleGeneratorDTO, existingTransactionIds,
                existingReversedTransactionIds, loan);
        if (!changes.isEmpty()) {
            saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
            String noteText = null;
            if (command.hasParameter("note")) {
                noteText = command.stringValueOfParameterNamed("note");
                if (StringUtils.isNotBlank(noteText)) {
                    final Note note = Note.loanNote(loan, noteText);
                    this.noteRepository.save(note);
                }
            }
            boolean isAccountTransfer = false;
            final Map<String, Object> accountingBridgeData = loan.deriveAccountingBridgeData(applicationCurrency.toData(),
                    existingTransactionIds, existingReversedTransactionIds, isAccountTransfer);
            journalEntryWritePlatformService.createJournalEntriesForLoan(accountingBridgeData);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanUndoLastDisbursalBusinessEvent(loan));
        }

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loan.getId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    @Override
    @Transactional
    public CommandProcessingResult forecloseLoan(final Long loanId, final JsonCommand command) {
        final String json = command.json();
        final JsonElement element = fromApiJsonHelper.parse(json);
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        final LocalDate transactionDate = this.fromApiJsonHelper.extractLocalDateNamed(LoanApiConstants.transactionDateParamName, element);
        this.loanEventApiJsonValidator.validateLoanForeclosure(command.json());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("transactionDate", transactionDate);

        String noteText = this.fromApiJsonHelper.extractStringNamed(LoanApiConstants.noteParamName, element);
        for (LoanDisbursementDetails loanDisbursementDetails : loan.getDisbursementDetails()) {
            if (!loanDisbursementDetails.expectedDisbursementDateAsLocalDate().isAfter(transactionDate)
                    && loanDisbursementDetails.actualDisbursementDate() == null) {
                final String defaultUserMessage = "The loan with undisbrsed tranche before foreclosure cannot be foreclosed.";
                throw new LoanForeclosureException("loan.with.undisbursed.tranche.before.foreclosure.cannot.be.foreclosured",
                        defaultUserMessage, transactionDate);
            }
        }
        this.loanScheduleHistoryWritePlatformService.archiveForeclosedSchedule(loan, transactionDate);

        final Map<String, Object> modifications = this.loanAccountDomainService.foreCloseLoan(loan, transactionDate, noteText, false);
        changes.putAll(modifications);

        final CommandProcessingResultBuilder commandProcessingResultBuilder = new CommandProcessingResultBuilder();
        return commandProcessingResultBuilder.withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    @Override
    @Transactional
    public CommandProcessingResult disbursePreApproval(Long loanId, JsonCommand command) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        loan.alignUndisbursedTranchesToApprovedPrincipal();
        this.thirdPartySupplierDisbursementGuard.assertPartnerInstructionReceivedBeforeStaffDisbursement(loan);
        final LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        final Map<String, Object> entityChanges = new LinkedHashMap<>();
        this.entityDisbursementDefaultsService.applyDisbursementDefaults(loan, actualDisbursementDate, command, entityChanges);
        final AppUser currentUser = getAppUserIfPresent();
        this.thirdPartySupplierDisbursementGuard.assertManualRecipientEditAllowed(loan, command, currentUser);

        // Update disbursement details
        if (!loan.isMultiDisburmentLoan()
                && this.thirdPartySupplierDisbursementGuard.allowsManualRecipientEdit(loan, currentUser)) {
            final String mfiCode = command.stringValueOfParameterNamed(LoanApiConstants.mfiCodeParameterName);
            final String clientPhoneNumber = command.stringValueOfParameterNamed("clientPhoneNumber");
            final String clientBankName = command.stringValueOfParameterNamed("clientBankName");
            final String clientAccountNumber = command.stringValueOfParameterNamed("clientAccountNumber");
            final String beneficiaryName = command.stringValueOfParameterNamed(LoanApiConstants.beneficiaryNameParameterName);
            final String disbursementTypeRaw = command.stringValueOfParameterNamed(LoanApiConstants.disbursementTypeParameterName);
            String disbursementType = StringUtils.upperCase(StringUtils.trimToNull(disbursementTypeRaw));
            final Long paymentTypeId = command.longValueOfParameterNamed("paymentTypeId");
            PaymentType paymentType = null;
            if (paymentTypeId != null) {
                paymentType = this.paymentTypeRepositoryWrapper.findOneWithNotFoundDetection(paymentTypeId);
            }
            BigDecimal fxRate = null;
            BigDecimal usdAmount = null;
            String fxSource = null;
            final boolean isSouthSudanSsp = isSouthSudanLoan(loan) && "SSP".equalsIgnoreCase(loan.getPrincpal().getCurrencyCode());
            LocalDateTime fxTimestamp = null;

            final boolean isVendorDisbursement = LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType);

            if (isSouthSudanSsp && LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType)) {
                final LocalDate disbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");

                BigDecimal fetchedFxRate = null;
                LocalDateTime fetchedFxTimestamp = null;
                if (disbursementDate != null) {
                    fetchedFxRate = this.readWriteNonCoreDataService.getFxRateForDate("Fx_rate", loan.getOfficeId(), disbursementDate);
                    fetchedFxTimestamp = this.readWriteNonCoreDataService.getFxTimestampForDate("Fx_rate", loan.getOfficeId(),
                            disbursementDate);
                }

                // FX Rate Handling: Prefer backend fetched rate, but allow manual override from API
                final BigDecimal manualFxRate = command.bigDecimalValueOfParameterNamed(LoanApiConstants.fxRateParameterName);
                if (manualFxRate != null) {
                    fxRate = manualFxRate;
                    fxTimestamp = DateUtils.getLocalDateTimeOfTenant(); // Use current time for manual override
                    fxSource = "MANUAL_ENTRY";
                } else {
                    fxRate = fetchedFxRate;
                    fxTimestamp = fetchedFxTimestamp;
                    fxSource = "CBS_DAILY_RATE";
                }

                if (fxRate != null && fxRate.compareTo(BigDecimal.ZERO) > 0) {
                    usdAmount = loan.getPrincpal().getAmount().divide(fxRate, 6, RoundingMode.HALF_UP);
                }
            }

            // ------------------------------
            // 1. FIND EXISTING DETAIL
            // ------------------------------

            LoanDisbursementDetails disbursementDetail = loan.getDisbursementDetails().stream().findFirst().orElse(null);
            final SupplierDisbursementSnapshot recipientSnapshotBeforeUpdate = SupplierDisbursementSnapshot.from(disbursementDetail);
            Integer normalizedPaymentTo = disbursementDetail != null ? disbursementDetail.getPaymentTo() : null;
            if (StringUtils.isNotBlank(disbursementType)) {
                normalizedPaymentTo = LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType)
                        ? LoanDisbursementDetails.PaymentToType.SUPPLIER.getValue()
                        : LoanDisbursementDetails.PaymentToType.CLIENT.getValue();
            } else if (normalizedPaymentTo != null) {
                final LoanDisbursementDetails.DisbursementType derivedType = LoanDisbursementDetails.DisbursementType
                        .fromPaymentTo(normalizedPaymentTo);
                if (derivedType != null) {
                    disbursementType = derivedType.name();
                }
            }

            // ------------------------------
            // 2. UPDATE PROPERTIES (ALWAYS)
            // ------------------------------
            if (disbursementDetail != null) {
                if (paymentType != null) {
                    disbursementDetail.setPaymentType(paymentType);
                }
                if (StringUtils.isNotBlank(clientAccountNumber)) {
                    disbursementDetail.setClientAccountNumber(clientAccountNumber);
                }
                if (StringUtils.isNotBlank(clientPhoneNumber)) {
                    disbursementDetail.setClientPhoneNumber(clientPhoneNumber);
                }
                if (StringUtils.isNotBlank(clientBankName)) {
                    disbursementDetail.setClientBankName(clientBankName);
                }
                if (StringUtils.isNotBlank(beneficiaryName)) {
                    disbursementDetail.setBeneficiaryName(beneficiaryName);
                }
                if (normalizedPaymentTo != null) {
                    disbursementDetail.setPaymentTo(normalizedPaymentTo);
                }
                if (StringUtils.isNotBlank(disbursementType)) {
                    disbursementDetail.setDisbursementType(disbursementType);
                } else if (Objects.equals(normalizedPaymentTo, LoanDisbursementDetails.PaymentToType.SUPPLIER.getValue())
                        || isVendorDisbursement) {
                    disbursementDetail.setDisbursementType(LoanDisbursementDetails.DisbursementType.VENDOR.name());
                } else {
                    disbursementDetail.setDisbursementType(LoanDisbursementDetails.DisbursementType.CLIENT.name());
                }
                if (fxRate != null) {
                    disbursementDetail.setFxRate(fxRate);
                }
                if (usdAmount != null) {
                    disbursementDetail.setUsdAmount(usdAmount);
                }
                if (StringUtils.isNotBlank(fxSource)) {
                    disbursementDetail.setFxSource(fxSource);
                }
                if (fxTimestamp != null) {
                    disbursementDetail.setFxTimestamp(fxTimestamp);
                }
                disbursementDetail.applyMfiCodeIfProvided(mfiCode);
                if (this.thirdPartySupplierDisbursementGuard.isThirdPartyDisbursementProduct(loan)) {
                    this.supplierDisbursementAuditService.recordChange(loan, disbursementDetail, recipientSnapshotBeforeUpdate,
                            SupplierDisbursementSnapshot.from(disbursementDetail),
                            SupplierDisbursementAuditService.CHANGE_SOURCE_MANUAL_OVERRIDE, currentUser);
                }
            }
        }

        loan.handleDisbursementPreApprovalRequest();
        this.saveLoanWithDataIntegrityViolationChecks(loan);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loan.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .build();
    }

    @Override
    @Transactional
    public CommandProcessingResult disburseRequestLoan(Long loanId, JsonCommand command) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        loan.alignUndisbursedTranchesToApprovedPrincipal();
        validateTrancheManualReviewAllowsDisbursement(loan);
        this.thirdPartySupplierDisbursementGuard.assertPartnerInstructionReceivedBeforeStaffDisbursement(loan);
        final LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        final Map<String, Object> entityChanges = new LinkedHashMap<>();
        this.entityDisbursementDefaultsService.applyDisbursementDefaults(loan, actualDisbursementDate, command, entityChanges);
        final AppUser currentUser = getAppUserIfPresent();
        this.thirdPartySupplierDisbursementGuard.assertManualRecipientEditAllowed(loan, command, currentUser);
        if (!loan.isMultiDisburmentLoan()) {
            if (loan.getDisbursementDetails().get(0).getPaymentType().isCashPayment()) {
                return disburseLoan(loanId, command, false, false);
            }

            if (this.thirdPartySupplierDisbursementGuard.allowsManualRecipientEdit(loan, currentUser)) {
                // Update disbursement details
                final String clientPhoneNumber = command.stringValueOfParameterNamed("clientPhoneNumber");
                final String clientBankName = command.stringValueOfParameterNamed("clientBankName");
                final String clientAccountNumber = command.stringValueOfParameterNamed("clientAccountNumber");
                final String beneficiaryName = command.stringValueOfParameterNamed(LoanApiConstants.beneficiaryNameParameterName);
                final String disbursementTypeRaw = command.stringValueOfParameterNamed(LoanApiConstants.disbursementTypeParameterName);
                String disbursementType = StringUtils.upperCase(StringUtils.trimToNull(disbursementTypeRaw));
                final Long paymentTypeId = command.longValueOfParameterNamed("paymentTypeId");
                PaymentType paymentType = null;
                if (paymentTypeId != null) {
                    paymentType = this.paymentTypeRepositoryWrapper.findOneWithNotFoundDetection(paymentTypeId);
                }
                BigDecimal fxRate = null;
                BigDecimal usdAmount = null;
                String fxSource = null;
                final boolean isSouthSudanSsp = isSouthSudanLoan(loan) && "SSP".equalsIgnoreCase(loan.getPrincpal().getCurrencyCode());
                LocalDateTime fxTimestamp = null;

                final boolean isVendorDisbursement = LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType);

                if (isSouthSudanSsp && LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType)) {
                    final LocalDate disbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");

                    BigDecimal fetchedFxRate = null;
                    LocalDateTime fetchedFxTimestamp = null;
                    if (disbursementDate != null) {
                        fetchedFxRate = this.readWriteNonCoreDataService.getFxRateForDate("Fx_rate", loan.getOfficeId(), disbursementDate);
                        fetchedFxTimestamp = this.readWriteNonCoreDataService.getFxTimestampForDate("Fx_rate", loan.getOfficeId(),
                                disbursementDate);
                    }

                    // FX Rate Handling: Prefer backend fetched rate, but allow manual override from API
                    final BigDecimal manualFxRate = command.bigDecimalValueOfParameterNamed(LoanApiConstants.fxRateParameterName);
                    if (manualFxRate != null) {
                        fxRate = manualFxRate;
                        fxTimestamp = DateUtils.getLocalDateTimeOfTenant(); // Use current time for manual override
                        fxSource = "MANUAL_ENTRY";
                    } else {
                        fxRate = fetchedFxRate;
                        fxTimestamp = fetchedFxTimestamp;
                        fxSource = "CBS_DAILY_RATE";
                    }

                    if (fxRate != null && fxRate.compareTo(BigDecimal.ZERO) > 0) {
                        usdAmount = loan.getPrincpal().getAmount().divide(fxRate, 6, RoundingMode.HALF_UP);
                    }
                }

                // ------------------------------
                // 1. FIND EXISTING DETAIL
                // ------------------------------

                LoanDisbursementDetails disbursementDetail = loan.getDisbursementDetails().stream().findFirst().orElse(null);
                final SupplierDisbursementSnapshot recipientSnapshotBeforeUpdate = SupplierDisbursementSnapshot.from(disbursementDetail);
                Integer normalizedPaymentTo = disbursementDetail != null ? disbursementDetail.getPaymentTo() : null;
                if (StringUtils.isNotBlank(disbursementType)) {
                    normalizedPaymentTo = LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementType)
                            ? LoanDisbursementDetails.PaymentToType.SUPPLIER.getValue()
                            : LoanDisbursementDetails.PaymentToType.CLIENT.getValue();
                } else if (normalizedPaymentTo != null) {
                    final LoanDisbursementDetails.DisbursementType derivedType = LoanDisbursementDetails.DisbursementType
                            .fromPaymentTo(normalizedPaymentTo);
                    if (derivedType != null) {
                        disbursementType = derivedType.name();
                    }
                }

                // ------------------------------
                // 2. UPDATE PROPERTIES (ALWAYS)
                // ------------------------------
                if (disbursementDetail != null) {
                    if (paymentType != null) {
                        disbursementDetail.setPaymentType(paymentType);
                    }
                    if (StringUtils.isNotBlank(clientAccountNumber)) {
                        disbursementDetail.setClientAccountNumber(clientAccountNumber);
                    }
                    if (StringUtils.isNotBlank(clientPhoneNumber)) {
                        disbursementDetail.setClientPhoneNumber(clientPhoneNumber);
                    }
                    if (StringUtils.isNotBlank(clientBankName)) {
                        disbursementDetail.setClientBankName(clientBankName);
                    }
                    if (StringUtils.isNotBlank(beneficiaryName)) {
                        disbursementDetail.setBeneficiaryName(beneficiaryName);
                    }
                    if (normalizedPaymentTo != null) {
                        disbursementDetail.setPaymentTo(normalizedPaymentTo);
                    }
                    if (StringUtils.isNotBlank(disbursementType)) {
                        disbursementDetail.setDisbursementType(disbursementType);
                    } else if (Objects.equals(normalizedPaymentTo, LoanDisbursementDetails.PaymentToType.SUPPLIER.getValue())
                            || isVendorDisbursement) {
                        disbursementDetail.setDisbursementType(LoanDisbursementDetails.DisbursementType.VENDOR.name());
                    } else {
                        disbursementDetail.setDisbursementType(LoanDisbursementDetails.DisbursementType.CLIENT.name());
                    }
                    if (fxRate != null) {
                        disbursementDetail.setFxRate(fxRate);
                    }
                    if (usdAmount != null) {
                        disbursementDetail.setUsdAmount(usdAmount);
                    }
                    if (StringUtils.isNotBlank(fxSource)) {
                        disbursementDetail.setFxSource(fxSource);
                    }
                    if (fxTimestamp != null) {
                        disbursementDetail.setFxTimestamp(fxTimestamp);
                    }
                    if (this.thirdPartySupplierDisbursementGuard.isThirdPartyDisbursementProduct(loan)) {
                        this.supplierDisbursementAuditService.recordChange(loan, disbursementDetail, recipientSnapshotBeforeUpdate,
                                SupplierDisbursementSnapshot.from(disbursementDetail),
                                SupplierDisbursementAuditService.CHANGE_SOURCE_MANUAL_OVERRIDE, currentUser);
                    }
                }

            }

        }

        // Non-cash payments are sent to the integration for both single and
        // multi-disbursement loans. The integration service selects the next
        // undisbursed tranche and sends its net payment instruction.
        final LoanDisbursementDetails postingDetail = loan.getNextUndisbursedDisbursementDetail();
        this.loanEventApiJsonValidator.resolveDisbursementPaymentMfiCode(command.parameterExists(LoanApiConstants.mfiCodeParameterName),
                command.stringValueOfParameterNamed(LoanApiConstants.mfiCodeParameterName),
                postingDetail == null ? null : postingDetail.getMfiCode());
        final String transactionReference = this.disbursementRequestService.disburseRequestLoan(loan, command);
        loan.handleDisbursementRequest();
        this.saveLoanWithDataIntegrityViolationChecks(loan);
        final Map<String, Object> responseChanges = new HashMap<>();
        responseChanges.put("userMessageGlobalisationCode", "label.message.paymenthub.disbursement.request.success");
        responseChanges.put("defaultUserMessage", "Disbursement request sent to the Payment Hub successfully.");
        responseChanges.put("transactionReference", transactionReference);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(loan.getId())
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(responseChanges).build();
    }

    private boolean isSouthSudanLoan(final Loan loan) {
        final LoanDueDiligenceInfo loanDueDiligenceInfo = this.loanDueDiligenceInfoRepository
                .findLoanDueDiligenceInfoByLoanId(loan.getId());
        if (loanDueDiligenceInfo != null && loanDueDiligenceInfo.getCountry() != null
                && StringUtils.isNotBlank(loanDueDiligenceInfo.getCountry().label())) {
            return "SOUTH SUDAN".equalsIgnoreCase(StringUtils.normalizeSpace(loanDueDiligenceInfo.getCountry().label()));
        }
        return "SSP".equalsIgnoreCase(loan.getPrincpal().getCurrencyCode());
    }

    /**
     * A subsequent tranche stuck in manual review or expired cannot be released until a reviewer
     * extends the deadline or cancels the remaining commitment.
     */
    private void validateTrancheManualReviewAllowsDisbursement(final Loan loan) {
        if (loan == null || !loan.isMultiDisburmentLoan() || loan.getNextUndisbursedDisbursementDetail() == null) {
            return;
        }
        final boolean hasDisbursed = loan.getDisbursementDetails() != null
                && loan.getDisbursementDetails().stream().anyMatch(detail -> detail.actualDisbursementDate() != null);
        if (!hasDisbursed) {
            return;
        }
        final Integer raw = loan.getLoanSubStatus();
        if (raw == null) {
            return;
        }
        final LoanSubStatus status = LoanSubStatus.fromInt(raw);
        if (status == LoanSubStatus.REQUIRES_REVIEW || status == LoanSubStatus.EXPIRED
                || status == LoanSubStatus.TRANCHE_RESCHEDULED || status == LoanSubStatus.TRANCHE_CANCELLED) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.tranche.manual.review.blocks.disbursement",
                    "This loan is in manual review. Extend the deadline, reschedule, or cancel the undisbursed tranche before disbursing.");
        }
    }

    @Override
    @Transactional
    public CommandProcessingResult rejectDisbursement(final Long loanId, final JsonCommand command) {

        this.fromApiJsonDeserializer.validateForRejectDisbursement(command.json());
        final String noteText = command.stringValueOfParameterNamed("note").trim();

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);

        loan.setLoanSubStatus(null);

        final Map<String, Object> changes = loan.undoApproval(defaultLoanLifecycleStateMachine());
        if (!changes.isEmpty()) {

            // Match undoApplicationApproval: restore schedule/net disbursal when approved amount was reduced (e.g. Final IC).
            if (changes.containsKey(LoanApiConstants.approvedLoanAmountParameterName)
                    || changes.containsKey(LoanApiConstants.disbursementPrincipalParameterName)) {
                final ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, null);
                loan.regenerateRepaymentSchedule(scheduleGeneratorDTO);
            }
            loan.adjustNetDisbursalAmount(loan.getProposedPrincipal());
            // Final IC may have synced the single undisbursed tranche down; realign to restored approved/proposed.
            loan.alignUndisbursedTranchesToApprovedPrincipal();
            alignLoanStageToDecisionRecord(loan, changes);

            this.noteRepository.save(Note.loanNote(loan, noteText));

            saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanUndoApprovalBusinessEvent(loan));
        }

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loan.getId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();

    }

    /**
     * Rejecting a disbursement returns the loan to pending approval. The stage on {@code m_loan_decision} is the
     * stage for that return, so {@code m_loan.loan_decision_state} is set to the same value. Previous and next stage
     * columns are left as they are.
     */
    private void alignLoanStageToDecisionRecord(final Loan loan, final Map<String, Object> changes) {
        final LoanDecision loanDecision = this.loanDecisionRepository.findLoanDecisionByLoanId(loan.getId());
        if (loanDecision == null || loanDecision.getLoanDecisionState() == null) {
            return;
        }
        final Integer decisionState = loanDecision.getLoanDecisionState();
        if (decisionState.equals(loan.getLoanDecisionState())) {
            return;
        }
        loan.setLoanDecisionState(decisionState);
        changes.put("loanDecisionState", decisionState);
    }

    @Override
    @Transactional
    public CommandProcessingResult editDisbursementCharge(final Long loanId, final Long transactionId, final JsonCommand command) {
        final Long loanChargeId = command.longValueOfParameterNamed("loanChargeId");
        return editDisbursementChargeAtDisbursement(loanId, transactionId, loanChargeId, command, false);
    }

    private CommandProcessingResult editDisbursementChargeAtDisbursement(final Long loanId, final Long transactionId,
            final Long loanChargeId, final JsonCommand command, final boolean returnLoanChargeAsEntity) {
        final AppUser currentUser = getAppUserIfPresent();
        final BigDecimal newAmount = command.bigDecimalValueOfParameterNamed("amount");
        final LocalDate newTransactionDate = command.localDateValueOfParameterNamed("transactionDate");
        final String noteText = getDisbursementChargeAdjustmentNote(command);
        final String txnExternalId = StringUtils.trimToNull(command.stringValueOfParameterNamedAllowingNull("externalId"));
        if (loanChargeId == null) {
            throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.loan.charge.id.required",
                    "The loanChargeId is required to edit disbursement charge payment at disbursement.", "loanChargeId");
        }

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        validateLoanCanEditDisbursementChargeAdjustment(loan);

        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);
        validateEditableDisbursementCharge(loanCharge);
        validateDisbursementChargeAdjustmentAmountDoesNotExceedPrincipal(loan, loanCharge, newAmount);

        final LoanTransaction originalTransaction = findActiveDisbursementChargeTransaction(loan, loanCharge, transactionId);

        if (this.accountTransfersReadPlatformService.isAccountTransfer(originalTransaction.getId(), PortfolioAccountType.LOAN)) {
            throw new PlatformServiceUnavailableException("error.msg.loan.transfer.transaction.update.not.allowed",
                    "Loan transaction:" + originalTransaction.getId() + " update not allowed as it involves in account transfer",
                    originalTransaction.getId());
        }

        validateDisbursementChargeAdjustmentDate(loan, loanCharge, newTransactionDate);

        LoanChargePaidBy selectedChargePaidBy = findChargePaidBy(originalTransaction, loanChargeId);
        final BigDecimal previousLoanChargeAmount = loanCharge.getAmount(loan.getCurrency()).getAmount();
        final BigDecimal previousAmount = previousLoanChargeAmount;
        final BigDecimal customerOutstandingBeforeCorrection = loan.getSummary() == null ? null : loan.getSummary().getTotalOutstanding();
        final BigDecimal paidAtDisbursementAmount = derivePaidAtDisbursementAmount(loan, originalTransaction);
        final DisbursementChargeAdjustmentAllocation allocation = DisbursementChargeAdjustmentAllocation.from(previousAmount, newAmount,
                paidAtDisbursementAmount);
        final BigDecimal previousFeePaidPortion = allocation.previousFeePaidPortion();
        final BigDecimal previousFeeOutstandingPortion = allocation.previousFeeOutstandingPortion();
        final BigDecimal previousOverpaymentPortion = allocation.previousOverpaymentPortion();
        final BigDecimal feePaidPortion = allocation.feePaidPortion();
        final BigDecimal feeOutstandingPortion = allocation.feeOutstandingPortion();
        final BigDecimal chargeCustomerBalanceIncrease = allocation.customerBalanceIncrease();
        final BigDecimal chargeCustomerBalanceDecrease = allocation.customerBalanceDecrease();
        final BigDecimal chargeCustomerCreditPortion = deriveDisbursementChargeCustomerCreditPortion(chargeCustomerBalanceDecrease,
                customerOutstandingBeforeCorrection);
        final BigDecimal repaymentAtDisbursementOverpaymentPortion = BigDecimal.ZERO;
        final BigDecimal currentFeePaidPortion = selectedChargePaidBy == null ? BigDecimal.ZERO : selectedChargePaidBy.getAmount();
        final BigDecimal currentOverpaymentPortion = originalTransaction.getOverPaymentPortion(loan.getCurrency()).getAmount();
        boolean chargePaidByBackfilled = false;
        if (selectedChargePaidBy == null) {
            chargePaidByBackfilled = true;
        }
        final LocalDate originalTransactionDate = originalTransaction.getTransactionDate();
        final PaymentDetail previousPaymentDetail = originalTransaction.getPaymentDetail();
        final Long previousPaymentDetailId = previousPaymentDetail == null ? null : previousPaymentDetail.getId();
        final Long previousPaymentTypeId = paymentTypeId(previousPaymentDetail);
        final String previousPaymentTypeName = paymentTypeName(previousPaymentDetail);
        final boolean paymentTypeChangeRequested = command.parameterExists("paymentTypeId");
        final Long requestedPaymentTypeId = paymentTypeChangeRequested ? command.longValueOfParameterNamed("paymentTypeId") : null;
        final boolean paymentTypeValueChanged = paymentTypeChangeRequested
                && !Objects.equals(requestedPaymentTypeId, previousPaymentTypeId);
        final boolean paymentDetailFieldsChangeRequested = paymentDetailFieldsChangeRequested(command);
        final boolean paymentDetailChangeRequested = paymentTypeValueChanged || paymentDetailFieldsChangeRequested;
        final boolean incomeGlChangeRequested = command.parameterExists("glAccountId");

        if (StringUtils.isNotBlank(txnExternalId) && txnExternalId.equals(originalTransaction.getExternalId())) {
            throwTransactionValidationError("error.msg.loan.transaction.external.id.same.as.original",
                    "The corrected transaction externalId must be different from the original transaction externalId.", "externalId",
                    txnExternalId);
        }

        final boolean originalDateClosed = isDateInClosedAccountingPeriod(loan, originalTransactionDate);
        final boolean transactionDateChanged = !newTransactionDate.isEqual(originalTransactionDate);

        // When the charge (or the requested new date) falls in a closed accounting period, flag the correcting
        // GL entries with a correction date in the open period instead of blocking the edit. The journal entry
        // date stays on the loan transaction date. Mirrors the recovery-payment correction flow
        // (resolveCorrectionDate / CGLT-530) and requires the corrections-in-closed-period global configuration
        // to be enabled. resolveCorrectionDate returns null when neither date is in a closed period and rejects a
        // client-supplied correctionDate for open-period edits.
        final LocalDate suppliedCorrectionDate = command.parameterExists("correctionDate")
                ? command.localDateValueOfParameterNamed("correctionDate")
                : null;
        final LocalDate closedPeriodAnchor = originalDateClosed ? originalTransactionDate : newTransactionDate;
        final LocalDate correctionDate = resolveCorrectionDate(loan, closedPeriodAnchor, suppliedCorrectionDate);

        final BigDecimal amountDelta = newAmount.subtract(previousAmount);
        final boolean amountChanged = amountDelta.compareTo(BigDecimal.ZERO) != 0;

        final Optional<LoanDisbursementChargeAdjustmentAudit> latestChargeEditAudit = this.loanDisbursementChargeAdjustmentAuditRepository
                .findTopByLoanChargeIdOrderByAdjustedOnDateDescIdDesc(loanChargeId);
        final JournalEntry activeCreditEntry = findActiveCreditEntry(loan, originalTransaction, null);
        final GLAccount previousIncomeGlAccount = latestChargeEditAudit.map(LoanDisbursementChargeAdjustmentAudit::getNewIncomeGlAccountId)
                .map(this::findGlAccountById).orElse(activeCreditEntry == null ? null : activeCreditEntry.getGlAccount());
        final GLAccount configuredChargeIncomeGlAccount = findConfiguredChargeIncomeGlAccount(loan, loanCharge);
        final GLAccount requestedChargeIncomeGlAccount = incomeGlChangeRequested
                ? findGlAccountById(command.longValueOfParameterNamed("glAccountId"))
                : null;
        final GLAccount replacementIncomeGlAccount = configuredChargeIncomeGlAccount == null ? previousIncomeGlAccount
                : configuredChargeIncomeGlAccount;
        final GLAccount newIncomeGlAccount = requestedChargeIncomeGlAccount != null ? requestedChargeIncomeGlAccount
                : replacementIncomeGlAccount;
        final GLAccount previousFundSourceGlAccount = latestChargeEditAudit
                .map(LoanDisbursementChargeAdjustmentAudit::getNewFundSourceGlAccountId).map(this::findGlAccountById)
                .orElse(findPreviousFundSourceGlAccount(loan, originalTransaction, previousPaymentTypeId));
        final boolean paidAtDisbursementAmountPresent = paidAtDisbursementAmount.compareTo(BigDecimal.ZERO) > 0;
        final GLAccount requestedFundSourceGlAccount = paymentTypeValueChanged && paidAtDisbursementAmountPresent
                ? findFundSourceGlAccountForPaymentType(loan, requestedPaymentTypeId)
                : previousFundSourceGlAccount;
        final boolean fundSourceReclassificationNeeded = paymentTypeValueChanged && paidAtDisbursementAmountPresent
                && !sameGlAccount(previousFundSourceGlAccount, requestedFundSourceGlAccount);
        final boolean externalIdChanged = StringUtils.isNotBlank(txnExternalId)
                && !txnExternalId.equals(originalTransaction.getExternalId());
        final boolean transactionDateChangeCountsAsAdjustment = transactionDateChanged;
        final boolean disbursementPaymentMetadataChanged = paymentDetailChangeRequested || transactionDateChanged || externalIdChanged;
        final boolean amountOnlyChargeAdjustment = amountChanged && !disbursementPaymentMetadataChanged;
        final boolean allocationChangeNeeded = paidAtDisbursementAmountPresent && !amountOnlyChargeAdjustment
                && (selectedChargePaidBy == null || originalTransaction.isReversed()
                        || !sameMonetaryAmount(currentFeePaidPortion, feePaidPortion)
                        || !sameMonetaryAmount(currentOverpaymentPortion, repaymentAtDisbursementOverpaymentPortion));
        final boolean paymentTransactionCorrectionNeeded = paidAtDisbursementAmountPresent
                && (paymentDetailChangeRequested || transactionDateChanged || externalIdChanged || allocationChangeNeeded);
        final BigDecimal paidIncomeReclassificationPortion = allocation.paidIncomeReclassificationPortion();
        final BigDecimal outstandingIncomeReclassificationPortion = allocation.outstandingIncomeReclassificationPortion();
        final GLAccount paidIncomeReclassificationSourceGlAccount = paymentTransactionCorrectionNeeded ? replacementIncomeGlAccount
                : previousIncomeGlAccount == null ? replacementIncomeGlAccount : previousIncomeGlAccount;
        final boolean paidIncomeGlReclassificationNeeded = paidIncomeReclassificationPortion.compareTo(BigDecimal.ZERO) > 0
                && !sameGlAccount(paidIncomeReclassificationSourceGlAccount, newIncomeGlAccount);
        final boolean outstandingIncomeGlReclassificationNeeded = outstandingIncomeReclassificationPortion.compareTo(BigDecimal.ZERO) > 0
                && !sameGlAccount(previousIncomeGlAccount, newIncomeGlAccount);
        final boolean incomeGlReclassificationNeeded = paidIncomeGlReclassificationNeeded || outstandingIncomeGlReclassificationNeeded;
        if (!amountChanged && !fundSourceReclassificationNeeded && !incomeGlReclassificationNeeded && !paymentTypeValueChanged
                && !paymentDetailFieldsChangeRequested && !externalIdChanged && !transactionDateChangeCountsAsAdjustment) {
            throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.no.changes",
                    "No disbursement charge adjustment was made. Change the amount, payment type/account, GL account, date, or reference before submitting.",
                    "amount", newAmount);
        }

        businessEventNotifierService.notifyPreBusinessEvent(
                new LoanAdjustTransactionBusinessEvent(new LoanAdjustTransactionBusinessEvent.Data(originalTransaction)));

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("loanChargeId", loanChargeId);
        changes.put("previousAmount", previousAmount);
        changes.put("previousLoanChargeAmount", previousLoanChargeAmount);
        changes.put("amount", newAmount);
        changes.put("amountDelta", amountDelta);
        changes.put("paidAtDisbursementAmount", paidAtDisbursementAmount);
        changes.put("previousFeePaidPortion", previousFeePaidPortion);
        changes.put("previousFeeOutstandingPortion", previousFeeOutstandingPortion);
        changes.put("previousOverpaymentPortion", previousOverpaymentPortion);
        changes.put("feePaidPortion", feePaidPortion);
        changes.put("feeOutstandingPortion", feeOutstandingPortion);
        changes.put("chargeFeeReceivableIncrease", allocation.feeReceivableIncrease());
        changes.put("chargeFeeReceivableDecrease", allocation.feeReceivableDecrease());
        changes.put("overpaymentPortion", chargeCustomerCreditPortion);
        changes.put("paymentTransactionCorrectionNeeded", paymentTransactionCorrectionNeeded);
        changes.put("previousTransactionDate", originalTransactionDate);
        changes.put("transactionDate", command.stringValueOfParameterNamed("transactionDate"));
        if (correctionDate != null) {
            changes.put("correctionDate", correctionDate.toString());
        }
        changes.put("locale", command.locale());
        changes.put("dateFormat", command.dateFormat());
        changes.put("previousExternalId", originalTransaction.getExternalId());
        changes.put("previousPaymentTypeId", previousPaymentTypeId);
        changes.put("previousPaymentTypeName", previousPaymentTypeName);
        if (chargePaidByBackfilled) {
            changes.put("loanChargePaidByBackfilled", true);
        }
        if (command.parameterExists("externalId")) {
            changes.put("externalId", txnExternalId);
        }
        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
        }
        changes.put("changedByUserId", currentUser.getId());
        changes.put("changedByUsername", currentUser.getUsername());
        changes.put("changedOnDateTime", DateUtils.getOffsetDateTimeOfTenant().toString());

        PaymentDetail newPaymentDetail = previousPaymentDetail;
        Long newPaymentDetailId = previousPaymentDetailId;
        Long newPaymentTypeId = previousPaymentTypeId;
        String newPaymentTypeName = previousPaymentTypeName;
        GLAccount newFundSourceGlAccount = previousFundSourceGlAccount;

        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());

        if (paymentDetailChangeRequested && !paidAtDisbursementAmountPresent) {
            throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.payment.type.no.paid.amount",
                    "Payment type/account can only be changed when an amount was paid at disbursement.", "paymentTypeId");
        }

        if (paymentDetailChangeRequested) {
            if (!paymentTypeChangeRequested) {
                throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.payment.type.required",
                        "A valid payment type is required when changing the disbursement charge payment details.", "paymentTypeId");
            }
            newPaymentDetail = this.paymentDetailWritePlatformService.createAndPersistPaymentDetail(command, changes);
            if (newPaymentDetail == null || newPaymentDetail.getPaymentType() == null) {
                throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.payment.type.required",
                        "A valid payment type is required when changing the disbursement charge payment account.", "paymentTypeId");
            }
            newPaymentDetailId = newPaymentDetail.getId();
            newPaymentTypeId = newPaymentDetail.getPaymentType().getId();
            newPaymentTypeName = newPaymentDetail.getPaymentType().getPaymentName();
            newFundSourceGlAccount = requestedFundSourceGlAccount;
            changes.put("paymentTypeId", newPaymentTypeId);
            changes.put("paymentTypeName", newPaymentTypeName);
            changes.put("previousFundSourceGlAccountId", glAccountId(previousFundSourceGlAccount));
            changes.put("newFundSourceGlAccountId", glAccountId(newFundSourceGlAccount));
        }

        if (paymentTypeValueChanged && paidAtDisbursementAmountPresent && previousFundSourceGlAccount == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.previous.fund.source.gl.not.found",
                    "No active fund source journal entry or payment type mapping found for repayment-at-disbursement transaction: "
                            + originalTransaction.getId(),
                    originalTransaction.getId());
        }

        if (incomeGlReclassificationNeeded) {
            if ((paidIncomeGlReclassificationNeeded && paidIncomeReclassificationSourceGlAccount == null)
                    || (outstandingIncomeGlReclassificationNeeded && previousIncomeGlAccount == null) || newIncomeGlAccount == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.income.gl.not.found",
                        "Charge income GL account mapping could not be resolved for loan product: " + loan.productId(), loan.productId());
            }
        }

        LoanTransaction amountAdjustmentTransaction = null;
        if (amountChanged && allocation.requiresAmountAdjustmentTransaction()) {
            final BigDecimal customerBalanceAdjustmentAmount = allocation.amountAdjustmentTransactionAmount();
            amountAdjustmentTransaction = LoanTransaction.disbursementChargeAdjustment(loan, loan.getOffice(),
                    Money.of(loan.getCurrency(), customerBalanceAdjustmentAmount), newTransactionDate,
                    amountDelta.compareTo(BigDecimal.ZERO) < 0);
            amountAdjustmentTransaction.updateLoan(loan);
            amountAdjustmentTransaction.setOriginalTransactionId(originalTransaction.getId());
            amountAdjustmentTransaction.setCorrectionDate(correctionDate != null ? correctionDate : DateUtils.getBusinessLocalDate());
            loan.addLoanTransaction(amountAdjustmentTransaction);
            this.loanTransactionRepository.saveAndFlush(amountAdjustmentTransaction);
            changes.put("chargeAmountAdjustmentTransactionId", amountAdjustmentTransaction.getId());
        }

        boolean originalTransactionReversed = false;
        LoanTransaction replacementTransaction = null;
        if (paymentTransactionCorrectionNeeded && originalTransaction.isNotReversed()) {
            if (correctionDate != null) {
                // Redirect the reversal of the closed-period repayment-at-disbursement entries into the open period.
                originalTransaction.setCorrectionDate(correctionDate);
            }
            originalTransaction.reverse();
            originalTransactionReversed = true;
            originalTransaction.manuallyAdjustedOrReversed();
            this.loanTransactionRepository.saveAndFlush(originalTransaction);
        }
        if (paymentTransactionCorrectionNeeded) {
            final Money adjustedPaymentAmount = Money.of(loan.getCurrency(), paidAtDisbursementAmount);
            replacementTransaction = LoanTransaction.repaymentAtDisbursement(loan.getOffice(), adjustedPaymentAmount, newPaymentDetail,
                    newTransactionDate, txnExternalId);
            replacementTransaction.updateLoan(loan);
            replacementTransaction.setOriginalTransactionId(originalTransaction.getId());
            replacementTransaction.setCorrectionDate(correctionDate != null ? correctionDate : DateUtils.getBusinessLocalDate());
            final Integer installmentNumber = selectedChargePaidBy == null ? null : selectedChargePaidBy.getInstallmentNumber();
            replacementTransaction.getLoanChargesPaid()
                    .add(new LoanChargePaidBy(replacementTransaction, loanCharge, feePaidPortion, installmentNumber));
            updateRepaymentAtDisbursementTransactionAmount(loan, replacementTransaction,
                    Money.of(loan.getCurrency(), repaymentAtDisbursementOverpaymentPortion));
            loan.addLoanTransaction(replacementTransaction);
            this.loanTransactionRepository.saveAndFlush(replacementTransaction);
            changes.put("paymentAdjustmentTransactionId", replacementTransaction.getId());
        }

        loanCharge.updateAmountPaidForDisbursementChargeAdjustment(newAmount, feePaidPortion);
        this.loanChargeRepository.saveAndFlush(loanCharge);

        recalculateLoanAfterChargePaymentEdit(loan, loanCharge);
        postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
        final LoanTransaction chargeAdjustmentJournalTransaction = amountAdjustmentTransaction != null ? amountAdjustmentTransaction
                : replacementTransaction == null ? originalTransaction : replacementTransaction;
        postChargeCustomerBalanceAdjustmentJournalEntries(loan, chargeAdjustmentJournalTransaction, allocation, previousIncomeGlAccount,
                newIncomeGlAccount, newTransactionDate, correctionDate, changes);

        if (paidIncomeGlReclassificationNeeded) {
            final LoanTransaction reclassificationTransaction = replacementTransaction != null ? replacementTransaction
                    : amountAdjustmentTransaction != null ? amountAdjustmentTransaction : originalTransaction;
            this.journalEntryRepository.save(buildManualJournalEntry(loan, paidIncomeReclassificationSourceGlAccount,
                    JournalEntryType.DEBIT, paidIncomeReclassificationPortion,
                    "Disbursement charge paid portion reclassification - reduce previous income GL", reclassificationTransaction,
                    newTransactionDate, correctionDate));
            this.journalEntryRepository.save(buildManualJournalEntry(loan, newIncomeGlAccount, JournalEntryType.CREDIT,
                    paidIncomeReclassificationPortion, "Disbursement charge paid portion reclassification - apply charge income GL",
                    reclassificationTransaction, newTransactionDate, correctionDate));
            changes.put("previousIncomeGlAccountId", glAccountId(previousIncomeGlAccount));
            changes.put("newIncomeGlAccountId", newIncomeGlAccount.getId());
            changes.put("replacementIncomeGlAccountId", glAccountId(replacementIncomeGlAccount));
            changes.put("paidIncomeSourceGlAccountId", glAccountId(paidIncomeReclassificationSourceGlAccount));
            changes.put("paidIncomeGlReclassifiedAmount", paidIncomeReclassificationPortion);
        }
        if (outstandingIncomeGlReclassificationNeeded) {
            final LoanTransaction reclassificationTransaction = amountAdjustmentTransaction != null ? amountAdjustmentTransaction
                    : replacementTransaction != null ? replacementTransaction : originalTransaction;
            this.journalEntryRepository.save(
                    buildManualJournalEntry(loan, previousIncomeGlAccount, JournalEntryType.DEBIT, outstandingIncomeReclassificationPortion,
                            "Disbursement charge outstanding portion reclassification - reduce previous income GL",
                            reclassificationTransaction, newTransactionDate, correctionDate));
            this.journalEntryRepository.save(
                    buildManualJournalEntry(loan, newIncomeGlAccount, JournalEntryType.CREDIT, outstandingIncomeReclassificationPortion,
                            "Disbursement charge outstanding portion reclassification - apply charge income GL",
                            reclassificationTransaction, newTransactionDate, correctionDate));
            changes.put("previousIncomeGlAccountId", glAccountId(previousIncomeGlAccount));
            changes.put("newIncomeGlAccountId", newIncomeGlAccount.getId());
            changes.put("outstandingIncomeGlReclassifiedAmount", outstandingIncomeReclassificationPortion);
        }

        if (StringUtils.isNotBlank(noteText)) {
            final LoanTransaction noteTransaction = amountAdjustmentTransaction != null ? amountAdjustmentTransaction
                    : replacementTransaction == null ? originalTransaction : replacementTransaction;
            final Note note = Note.loanTransactionNote(loan, noteTransaction,
                    buildDisbursementChargeAdjustmentNote(previousAmount, newAmount, originalTransactionDate, newTransactionDate,
                            previousPaymentTypeName, newPaymentTypeName, paidAtDisbursementAmount, feePaidPortion, feeOutstandingPortion,
                            chargeCustomerCreditPortion, noteText));
            this.noteRepository.save(note);
        }

        changes.put("originalTransactionId", originalTransaction.getId());
        final Long auditAdjustmentTransactionId = amountAdjustmentTransaction == null
                ? replacementTransaction == null ? null : replacementTransaction.getId()
                : amountAdjustmentTransaction.getId();
        if (auditAdjustmentTransactionId != null) {
            changes.put("adjustmentTransactionId", auditAdjustmentTransactionId);
        }
        changes.put("originalTransactionReversed", originalTransactionReversed);

        final LoanDisbursementChargeAdjustmentAudit audit = LoanDisbursementChargeAdjustmentAudit.create(loan.getId(), loan.getClientId(),
                loan.productId(), loan.getOfficeId(), loanChargeId, loanCharge.getCharge().getId(), originalTransaction.getId(),
                auditAdjustmentTransactionId, previousAmount, newAmount, amountDelta, previousPaymentTypeId, previousPaymentTypeName,
                newPaymentTypeId, newPaymentTypeName, previousPaymentDetailId, newPaymentDetailId, glAccountId(previousFundSourceGlAccount),
                glAccountId(newFundSourceGlAccount), glAccountId(previousIncomeGlAccount), glAccountId(newIncomeGlAccount), noteText,
                currentUser.getId(), currentUser.getUsername(), roleNames(currentUser), DateUtils.getOffsetDateTimeOfTenant(),
                chargePaidByBackfilled);
        audit.setCorrectionDate(correctionDate);
        this.loanDisbursementChargeAdjustmentAuditRepository.saveAndFlush(audit);
        changes.put("chargeAdjustmentAuditId", audit.getId());

        final LoanAdjustTransactionBusinessEvent.Data eventData = new LoanAdjustTransactionBusinessEvent.Data(originalTransaction);
        eventData.setNewTransactionDetail(amountAdjustmentTransaction != null ? amountAdjustmentTransaction
                : replacementTransaction == null ? originalTransaction : replacementTransaction);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(eventData));

        final Long entityId = returnLoanChargeAsEntity ? loanChargeId
                : auditAdjustmentTransactionId == null ? originalTransaction.getId() : auditAdjustmentTransactionId;
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(entityId)
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).build();
    }

    private void validateLoanCanEditDisbursementChargeAdjustment(final Loan loan) {
        if (!loan.isDisbursed()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.loan.not.disbursed",
                    "Disbursement charge payment can only be edited after loan disbursement.", loan.getId());
        }
    }

    private void validateEditableDisbursementCharge(final LoanCharge loanCharge) {
        if (!loanCharge.isActive()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.charge.inactive",
                    "Only active loan charges can be edited as disbursement charges.", loanCharge.getId());
        }
        if (!loanCharge.isDueAtDisbursement()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.not.disbursement.charge",
                    "Only charges due at disbursement can be edited with this command.", loanCharge.getId());
        }
        if (loanCharge.isPenaltyCharge()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.penalty.charge.not.allowed",
                    "Penalty charges cannot be edited as disbursement charges.", loanCharge.getId());
        }
    }

    private void validateDisbursementChargeAdjustmentAmountDoesNotExceedPrincipal(final Loan loan, final LoanCharge loanCharge,
            final BigDecimal newAmount) {
        final BigDecimal principalAmount = derivePrincipalAmountForDisbursementCharge(loan, loanCharge);
        if (principalAmount != null && newAmount.compareTo(principalAmount) > 0) {
            throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.amount.exceeds.principal",
                    "Disbursement charge amount cannot be greater than the principal amount from which it is netted.", "amount", newAmount,
                    principalAmount);
        }
    }

    private BigDecimal derivePrincipalAmountForDisbursementCharge(final Loan loan, final LoanCharge loanCharge) {
        if (loanCharge.getTrancheDisbursementCharge() != null
                && loanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails() != null) {
            return loanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails().principal();
        }
        return loan.getApprovedPrincipal();
    }

    private LoanTransaction findActiveDisbursementChargeTransaction(final Loan loan, final LoanCharge loanCharge,
            final Long transactionId) {
        final Long loanChargeId = loanCharge.getId();
        if (transactionId != null) {
            final LoanTransaction transaction = this.loanTransactionRepository.findById(transactionId)
                    .orElseThrow(() -> new LoanTransactionNotFoundException(transactionId));
            if (transaction.isNotBelongingToLoanOf(loan)) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.transaction.loan.mismatch",
                        "The selected transaction does not belong to the specified loan.");
            }
            if (transaction.isReversed()) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.transaction.reversed",
                        "The selected repayment-at-disbursement transaction has already been reversed.", transactionId);
            }
            if (!LoanTransactionType.REPAYMENT_AT_DISBURSEMENT.equals(transaction.getTypeOf())) {
                throw new InvalidLoanTransactionTypeException("transaction",
                        "edit.disbursement.charge.is.only.allowed.for.repayment.at.disbursement",
                        "Only repayment-at-disbursement transactions can be edited with this command.");
            }
            if (findChargePaidBy(transaction, loanChargeId) == null) {
                if (!isUnlinkedDisbursementChargeTransactionCandidate(loan, loanCharge, transaction)) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.charge.not.linked",
                            "The selected repayment-at-disbursement transaction is not linked to the specified loan charge.", loanChargeId);
                }
            }
            return transaction;
        }

        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isNotReversed() && transaction.isRepaymentAtDisbursement()
                    && findChargePaidBy(transaction, loanChargeId) != null) {
                return transaction;
            }
        }
        final List<LoanTransaction> fallbackCandidates = new ArrayList<>();
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (isUnlinkedDisbursementChargeTransactionCandidate(loan, loanCharge, transaction)) {
                fallbackCandidates.add(transaction);
            }
        }
        if (fallbackCandidates.size() == 1) {
            return fallbackCandidates.get(0);
        }
        if (fallbackCandidates.size() > 1) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.multiple.active.transactions",
                    "Multiple unlinked repayment-at-disbursement transactions match the specified disbursement charge. Select the transaction explicitly.",
                    loanChargeId);
        }
        final Optional<LoanDisbursementChargeAdjustmentAudit> latestChargeEditAudit = this.loanDisbursementChargeAdjustmentAuditRepository
                .findTopByLoanChargeIdOrderByAdjustedOnDateDescIdDesc(loanChargeId);
        if (latestChargeEditAudit.isPresent() && latestChargeEditAudit.get().getNewAmount().compareTo(BigDecimal.ZERO) == 0) {
            final LoanDisbursementChargeAdjustmentAudit zeroedAudit = latestChargeEditAudit.get();
            final Long zeroedTransactionId = zeroedAudit.getAdjustmentTransactionId() == null ? zeroedAudit.getOriginalTransactionId()
                    : zeroedAudit.getAdjustmentTransactionId();
            final LoanTransaction zeroedTransaction = this.loanTransactionRepository.findById(zeroedTransactionId)
                    .orElseThrow(() -> new LoanTransactionNotFoundException(zeroedTransactionId));
            if (zeroedTransaction.isNotBelongingToLoanOf(loan)) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.transaction.loan.mismatch",
                        "The selected transaction does not belong to the specified loan.");
            }
            if (!LoanTransactionType.REPAYMENT_AT_DISBURSEMENT.equals(zeroedTransaction.getTypeOf())) {
                throw new InvalidLoanTransactionTypeException("transaction",
                        "edit.disbursement.charge.is.only.allowed.for.repayment.at.disbursement",
                        "Only repayment-at-disbursement transactions can be edited with this command.");
            }
            return zeroedTransaction;
        }
        throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.no.active.transaction",
                "No active repayment-at-disbursement transaction found for the specified disbursement charge.", loanChargeId);
    }

    private boolean isUnlinkedDisbursementChargeTransactionCandidate(final Loan loan, final LoanCharge loanCharge,
            final LoanTransaction transaction) {
        if (!transaction.isRepaymentAtDisbursement() || !transaction.getLoanChargesPaid().isEmpty()) {
            return false;
        }
        return transaction.getAmount(loan.getCurrency()).getAmount().compareTo(loanCharge.getAmount(loan.getCurrency()).getAmount()) == 0;
    }

    private LoanChargePaidBy findChargePaidBy(final LoanTransaction transaction, final Long loanChargeId) {
        for (final LoanChargePaidBy chargePaidBy : transaction.getLoanChargesPaid()) {
            if (chargePaidBy.getLoanCharge().getId().equals(loanChargeId)) {
                return chargePaidBy;
            }
        }
        return null;
    }

    private BigDecimal derivePaidAtDisbursementAmount(final Loan loan, final LoanTransaction transaction) {
        LoanTransaction paidPoolTransaction = transaction;
        final Set<Long> visitedTransactionIds = new HashSet<>();
        while (paidPoolTransaction.getId() != null && visitedTransactionIds.add(paidPoolTransaction.getId())) {
            final Optional<LoanDisbursementChargeAdjustmentAudit> audit = this.loanDisbursementChargeAdjustmentAuditRepository
                    .findTopByAdjustmentTransactionIdOrderByAdjustedOnDateDescIdDesc(paidPoolTransaction.getId());
            if (audit.isEmpty() || audit.get().getOriginalTransactionId() == null) {
                break;
            }
            final Long originalTransactionId = audit.get().getOriginalTransactionId();
            if (originalTransactionId.equals(paidPoolTransaction.getId())) {
                break;
            }
            paidPoolTransaction = this.loanTransactionRepository.findById(originalTransactionId)
                    .orElseThrow(() -> new LoanTransactionNotFoundException(originalTransactionId));
        }
        return paidPoolTransaction.getAmount(loan.getCurrency()).getAmount();
    }

    private void validateDisbursementChargeAdjustmentDate(final Loan loan, final LoanCharge loanCharge,
            final LocalDate newTransactionDate) {
        if (newTransactionDate.isAfter(DateUtils.getBusinessLocalDate())) {
            throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.date.future",
                    "The disbursement charge payment transaction date cannot be in the future.", "transactionDate", newTransactionDate);
        }
        final LocalDate disbursementDate = getActualDisbursementDateForCharge(loan, loanCharge);
        if (disbursementDate != null && newTransactionDate.isBefore(disbursementDate)) {
            throwTransactionValidationError("error.msg.loan.disbursement.charge.adjustment.date.before.disbursement",
                    "The disbursement charge payment transaction date cannot be before the related disbursement date.", "transactionDate",
                    newTransactionDate, disbursementDate);
        }
    }

    private LocalDate getActualDisbursementDateForCharge(final Loan loan, final LoanCharge loanCharge) {
        LocalDate disbursementDate = loan.getDisbursementDate();
        if (loanCharge.isTrancheDisbursementCharge() && loanCharge.getTrancheDisbursementCharge() != null
                && loanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails() != null
                && loanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails().actualDisbursementDate() != null) {
            disbursementDate = loanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails().actualDisbursementDate();
        }
        return disbursementDate;
    }

    private boolean isDateInClosedAccountingPeriod(final Loan loan, final LocalDate transactionDate) {
        final GLClosure latestGLClosure = this.glClosureRepository.getLatestGLClosureByBranch(loan.getOfficeId());
        return latestGLClosure != null && !transactionDate.isAfter(latestGLClosure.getClosingDate());
    }

    private String getDisbursementChargeAdjustmentNote(final JsonCommand command) {
        if (command.parameterExists("note")) {
            return command.stringValueOfParameterNamed("note");
        }
        return command.stringValueOfParameterNamed("notes");
    }

    private String buildDisbursementChargeAdjustmentNote(final BigDecimal previousAmount, final BigDecimal newAmount,
            final LocalDate previousDate, final LocalDate newDate, final String previousPaymentTypeName, final String newPaymentTypeName,
            final BigDecimal paidAtDisbursementAmount, final BigDecimal feePaidPortion, final BigDecimal feeOutstandingPortion,
            final BigDecimal overpaymentPortion, final String reason) {
        final List<String> noteParts = new ArrayList<>();
        noteParts.add("Disbursement charge adjustment");
        noteParts.add("Amount: " + previousAmount + " -> " + newAmount);
        if (paidAtDisbursementAmount != null) {
            noteParts.add("Paid at disbursement: " + paidAtDisbursementAmount);
        }
        if (feePaidPortion != null) {
            noteParts.add("Fee paid: " + feePaidPortion);
        }
        if (feeOutstandingPortion != null && feeOutstandingPortion.compareTo(BigDecimal.ZERO) > 0) {
            noteParts.add("Fee outstanding: " + feeOutstandingPortion);
        }
        if (overpaymentPortion != null && overpaymentPortion.compareTo(BigDecimal.ZERO) > 0) {
            noteParts.add("Overpayment: " + overpaymentPortion);
        }
        if (!previousDate.isEqual(newDate)) {
            noteParts.add("Date: " + previousDate + " -> " + newDate);
        }
        if (!Objects.equals(previousPaymentTypeName, newPaymentTypeName)) {
            noteParts.add("Payment type: " + StringUtils.defaultString(previousPaymentTypeName, "None") + " -> "
                    + StringUtils.defaultString(newPaymentTypeName, "None"));
        }
        noteParts.add("Reason: " + reason);
        return StringUtils.abbreviate(String.join("; ", noteParts), 500);
    }

    private Long paymentTypeId(final PaymentDetail paymentDetail) {
        if (paymentDetail == null || paymentDetail.getPaymentType() == null) {
            return null;
        }
        return paymentDetail.getPaymentType().getId();
    }

    private String paymentTypeName(final PaymentDetail paymentDetail) {
        if (paymentDetail == null || paymentDetail.getPaymentType() == null) {
            return null;
        }
        return paymentDetail.getPaymentType().getPaymentName();
    }

    private boolean paymentDetailFieldsChangeRequested(final JsonCommand command) {
        return isNonBlankParameter(command, "accountNumber") || isNonBlankParameter(command, "checkNumber")
                || isNonBlankParameter(command, "routingCode") || isNonBlankParameter(command, "receiptNumber")
                || isNonBlankParameter(command, "bankNumber");
    }

    private boolean isNonBlankParameter(final JsonCommand command, final String parameterName) {
        return command.parameterExists(parameterName)
                && StringUtils.isNotBlank(command.stringValueOfParameterNamedAllowingNull(parameterName));
    }

    private GLAccount findPreviousFundSourceGlAccount(final Loan loan, final LoanTransaction originalTransaction,
            final Long previousPaymentTypeId) {
        final ProductToGLAccountMapping previousPaymentTypeMapping = findFundSourceMapping(loan, previousPaymentTypeId);
        if (previousPaymentTypeMapping != null) {
            return previousPaymentTypeMapping.getGlAccount();
        }
        final JournalEntry activeDebitEntry = findActiveDebitEntry(originalTransaction);
        return activeDebitEntry == null ? null : activeDebitEntry.getGlAccount();
    }

    private GLAccount findFundSourceGlAccountForPaymentType(final Loan loan, final Long paymentTypeId) {
        final ProductToGLAccountMapping mapping = findFundSourceMapping(loan, paymentTypeId);
        if (mapping == null || mapping.getGlAccount() == null) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.disbursement.charge.adjustment.payment.type.fund.source.mapping.not.found",
                    "Fund source GL account mapping not found for loan product: " + loan.productId() + " and payment type: "
                            + paymentTypeId,
                    loan.productId(), paymentTypeId);
        }
        return mapping.getGlAccount();
    }

    private ProductToGLAccountMapping findFundSourceMapping(final Loan loan, final Long paymentTypeId) {
        if (paymentTypeId == null) {
            return null;
        }
        return this.productToGLAccountMappingRepository.findByProductIdAndProductTypeAndFinancialAccountTypeAndPaymentTypeId(
                loan.productId(), PortfolioProductType.LOAN.getValue(), AccountingConstants.CashAccountsForLoan.FUND_SOURCE.getValue(),
                paymentTypeId);
    }

    private GLAccount findConfiguredChargeIncomeGlAccount(final Loan loan, final LoanCharge loanCharge) {
        final ProductToGLAccountMapping mapping = this.productToGLAccountMappingRepository
                .findProductIdAndProductTypeAndFinancialAccountTypeAndChargeId(loan.productId(), PortfolioProductType.LOAN.getValue(),
                        AccountingConstants.CashAccountsForLoan.INCOME_FROM_FEES.getValue(), loanCharge.getCharge().getId());
        return mapping == null ? null : mapping.getGlAccount();
    }

    private boolean sameGlAccount(final GLAccount first, final GLAccount second) {
        if (first == null || second == null) {
            return first == second;
        }
        return first.getId().equals(second.getId());
    }

    private boolean sameMonetaryAmount(final BigDecimal first, final BigDecimal second) {
        if (first == null || second == null) {
            return first == null && second == null;
        }
        return first.compareTo(second) == 0;
    }

    private Long glAccountId(final GLAccount glAccount) {
        return glAccount == null ? null : glAccount.getId();
    }

    private GLAccount findGlAccountById(final Long glAccountId) {
        if (glAccountId == null) {
            return null;
        }
        return this.glAccountRepository.findById(glAccountId).orElseThrow(
                () -> new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.gl.account.not.found",
                        "GL account not found for id: " + glAccountId, glAccountId));
    }

    private String roleNames(final AppUser user) {
        return user.getRoles().stream().map(role -> role.getName()).sorted().collect(Collectors.joining(","));
    }

    private void postChargeCustomerBalanceAdjustmentJournalEntries(final Loan loan, final LoanTransaction journalTransaction,
            final DisbursementChargeAdjustmentAllocation allocation, final GLAccount previousIncomeGlAccount,
            final GLAccount newIncomeGlAccount, final LocalDate transactionDate, final LocalDate correctionDate,
            final Map<String, Object> changes) {
        if (journalTransaction == null) {
            return;
        }
        final BigDecimal chargeIncomeIncrease = allocation.chargeIncomeIncrease();
        final BigDecimal chargeIncomeDecrease = allocation.chargeIncomeDecrease();
        if (chargeIncomeIncrease.compareTo(BigDecimal.ZERO) == 0 && chargeIncomeDecrease.compareTo(BigDecimal.ZERO) == 0) {
            return;
        }

        GLAccount loanPortfolioGlAccount = null;

        if (chargeIncomeIncrease.compareTo(BigDecimal.ZERO) > 0) {
            if (newIncomeGlAccount == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.income.gl.not.found",
                        "Charge income GL account mapping could not be resolved for loan product: " + loan.productId(), loan.productId());
            }
            final BigDecimal loanPortfolioBalanceIncrease = deriveProcessedDisbursementChargeLoanBalanceDecrease(loan, journalTransaction);
            final BigDecimal customerOverpaymentDecrease = journalTransaction.getOverPaymentPortion(loan.getCurrency()).getAmount();
            if (loanPortfolioBalanceIncrease.compareTo(BigDecimal.ZERO) > 0) {
                loanPortfolioGlAccount = requireDisbursementChargeAdjustmentLoanPortfolioGlAccount(loan);
                saveManualJournalEntryIfPositive(loan, loanPortfolioGlAccount, JournalEntryType.DEBIT, loanPortfolioBalanceIncrease,
                        "Disbursement charge adjustment - restore customer balance", journalTransaction, transactionDate, correctionDate);
                changes.put("chargeLoanPortfolioBalanceIncrease", loanPortfolioBalanceIncrease);
                changes.put("chargeLoanPortfolioGlAccountId", loanPortfolioGlAccount.getId());
            }
            if (customerOverpaymentDecrease.compareTo(BigDecimal.ZERO) > 0) {
                final GLAccount overpaymentGlAccount = findDisbursementChargeAdjustmentOverpaymentGlAccount(loan);
                if (overpaymentGlAccount == null) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.overpayment.gl.not.found",
                            "Disbursement charge adjustment overpayment GL account mapping could not be resolved for loan product: "
                                    + loan.productId(),
                            loan.productId());
                }
                saveManualJournalEntryIfPositive(loan, overpaymentGlAccount, JournalEntryType.DEBIT, customerOverpaymentDecrease,
                        "Disbursement charge adjustment - reduce customer credit", journalTransaction, transactionDate, correctionDate);
                changes.put("chargeCustomerCreditDecrease", customerOverpaymentDecrease);
                changes.put("chargeOverpaymentGlAccountId", overpaymentGlAccount.getId());
            }
            if (allocation.feeReceivableIncrease().compareTo(BigDecimal.ZERO) > 0) {
                if (loanPortfolioGlAccount == null) {
                    loanPortfolioGlAccount = requireDisbursementChargeAdjustmentLoanPortfolioGlAccount(loan);
                }
                final GLAccount receivableGlAccount = findDisbursementChargeAdjustmentReceivableGlAccount(loan, loanPortfolioGlAccount);
                saveManualJournalEntryIfPositive(loan, receivableGlAccount, JournalEntryType.DEBIT, allocation.feeReceivableIncrease(),
                        "Disbursement charge adjustment - increase fee receivable", journalTransaction, transactionDate, correctionDate);
                changes.put("chargeFeeReceivableIncrease", allocation.feeReceivableIncrease());
                changes.put("chargeFeeReceivableGlAccountId", receivableGlAccount.getId());
            }
            saveManualJournalEntryIfPositive(loan, newIncomeGlAccount, JournalEntryType.CREDIT, chargeIncomeIncrease,
                    "Disbursement charge adjustment - recognize charge income", journalTransaction, transactionDate, correctionDate);
            changes.put("chargeCustomerBalanceIncrease", allocation.customerBalanceIncrease());
        }

        if (chargeIncomeDecrease.compareTo(BigDecimal.ZERO) > 0) {
            loanPortfolioGlAccount = requireDisbursementChargeAdjustmentLoanPortfolioGlAccount(loan);
            final GLAccount incomeGlAccount = previousIncomeGlAccount == null ? newIncomeGlAccount : previousIncomeGlAccount;
            if (incomeGlAccount == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.income.gl.not.found",
                        "Charge income GL account mapping could not be resolved for loan product: " + loan.productId(), loan.productId());
            }
            final BigDecimal loanPortfolioBalanceDecrease = deriveProcessedDisbursementChargeLoanBalanceDecrease(loan, journalTransaction);
            final BigDecimal customerCredit = journalTransaction.getOverPaymentPortion(loan.getCurrency()).getAmount();
            final BigDecimal receivableBalanceDecrease = allocation.feeReceivableDecrease();
            saveManualJournalEntryIfPositive(loan, incomeGlAccount, JournalEntryType.DEBIT, chargeIncomeDecrease,
                    "Disbursement charge adjustment - reduce charge income", journalTransaction, transactionDate, correctionDate);
            saveManualJournalEntryIfPositive(loan, loanPortfolioGlAccount, JournalEntryType.CREDIT, loanPortfolioBalanceDecrease,
                    "Disbursement charge adjustment - reduce customer balance", journalTransaction, transactionDate, correctionDate);
            if (receivableBalanceDecrease.compareTo(BigDecimal.ZERO) > 0) {
                final GLAccount receivableGlAccount = findDisbursementChargeAdjustmentReceivableGlAccount(loan, loanPortfolioGlAccount);
                saveManualJournalEntryIfPositive(loan, receivableGlAccount, JournalEntryType.CREDIT, receivableBalanceDecrease,
                        "Disbursement charge adjustment - reduce fee receivable", journalTransaction, transactionDate, correctionDate);
                changes.put("chargeFeeReceivableDecrease", receivableBalanceDecrease);
                changes.put("chargeFeeReceivableGlAccountId", receivableGlAccount.getId());
            }
            if (customerCredit.compareTo(BigDecimal.ZERO) > 0) {
                final GLAccount overpaymentGlAccount = findDisbursementChargeAdjustmentOverpaymentGlAccount(loan);
                if (overpaymentGlAccount == null) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.overpayment.gl.not.found",
                            "Disbursement charge adjustment overpayment GL account mapping could not be resolved for loan product: "
                                    + loan.productId(),
                            loan.productId());
                }
                saveManualJournalEntryIfPositive(loan, overpaymentGlAccount, JournalEntryType.CREDIT, customerCredit,
                        "Disbursement charge adjustment - customer credit", journalTransaction, transactionDate, correctionDate);
                changes.put("chargeCustomerCredit", customerCredit);
                changes.put("chargeOverpaymentGlAccountId", overpaymentGlAccount.getId());
            }
            changes.put("chargeCustomerBalanceDecrease", allocation.customerBalanceDecrease());
            changes.put("chargeLoanPortfolioBalanceDecrease", loanPortfolioBalanceDecrease);
            changes.put("chargeLoanPortfolioGlAccountId", loanPortfolioGlAccount.getId());
        }
    }

    private void saveManualJournalEntryIfPositive(final Loan loan, final GLAccount glAccount, final JournalEntryType entryType,
            final BigDecimal amount, final String description, final LoanTransaction loanTransaction, final LocalDate entryDate,
            final LocalDate correctionDate) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        this.journalEntryRepository
                .save(buildManualJournalEntry(loan, glAccount, entryType, amount, description, loanTransaction, entryDate, correctionDate));
    }

    private GLAccount requireDisbursementChargeAdjustmentLoanPortfolioGlAccount(final Loan loan) {
        final GLAccount loanPortfolioGlAccount = findDisbursementChargeAdjustmentLoanPortfolioGlAccount(loan);
        if (loanPortfolioGlAccount == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.disbursement.charge.adjustment.loan.portfolio.gl.not.found",
                    "Disbursement charge adjustment loan portfolio GL account mapping could not be resolved for loan product: "
                            + loan.productId(),
                    loan.productId());
        }
        return loanPortfolioGlAccount;
    }

    private BigDecimal deriveProcessedDisbursementChargeLoanBalanceDecrease(final Loan loan,
            final LoanTransaction amountAdjustmentTransaction) {
        final Money principalPortion = amountAdjustmentTransaction.getPrincipalPortion(loan.getCurrency());
        final Money interestPortion = amountAdjustmentTransaction.getInterestPortion(loan.getCurrency());
        final Money penaltyChargesPortion = amountAdjustmentTransaction.getPenaltyChargesPortion(loan.getCurrency());
        return principalPortion.plus(interestPortion).plus(penaltyChargesPortion).getAmount();
    }

    private GLAccount findDisbursementChargeAdjustmentReceivableGlAccount(final Loan loan, final GLAccount fallbackGlAccount) {
        final ProductToGLAccountMapping mapping = this.productToGLAccountMappingRepository.findCoreProductToFinAccountMapping(
                loan.productId(), PortfolioProductType.LOAN.getValue(),
                AccountingConstants.AccrualAccountsForLoan.FEES_RECEIVABLE.getValue());
        return mapping == null ? fallbackGlAccount : mapping.getGlAccount();
    }

    private BigDecimal defaultToZeroIfNull(final BigDecimal amount) {
        return amount == null ? BigDecimal.ZERO : amount;
    }

    private BigDecimal deriveDisbursementChargeCustomerCreditPortion(final BigDecimal customerBalanceDecrease,
            final BigDecimal customerOutstandingBeforeCorrection) {
        if (customerBalanceDecrease == null || customerBalanceDecrease.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        if (customerOutstandingBeforeCorrection == null) {
            return BigDecimal.ZERO;
        }
        final BigDecimal availableCustomerOutstanding = defaultToZeroIfNull(customerOutstandingBeforeCorrection).max(BigDecimal.ZERO);
        return customerBalanceDecrease.subtract(customerBalanceDecrease.min(availableCustomerOutstanding));
    }

    private GLAccount findDisbursementChargeAdjustmentLoanPortfolioGlAccount(final Loan loan) {
        return findCoreLoanProductGlAccount(loan, AccountingConstants.CashAccountsForLoan.LOAN_PORTFOLIO.getValue());
    }

    private GLAccount findDisbursementChargeAdjustmentOverpaymentGlAccount(final Loan loan) {
        return findCoreLoanProductGlAccount(loan, AccountingConstants.CashAccountsForLoan.OVERPAYMENT.getValue());
    }

    private GLAccount findCoreLoanProductGlAccount(final Loan loan, final int financialAccountType) {
        final ProductToGLAccountMapping mapping = this.productToGLAccountMappingRepository
                .findCoreProductToFinAccountMapping(loan.productId(), PortfolioProductType.LOAN.getValue(), financialAccountType);
        return mapping == null ? null : mapping.getGlAccount();
    }

    private void updateRepaymentAtDisbursementTransactionAmount(final Loan loan, final LoanTransaction originalTransaction,
            final Money overpaymentAmount) {
        Money feeCharges = Money.zero(loan.getCurrency());
        Money penaltyCharges = Money.zero(loan.getCurrency());
        for (final LoanChargePaidBy paidBy : originalTransaction.getLoanChargesPaid()) {
            final Money paidAmount = Money.of(loan.getCurrency(), paidBy.getAmount());
            if (paidBy.getLoanCharge().isPenaltyCharge()) {
                penaltyCharges = penaltyCharges.plus(paidAmount);
            } else {
                feeCharges = feeCharges.plus(paidAmount);
            }
        }
        originalTransaction.updateRepaymentAtDisbursementComponents(feeCharges, penaltyCharges, overpaymentAmount);
    }

    private void recalculateLoanAfterChargePaymentEdit(final Loan loan, final LoanCharge editedLoanCharge) {
        loan.refreshFeeChargesDueAtDisbursement();
        refreshDisbursementChargeNetDisbursalAmount(loan, editedLoanCharge);
        final ChangedTransactionDetail changedTransactionDetail = loan.reprocessTransactions();
        if (changedTransactionDetail != null) {
            for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(mapEntry.getValue());
                loan.addLoanTransaction(mapEntry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
            }
            recordReplay(loan, changedTransactionDetail, "disbursement charge adjustment");
        }
        loan.updateLoanSummarAndStatus();
        saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
        this.loanAccountDomainService.recalculateAccruals(loan);
    }

    static void refreshDisbursementChargeNetDisbursalAmount(final Loan loan, final LoanCharge editedLoanCharge) {
        final List<LoanDisbursementDetails> disbursementDetails = loan.getDisbursementDetails();
        if (disbursementDetails == null || disbursementDetails.isEmpty()) {
            return;
        }
        if (!loan.isMultiDisburmentLoan() && disbursementDetails.size() == 1) {
            final LoanDisbursementDetails singleDisbursement = disbursementDetails.get(0);
            final BigDecimal grossPrincipal = deriveSingleDisbursementGrossPrincipal(loan, singleDisbursement);
            if (grossPrincipal != null && singleDisbursement.principal().compareTo(grossPrincipal) != 0) {
                singleDisbursement.updatePrincipal(grossPrincipal);
            }
            loan.setNetDisbursalAmount(deriveNetDisbursalAmountFromRepaymentAtDisbursementTransactions(loan, grossPrincipal));
            singleDisbursement.setNetDisbursalAmount(loan.getNetDisbursalAmount());
            return;
        }
        loan.setNetDisbursalAmount(deriveNetDisbursalAmountFromRepaymentAtDisbursementTransactions(loan, loan.getApprovedPrincipal()));
        if (editedLoanCharge != null && editedLoanCharge.getTrancheDisbursementCharge() != null
                && editedLoanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails() != null) {
            final LoanDisbursementDetails editedDisbursement = editedLoanCharge.getTrancheDisbursementCharge().getloanDisbursementDetails();
            editedDisbursement.setNetDisbursalAmount(deriveNetDisbursalAmountForDisbursement(loan, editedDisbursement));
            return;
        }
        if (disbursementDetails.size() == 1) {
            disbursementDetails.get(0).setNetDisbursalAmount(loan.getNetDisbursalAmount());
        }
    }

    private static BigDecimal deriveSingleDisbursementGrossPrincipal(final Loan loan, final LoanDisbursementDetails singleDisbursement) {
        BigDecimal grossPrincipal = null;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isDisbursement()) {
                grossPrincipal = grossPrincipal == null ? BigDecimal.ZERO : grossPrincipal;
                grossPrincipal = grossPrincipal.add(transaction.getAmount(loan.getCurrency()).getAmount());
            }
        }
        if (grossPrincipal != null) {
            return grossPrincipal;
        }
        if (loan.getApprovedPrincipal() != null) {
            return loan.getApprovedPrincipal();
        }
        return singleDisbursement.principal();
    }

    private static BigDecimal deriveNetDisbursalAmountForDisbursement(final Loan loan, final LoanDisbursementDetails targetDisbursement) {
        BigDecimal paidAtDisbursement = BigDecimal.ZERO;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!transaction.isRepaymentAtDisbursement()) {
                continue;
            }
            if (!repaymentAtDisbursementTransactionBelongsToDisbursement(transaction, targetDisbursement)) {
                continue;
            }
            paidAtDisbursement = paidAtDisbursement.add(transaction.getAmount(loan.getCurrency()).getAmount());
        }
        return targetDisbursement.principal().subtract(paidAtDisbursement);
    }

    private static BigDecimal deriveNetDisbursalAmountFromRepaymentAtDisbursementTransactions(final Loan loan,
            final BigDecimal grossPrincipal) {
        BigDecimal paidAtDisbursement = BigDecimal.ZERO;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isRepaymentAtDisbursement()) {
                paidAtDisbursement = paidAtDisbursement.add(transaction.getAmount(loan.getCurrency()).getAmount());
            }
        }
        return grossPrincipal.subtract(paidAtDisbursement);
    }

    private static boolean repaymentAtDisbursementTransactionBelongsToDisbursement(final LoanTransaction transaction,
            final LoanDisbursementDetails targetDisbursement) {
        for (final LoanChargePaidBy paidBy : transaction.getLoanChargesPaid()) {
            final LoanCharge paidCharge = paidBy.getLoanCharge();
            if (paidCharge.getTrancheDisbursementCharge() == null) {
                continue;
            }
            final LoanDisbursementDetails chargeDisbursement = paidCharge.getTrancheDisbursementCharge().getloanDisbursementDetails();
            if (chargeDisbursement != null && sameDisbursementDetail(chargeDisbursement, targetDisbursement)) {
                return true;
            }
        }
        final LocalDate targetDate = targetDisbursement.actualDisbursementDate() == null
                ? targetDisbursement.expectedDisbursementDateAsLocalDate()
                : targetDisbursement.actualDisbursementDate();
        return transaction.getLoanChargesPaid().isEmpty() && targetDate != null && targetDate.isEqual(transaction.getTransactionDate());
    }

    private static boolean sameDisbursementDetail(final LoanDisbursementDetails first, final LoanDisbursementDetails second) {
        if (first == null || second == null) {
            return false;
        }
        if (first.getId() != null && second.getId() != null) {
            return first.getId().equals(second.getId());
        }
        return first.equals(second);
    }

    @Override
    @Transactional
    public CommandProcessingResult adjustLoanDisbursementCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {
        final String notes = command.stringValueOfParameterNamed("notes");
        if (StringUtils.isBlank(notes)) {
            throw new PlatformApiDataValidationException(
                    List.of(ApiParameterError.parameterError("validation.msg.loan.disbursement.charge.adjustment.notes.required",
                            "Reason is mandatory for disbursement charge adjustments.", "notes")));
        }
        return editDisbursementChargeAtDisbursement(loanId, null, loanChargeId, command, true);
    }

    private void validateIsMultiDisbursalLoanAndDisbursedMoreThanOneTranche(Loan loan) {
        if (!loan.isMultiDisburmentLoan()) {
            final String errorMessage = "loan.product.does.not.support.multiple.disbursals.cannot.undo.last.disbursal";
            throw new LoanMultiDisbursementException(errorMessage);
        }
        Integer trancheDisbursedCount = 0;
        for (LoanDisbursementDetails disbursementDetails : loan.getDisbursementDetails()) {
            if (disbursementDetails.actualDisbursementDate() != null) {
                trancheDisbursedCount++;
            }
        }
        if (trancheDisbursedCount <= 1) {
            final String errorMessage = "tranches.should.be.disbursed.more.than.one.to.undo.last.disbursal";
            throw new LoanMultiDisbursementException(errorMessage);
        }

    }

    private void syncExpectedDateWithActualDisbursementDate(final Loan loan, LocalDate actualDisbursementDate) {
        if (!loan.getExpectedDisbursedOnLocalDate().equals(actualDisbursementDate)) {
            throw new DateMismatchException(actualDisbursementDate, loan.getExpectedDisbursedOnLocalDate());
        }

    }

    private void validateTransactionsForTransfer(final Loan loan, final LocalDate transferDate) {

        for (LoanTransaction transaction : loan.getLoanTransactions()) {
            if ((transaction.getTransactionDate().isEqual(transferDate) && transaction.getSubmittedOnDate().isEqual(transferDate))
                    || transaction.getTransactionDate().isAfter(transferDate)) {
                throw new GeneralPlatformDomainRuleException(TransferApiConstants.transferClientLoanException,
                        TransferApiConstants.transferClientLoanExceptionMessage, transaction.getCreatedDateTime().toLocalDate(),
                        transferDate);
            }

        }

    }

    private void deleteLoanRepaymentRemindersAssociatedToThisLoanAccount(Loan loan) {
        // delete dependencies on m_loan_repayment_reminder associated with this Loan Account
        List<LoanRepaymentReminder> loanRepaymentReminders = loanRepaymentReminderRepository
                .getLoanRepaymentReminderByLoanId(loan.getId().intValue());

        if (!CollectionUtils.isEmpty(loanRepaymentReminders)) {
            loanRepaymentReminderRepository.deleteAll(loanRepaymentReminders);
        }
    }

    private JournalEntry buildManualJournalEntry(final Loan loan, final GLAccount glAccount, final JournalEntryType entryType,
            final BigDecimal amount, final String description, final LoanTransaction loanTransaction, final LocalDate entryDate,
            final LocalDate correctionDate) {
        final JournalEntry journalEntry = JournalEntry.createNew(loan.getOffice(), // office
                null, // paymentDetail
                glAccount, // glAccount
                loan.getCurrency().getCode(), // currencyCode
                "L" + loanTransaction.getId(), // transactionId
                false, // manualEntry
                entryDate, // transactionDate
                entryType, // journalEntryType
                amount, // amount
                description, // description
                PortfolioProductType.LOAN.getValue(), // entityType
                loan.getId(), // entityId
                null, // referenceNumber
                loanTransaction, // loanTransaction
                null, // savingsTransaction
                null, // clientTransaction
                null // shareTransactionId
        );
        // Flag closed-period corrections so downstream consumers (Odoo export, correction reporting) can
        // tell this entry apart from a normal one. entry_date stays on the loan transaction date.
        if (correctionDate != null) {
            journalEntry.setCorrection(true);
            journalEntry.setCorrectionDate(correctionDate);
        }
        return journalEntry;
    }

    private JournalEntry findActiveDebitEntry(final LoanTransaction originalTransaction) {
        final List<JournalEntry> entries = journalEntryRepository.findAllByLoanTransactionId(originalTransaction.getId());
        return entries.stream().filter(e -> JournalEntryType.DEBIT.getValue().equals(e.getType())).filter(e -> !e.isReversed()).findFirst()
                .orElse(null);
    }

    private JournalEntry findActiveCreditEntry(final Loan loan, final LoanTransaction originalTransaction,
            final LoanTransaction currentAdjustmentTransaction) {

        // First check original disbursement transaction
        List<JournalEntry> entries = journalEntryRepository.findAllByLoanTransactionId(originalTransaction.getId());

        JournalEntry creditEntry = entries.stream().filter(e -> JournalEntryType.CREDIT.getValue().equals(e.getType()))
                .filter(e -> !e.isReversed()).findFirst().orElse(null);

        // Fallback — walk previous adjustment transactions
        if (creditEntry == null) {
            for (final LoanTransaction lt : loan.getLoanTransactions()) {
                if (lt.isReversed()) continue;
                if (!LoanTransactionType.DISBURSEMENT_CHARGE_ADJUSTMENT.equals(lt.getTypeOf())) continue;
                if (currentAdjustmentTransaction != null && lt.getId().equals(currentAdjustmentTransaction.getId())) continue;
                final List<JournalEntry> adjEntries = journalEntryRepository.findAllByLoanTransactionId(lt.getId());
                creditEntry = adjEntries.stream().filter(e -> JournalEntryType.CREDIT.getValue().equals(e.getType()))
                        .filter(e -> !e.isReversed()).findFirst().orElse(null);
                if (creditEntry != null) break;
            }
        }

        return creditEntry;
    }

}
