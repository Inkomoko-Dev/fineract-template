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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.account.domain.AccountTransferRepository;
import org.apache.fineract.portfolio.account.service.AccountAssociationsReadPlatformService;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanApplyOverdueChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeRepositoryWrapper;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.common.domain.DaysInMonthType;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargeRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDailyLateFee;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDailyLateFeeRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleHistoryWritePlatformService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

class LoanDailyLateFeeServiceTest {

    private static final long LOAN_ID = 1L;
    private static final BigDecimal DISBURSED_PRINCIPAL = new BigDecimal("5000");
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2030, 12, 31);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    private LoanChargeRepository loanChargeRepository;
    private LoanDailyLateFeeRepository loanDailyLateFeeRepository;
    private ConfigurationDomainService configurationDomainService;
    private BusinessEventNotifierService businessEventNotifierService;
    private JdbcTemplate jdbcTemplate;
    private final List<Object> principalReductionRows = new ArrayList<>();
    private LoanRepaymentScheduleInstallment installment;
    private LoanDailyLateFeeService service;
    private Loan loan;

    @BeforeEach
    void setUpMoneyHelper() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        final HashMap<BusinessDateType, LocalDate> businessDates = new HashMap<>();
        businessDates.put(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE);
        businessDates.put(BusinessDateType.COB_DATE, BUSINESS_DATE.minusDays(1));
        ThreadLocalContextUtil.setBusinessDates(businessDates);
    }

    @AfterEach
    void resetMoneyHelper() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void calculatesDailyLateFeeRateWithThirtyDayCommercialMonth() {
        final BigDecimal dailyRate = LoanDailyLateFeeService.calculateDailyLateFeeRate(new BigDecimal("2"), DaysInMonthType.DAYS_30,
                LocalDate.of(2026, 4, 1));
        final BigDecimal dailyPenaltyAmount = new BigDecimal("2000").multiply(dailyRate, MoneyHelper.getMathContext()).setScale(6,
                MoneyHelper.getRoundingMode());
        final BigDecimal postedPenaltyAmount = dailyPenaltyAmount.multiply(new BigDecimal("4")).setScale(6,
                MoneyHelper.getRoundingMode());

        assertEquals(0, new BigDecimal("0.000666666667").compareTo(dailyRate));
        assertEquals(0, new BigDecimal("5.33").compareTo(postedPenaltyAmount.setScale(2, MoneyHelper.getRoundingMode())));
    }

    /**
     * CGLT-181 QA regression: a loan carried penalty charges that are not tracked in m_loan_daily_late_fee (legacy
     * monthly overdue charges, manual "Add Loan Charge" penalties). The cap must be enforced against the loan's total
     * life-to-date penalty charges, so daily late fees may only accrue up to (disbursed principal - other penalties).
     */
    @Test
    void dailyLateFeesRespectCapWhenLoanHasPenaltyChargesOutsideDailyMetadata() {
        setUpLoanFixture(new BigDecimal("27.97"));

        this.service.syncDailyLateFeesForLoan(LOAN_ID, BUSINESS_DATE);

        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository, atLeastOnce()).saveAndFlush(chargeCaptor.capture());
        BigDecimal totalDailyLateFees = BigDecimal.ZERO;
        for (LoanCharge dailyLateFeeCharge : chargeCaptor.getAllValues()) {
            totalDailyLateFees = totalDailyLateFees.add(dailyLateFeeCharge.amount());
        }

        assertEquals(0, new BigDecimal("4972.03").compareTo(totalDailyLateFees.setScale(2, MoneyHelper.getRoundingMode())),
                "daily late fees must stop at cap minus pre-existing penalty charges, but accrued " + totalDailyLateFees);
    }

    /**
     * Installment due on the 15th, 5-day grace, so the first post is the 21st. The charge is 2% of the overdue
     * principal, once. Running again before the next month does not add another charge.
     */
    @Test
    void monthlyPenaltyIsPercentageOfOverduePrincipalOnTheGraceDate() {
        setUpLoanFixture(BigDecimal.ZERO);

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 1, 23));

        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository, times(1)).saveAndFlush(chargeCaptor.capture());
        final LoanCharge monthCharge = chargeCaptor.getValue();
        assertTrue(monthCharge.isPenaltyCharge(), "the monthly late fee must post as a penalty charge");
        assertEquals(LocalDate.of(2026, 1, 21), monthCharge.getDueLocalDate());
        assertEquals(0, new BigDecimal("100.00").compareTo(monthCharge.amount()),
                "the charge is 2% of the 5,000 principal that is already due");
        verify(this.loanDailyLateFeeRepository, times(1)).save(any(LoanDailyLateFee.class));
    }

    /**
     * The job runs every day. A later day in the same month must leave the posted charge as it is. The next 2% is the
     * following month, on the same grace day, and only if the principal is still due.
     */
    @Test
    void laterDayInTheSameMonthDoesNotPostAgain() {
        setUpLoanFixture(BigDecimal.ZERO);
        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 1, 23));

        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository).saveAndFlush(chargeCaptor.capture());
        final LoanCharge januaryCharge = chargeCaptor.getValue();

        final ArgumentCaptor<LoanDailyLateFee> metadataCaptor = ArgumentCaptor.forClass(LoanDailyLateFee.class);
        verify(this.loanDailyLateFeeRepository, times(1)).save(metadataCaptor.capture());
        when(this.loanDailyLateFeeRepository.findByLoanIdAndActiveTrueOrderByPenaltyDateAsc(LOAN_ID))
                .thenReturn(metadataCaptor.getAllValues());

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 1, 24));

        verify(this.loanChargeRepository, times(1)).saveAndFlush(any(LoanCharge.class));
        assertEquals(0, new BigDecimal("100.00").compareTo(januaryCharge.amount()));
        assertEquals(LocalDate.of(2026, 1, 21), januaryCharge.getDueLocalDate());

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 2, 21));

        verify(this.loanChargeRepository, times(2)).saveAndFlush(chargeCaptor.capture());
        final LoanCharge februaryCharge = chargeCaptor.getAllValues().get(chargeCaptor.getAllValues().size() - 1);
        assertEquals(LocalDate.of(2026, 2, 21), februaryCharge.getDueLocalDate());
        assertEquals(0, new BigDecimal("100.00").compareTo(februaryCharge.amount()));
    }

    /**
     * A later installment joins the base only once its own grace has ended. The charge that month is 2% of every
     * installment whose principal is already due, posted once.
     */
    @Test
    void monthlyPenaltyUsesTotalPrincipalAlreadyDue() {
        setUpMultiInstallmentLoanFixture(LocalDate.of(2024, 3, 7));

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2024, 3, 7));

        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository, times(2)).saveAndFlush(chargeCaptor.capture());
        final List<LoanCharge> charges = chargeCaptor.getAllValues();
        assertEquals(LocalDate.of(2024, 2, 7), charges.get(0).getDueLocalDate());
        assertEquals(0, new BigDecimal("16.67").compareTo(charges.get(0).amount()),
                "February includes only the first installment");
        assertEquals(LocalDate.of(2024, 3, 7), charges.get(1).getDueLocalDate());
        assertEquals(0, new BigDecimal("33.33").compareTo(charges.get(1).amount()),
                "March includes the first and second installments");
    }

    /** AC3: no penalty accrues between the due date and the end of the grace period. */
    @Test
    void noDailyLateFeeAccruesWithinGracePeriod() {
        setUpLoanFixture(BigDecimal.ZERO);

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 1, 20));

        verify(this.loanChargeRepository, never()).saveAndFlush(any(LoanCharge.class));
    }

    /** AC3: the grace period is read from the penalty-wait-period configuration, not hardcoded to 5 days. */
    @Test
    void gracePeriodComesFromConfiguration() {
        setUpLoanFixture(BigDecimal.ZERO);
        when(this.configurationDomainService.retrievePenaltyWaitPeriod()).thenReturn(3L);

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 1, 19));

        // with the default 5-day wait nothing would accrue on the 19th; with 3 days the first penalty day is the 19th
        verify(this.loanChargeRepository, times(1)).saveAndFlush(any(LoanCharge.class));
    }

    /** AC2: once the overdue principal is fully repaid, no further daily late fees accrue. */
    @Test
    void accrualStopsWhenOverduePrincipalIsRepaid() throws Exception {
        setUpLoanFixture(BigDecimal.ZERO);
        ReflectionTestUtils.setField(this.installment, "id", 10L);
        this.principalReductionRows.add(principalReductionEvent(10L, LocalDate.of(2026, 1, 23), DISBURSED_PRINCIPAL));

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2026, 2, 28));

        // paid on the 23rd, after the 21 January post. February's principal is already zero, so no second charge.
        verify(this.loanChargeRepository, times(1)).saveAndFlush(any(LoanCharge.class));
    }

    /**
     * Cron path (job 12 "Apply penalty to overdue loans"): the overdue-charge entry point accrues up to the business
     * date, stops exactly at the disbursed-principal cap (AC4) and publishes the apply-overdue-charge business events.
     */
    @Test
    void cronEntryPointAccruesToCapAndPublishesBusinessEvents() {
        setUpLoanFixture(BigDecimal.ZERO);

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository, atLeastOnce()).saveAndFlush(chargeCaptor.capture());
        BigDecimal totalDailyLateFees = BigDecimal.ZERO;
        for (LoanCharge dailyLateFeeCharge : chargeCaptor.getAllValues()) {
            totalDailyLateFees = totalDailyLateFees.add(dailyLateFeeCharge.amount());
        }
        assertEquals(0, DISBURSED_PRINCIPAL.compareTo(totalDailyLateFees.setScale(2, MoneyHelper.getRoundingMode())),
                "cron accrual must stop exactly at the disbursed-principal cap, but accrued " + totalDailyLateFees);
        verify(this.businessEventNotifierService).notifyPreBusinessEvent(any(LoanApplyOverdueChargeBusinessEvent.class));
        verify(this.businessEventNotifierService).notifyPostBusinessEvent(any(LoanApplyOverdueChargeBusinessEvent.class));
    }

    /**
     * AC4 across a multi-installment schedule: a 5,000 loan over 6 monthly installments, never repaid, run for years of
     * arrears must stop its life-to-date penalty exactly at the disbursed principal (5,000) and never exceed it.
     */
    @Test
    void multiInstallmentPenaltyStopsExactlyAtDisbursedPrincipalCap() {
        setUpMultiInstallmentLoanFixture(LocalDate.of(2031, 12, 31));

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2031, 12, 31));

        final BigDecimal totalDailyLateFees = capturedTotalDailyLateFees();

        assertEquals(0, DISBURSED_PRINCIPAL.compareTo(totalDailyLateFees.setScale(2, MoneyHelper.getRoundingMode())),
                "long-run accrual must stop exactly at the 5,000 disbursed-principal cap, but accrued " + totalDailyLateFees);
    }

    /**
     * CGLT-658: a repayment can only ever hand out the installment roll-up, so if the charge row and its installment
     * allocations disagree the residue is left on the charge, keeps it unpaid and blocks the loan from closing at zero
     * outstanding. Every daily late fee must therefore be stored at currency precision and equal the sum of its
     * allocations exactly.
     */
    @Test
    void dailyLateFeeChargeAmountEqualsSumOfInstallmentAllocationsAtCurrencyPrecision() {
        setUpMultiInstallmentLoanFixture(LocalDate.of(2031, 12, 31));

        this.service.syncDailyLateFeesForLoan(LOAN_ID, LocalDate.of(2031, 12, 31));

        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository, atLeastOnce()).saveAndFlush(chargeCaptor.capture());
        for (LoanCharge dailyLateFeeCharge : chargeCaptor.getAllValues()) {
            assertTrue(dailyLateFeeCharge.amount().stripTrailingZeros().scale() <= 2,
                    "daily late fee must be stored at currency precision, but was " + dailyLateFeeCharge.amount());
            BigDecimal allocatedToInstallments = BigDecimal.ZERO;
            for (LoanInstallmentCharge installmentCharge : dailyLateFeeCharge.installmentCharges()) {
                assertTrue(installmentCharge.getAmount().stripTrailingZeros().scale() <= 2,
                        "installment allocation must be at currency precision, but was " + installmentCharge.getAmount());
                allocatedToInstallments = allocatedToInstallments.add(installmentCharge.getAmount());
            }
            assertEquals(0, dailyLateFeeCharge.amount().compareTo(allocatedToInstallments),
                    "charge amount " + dailyLateFeeCharge.amount() + " must equal the installment roll-up "
                            + allocatedToInstallments);
        }
    }

    /**
     * CGLT-658: the same invariant must hold even when the daily amounts arrive at a finer scale than the currency
     * supports - that is the state of any environment still computing late fees at storage precision (6 dp on a 2 dp
     * currency). The charge sink normalises, so no sub-cent residue can reach m_loan_charge.
     */
    @Test
    void chargeCreationNormalisesSubCurrencyPrecisionAllocations() throws Exception {
        setUpMultiInstallmentLoanFixture(LocalDate.of(2031, 12, 31));
        final List<LoanRepaymentScheduleInstallment> installments = this.loan.getRepaymentScheduleInstallments();

        final LoanCharge dailyLateFeeCharge = createDailyLateFeeCharge(new BigDecimal("107.526877"),
                List.of(allocation(installments.get(0), new BigDecimal("55.555553")),
                        allocation(installments.get(1), new BigDecimal("51.971324"))));

        assertEquals(0, new BigDecimal("107.53").compareTo(dailyLateFeeCharge.amount()),
                "charge must be rounded to currency precision, but was " + dailyLateFeeCharge.amount());
        assertTrue(dailyLateFeeCharge.amount().stripTrailingZeros().scale() <= 2,
                "charge must carry no sub-cent precision, but was " + dailyLateFeeCharge.amount());
        BigDecimal allocatedToInstallments = BigDecimal.ZERO;
        for (LoanInstallmentCharge installmentCharge : dailyLateFeeCharge.installmentCharges()) {
            assertTrue(installmentCharge.getAmount().stripTrailingZeros().scale() <= 2,
                    "installment allocation must be at currency precision, but was " + installmentCharge.getAmount());
            allocatedToInstallments = allocatedToInstallments.add(installmentCharge.getAmount());
        }
        assertEquals(0, dailyLateFeeCharge.amount().compareTo(allocatedToInstallments),
                "charge amount " + dailyLateFeeCharge.amount() + " must equal the installment roll-up " + allocatedToInstallments);
    }

    private LoanCharge createDailyLateFeeCharge(final BigDecimal dailyPenaltyAmount, final List<Object> installmentAllocations)
            throws Exception {
        final Method createCharge = LoanDailyLateFeeService.class.getDeclaredMethod("createDailyLateFeeCharge", Loan.class, Charge.class,
                LocalDate.class, BigDecimal.class, List.class);
        createCharge.setAccessible(true);
        final Charge chargeDefinition = this.loan.getLoanProduct().getLoanProductCharges().get(0);
        return (LoanCharge) createCharge.invoke(this.service, this.loan, chargeDefinition, LocalDate.of(2024, 2, 7), dailyPenaltyAmount,
                installmentAllocations);
    }

    private Object allocation(final LoanRepaymentScheduleInstallment installment, final BigDecimal penaltyAmount) throws Exception {
        final Class<?> allocationClass = Class
                .forName("org.apache.fineract.portfolio.loanaccount.service.LoanDailyLateFeeService$DailyLateFeeInstallmentAllocation");
        final Constructor<?> constructor = allocationClass.getDeclaredConstructor(LoanRepaymentScheduleInstallment.class, BigDecimal.class);
        constructor.setAccessible(true);
        return constructor.newInstance(installment, penaltyAmount);
    }

    private BigDecimal capturedTotalDailyLateFees() {
        final ArgumentCaptor<LoanCharge> chargeCaptor = ArgumentCaptor.forClass(LoanCharge.class);
        verify(this.loanChargeRepository, atLeastOnce()).saveAndFlush(chargeCaptor.capture());
        BigDecimal totalDailyLateFees = BigDecimal.ZERO;
        for (LoanCharge dailyLateFeeCharge : chargeCaptor.getAllValues()) {
            totalDailyLateFees = totalDailyLateFees.add(dailyLateFeeCharge.amount());
        }
        return totalDailyLateFees;
    }

    private Object principalReductionEvent(final Long installmentId, final LocalDate transactionDate, final BigDecimal principalPortion)
            throws Exception {
        final Class<?> eventClass = Class
                .forName("org.apache.fineract.portfolio.loanaccount.service.LoanDailyLateFeeService$PrincipalReductionEvent");
        final Constructor<?> constructor = eventClass.getDeclaredConstructor(Long.class, LocalDate.class, BigDecimal.class);
        constructor.setAccessible(true);
        return constructor.newInstance(installmentId, transactionDate, principalPortion);
    }

    @Test
    void manualPenaltyChargeBreachingCapIsRejected() {
        setUpLoanFixture(new BigDecimal("4980"));

        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> this.service.validatePenaltyChargeAgainstCap(this.loan, new BigDecimal("30")));
    }

    @Test
    void manualPenaltyChargeUpToCapIsAllowed() {
        setUpLoanFixture(new BigDecimal("4980"));

        assertDoesNotThrow(() -> this.service.validatePenaltyChargeAgainstCap(this.loan, new BigDecimal("20")));
    }

    @Test
    void noDailyLateFeesAccrueWhenExistingPenaltiesAlreadyAtCap() {
        setUpLoanFixture(DISBURSED_PRINCIPAL);

        this.service.syncDailyLateFeesForLoan(LOAN_ID, BUSINESS_DATE);

        verify(this.loanChargeRepository, never()).saveAndFlush(any(LoanCharge.class));
    }

    /**
     * Active loan of 5,000 disbursed across 6 equal monthly installments (due 2024-02-01 .. 2024-07-01), 2% monthly
     * overdue penalty, default 5-day grace, nothing ever repaid. The business date is set to {@code businessDate} so
     * accrual runs the full arrears window. No pre-existing penalty charges (all penalty is daily late fee).
     */
    private void setUpMultiInstallmentLoanFixture(final LocalDate businessDate) {
        final HashMap<BusinessDateType, LocalDate> businessDates = new HashMap<>();
        businessDates.put(BusinessDateType.BUSINESS_DATE, businessDate);
        businessDates.put(BusinessDateType.COB_DATE, businessDate.minusDays(1));
        ThreadLocalContextUtil.setBusinessDates(businessDates);

        final MonetaryCurrency currency = new MonetaryCurrency("KES", 2, 0);

        final Charge chargeDefinition = mock(Charge.class);
        when(chargeDefinition.isActive()).thenReturn(true);
        when(chargeDefinition.isLoanCharge()).thenReturn(true);
        when(chargeDefinition.isPenalty()).thenReturn(true);
        when(chargeDefinition.getChargeTimeType()).thenReturn(ChargeTimeType.OVERDUE_INSTALLMENT.getValue());
        when(chargeDefinition.getChargeCalculation()).thenReturn(ChargeCalculationType.PERCENT_OF_AMOUNT.getValue());
        when(chargeDefinition.getAmount()).thenReturn(new BigDecimal("2"));
        when(chargeDefinition.getId()).thenReturn(99L);
        when(chargeDefinition.getCurrencyCode()).thenReturn("KES");
        when(chargeDefinition.getChargePaymentMode()).thenReturn(0);

        final LoanProduct loanProduct = mock(LoanProduct.class);
        when(loanProduct.getLoanProductCharges()).thenReturn(List.of(chargeDefinition));

        final LoanProductRelatedDetail productRelatedDetail = mock(LoanProductRelatedDetail.class);
        when(productRelatedDetail.fetchDaysInMonthType()).thenReturn(DaysInMonthType.DAYS_30);
        when(productRelatedDetail.isInterestRecalculationEnabled()).thenReturn(false);

        this.loan = mock(Loan.class);
        final LocalDate[] dueDates = { LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 1), LocalDate.of(2024, 4, 1),
                LocalDate.of(2024, 5, 1), LocalDate.of(2024, 6, 1), LocalDate.of(2024, 7, 1) };
        // 5,000 principal split into 2-dp installments that sum exactly to 5,000
        final BigDecimal[] principals = { new BigDecimal("833.33"), new BigDecimal("833.33"), new BigDecimal("833.33"),
                new BigDecimal("833.33"), new BigDecimal("833.33"), new BigDecimal("833.35") };
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
        for (int i = 0; i < dueDates.length; i++) {
            final LoanRepaymentScheduleInstallment scheduleInstallment = new LoanRepaymentScheduleInstallment(this.loan, i + 1,
                    dueDates[i].minusMonths(1), dueDates[i], principals[i], BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, null);
            ReflectionTestUtils.setField(scheduleInstallment, "id", (long) (i + 1));
            installments.add(scheduleInstallment);
        }
        final LoanRepaymentScheduleInstallment lastInstallment = installments.get(installments.size() - 1);

        when(this.loan.getId()).thenReturn(LOAN_ID);
        when(this.loan.status()).thenReturn(LoanStatus.ACTIVE);
        when(this.loan.getCurrency()).thenReturn(currency);
        when(this.loan.hasCurrencyCodeOf("KES")).thenReturn(true);
        when(this.loan.getDisbursedAmount()).thenReturn(DISBURSED_PRINCIPAL);
        when(this.loan.getLoanProduct()).thenReturn(loanProduct);
        when(this.loan.getLoanProductRelatedDetail()).thenReturn(productRelatedDetail);
        when(this.loan.repaymentScheduleDetail()).thenReturn(productRelatedDetail);
        when(this.loan.getRepaymentScheduleInstallments()).thenReturn(installments);
        when(this.loan.fetchRepaymentScheduleInstallment(anyInt())).thenReturn(lastInstallment);
        when(this.loan.charges()).thenReturn(new HashSet<>());
        when(this.loan.findExistingTransactionIds()).thenReturn(new ArrayList<>());
        when(this.loan.findExistingReversedTransactionIds()).thenReturn(new ArrayList<>());
        when(this.loan.fetchInterestRecalculateFromDate()).thenReturn(businessDate);
        when(this.loan.reprocessTransactions()).thenReturn(null);
        when(this.loan.isUpfrontAccrualAccountingEnabledOnLoanProduct()).thenReturn(false);

        final LoanAssembler loanAssembler = mock(LoanAssembler.class);
        when(loanAssembler.assembleFrom(LOAN_ID)).thenReturn(this.loan);

        this.loanChargeRepository = mock(LoanChargeRepository.class);
        this.loanDailyLateFeeRepository = mock(LoanDailyLateFeeRepository.class);
        when(this.loanDailyLateFeeRepository.findByLoanIdAndActiveTrueOrderByPenaltyDateAsc(LOAN_ID)).thenReturn(Collections.emptyList());
        when(this.loanDailyLateFeeRepository.findByLoanIdAndChargeIdAndPenaltyDate(any(), any(), any())).thenReturn(Optional.empty());

        this.configurationDomainService = mock(ConfigurationDomainService.class);
        when(this.configurationDomainService.retrievePenaltyWaitPeriod()).thenReturn(5L);

        final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository = mock(ApplicationCurrencyRepositoryWrapper.class);
        when(applicationCurrencyRepository.findOneWithNotFoundDetection(any(MonetaryCurrency.class)))
                .thenReturn(mock(ApplicationCurrency.class));

        this.jdbcTemplate = mock(JdbcTemplate.class);
        this.principalReductionRows.clear();
        doAnswer(invocation -> new ArrayList<>(this.principalReductionRows)).when(this.jdbcTemplate).query(anyString(), any(RowMapper.class),
                any());

        this.businessEventNotifierService = mock(BusinessEventNotifierService.class);

        this.service = new LoanDailyLateFeeService(loanAssembler, mock(LoanRepositoryWrapper.class), mock(LoanTransactionRepository.class),
                this.loanChargeRepository, this.loanDailyLateFeeRepository, mock(ChargeRepositoryWrapper.class),
                applicationCurrencyRepository, mock(JournalEntryWritePlatformService.class), this.configurationDomainService,
                mock(AccountAssociationsReadPlatformService.class), mock(AccountTransferRepository.class),
                this.businessEventNotifierService, mock(LoanUtilService.class), mock(LoanScheduleHistoryWritePlatformService.class),
                mock(LoanAccountDomainService.class), this.jdbcTemplate, mock(LoanReplayNoteWriter.class));
    }

    /**
     * Builds a service with an active loan whose single 5,000 principal installment fell due on 2026-01-15 and was
     * never repaid, plus one pre-existing active penalty charge of {@code existingPenaltyAmount} that has no
     * m_loan_daily_late_fee metadata.
     */
    private void setUpLoanFixture(final BigDecimal existingPenaltyAmount) {
        final MonetaryCurrency currency = new MonetaryCurrency("KES", 2, 0);

        final Charge chargeDefinition = mock(Charge.class);
        when(chargeDefinition.isActive()).thenReturn(true);
        when(chargeDefinition.isLoanCharge()).thenReturn(true);
        when(chargeDefinition.isPenalty()).thenReturn(true);
        when(chargeDefinition.getChargeTimeType()).thenReturn(ChargeTimeType.OVERDUE_INSTALLMENT.getValue());
        when(chargeDefinition.getChargeCalculation()).thenReturn(ChargeCalculationType.PERCENT_OF_AMOUNT.getValue());
        when(chargeDefinition.getAmount()).thenReturn(new BigDecimal("2"));
        when(chargeDefinition.getId()).thenReturn(99L);
        when(chargeDefinition.getCurrencyCode()).thenReturn("KES");
        when(chargeDefinition.getChargePaymentMode()).thenReturn(0);

        final LoanProduct loanProduct = mock(LoanProduct.class);
        when(loanProduct.getLoanProductCharges()).thenReturn(List.of(chargeDefinition));

        final LoanProductRelatedDetail productRelatedDetail = mock(LoanProductRelatedDetail.class);
        when(productRelatedDetail.fetchDaysInMonthType()).thenReturn(DaysInMonthType.DAYS_30);
        when(productRelatedDetail.isInterestRecalculationEnabled()).thenReturn(false);

        final LoanCharge existingPenaltyCharge = mock(LoanCharge.class);
        when(existingPenaltyCharge.isPenaltyCharge()).thenReturn(true);
        when(existingPenaltyCharge.isActive()).thenReturn(true);
        when(existingPenaltyCharge.amount()).thenReturn(existingPenaltyAmount);
        final Set<LoanCharge> loanCharges = new HashSet<>();
        loanCharges.add(existingPenaltyCharge);

        this.loan = mock(Loan.class);
        this.installment = new LoanRepaymentScheduleInstallment(this.loan, 1, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 15),
                DISBURSED_PRINCIPAL, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, null);
        final LoanRepaymentScheduleInstallment installment = this.installment;
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
        installments.add(installment);

        when(this.loan.getId()).thenReturn(LOAN_ID);
        when(this.loan.status()).thenReturn(LoanStatus.ACTIVE);
        when(this.loan.getCurrency()).thenReturn(currency);
        when(this.loan.hasCurrencyCodeOf("KES")).thenReturn(true);
        when(this.loan.getDisbursedAmount()).thenReturn(DISBURSED_PRINCIPAL);
        when(this.loan.getLoanProduct()).thenReturn(loanProduct);
        when(this.loan.getLoanProductRelatedDetail()).thenReturn(productRelatedDetail);
        when(this.loan.repaymentScheduleDetail()).thenReturn(productRelatedDetail);
        when(this.loan.getRepaymentScheduleInstallments()).thenReturn(installments);
        when(this.loan.fetchRepaymentScheduleInstallment(anyInt())).thenReturn(installment);
        when(this.loan.charges()).thenReturn(loanCharges);
        when(this.loan.findExistingTransactionIds()).thenReturn(new ArrayList<>());
        when(this.loan.findExistingReversedTransactionIds()).thenReturn(new ArrayList<>());
        when(this.loan.fetchInterestRecalculateFromDate()).thenReturn(BUSINESS_DATE);
        when(this.loan.reprocessTransactions()).thenReturn(null);
        when(this.loan.isUpfrontAccrualAccountingEnabledOnLoanProduct()).thenReturn(false);

        final LoanAssembler loanAssembler = mock(LoanAssembler.class);
        when(loanAssembler.assembleFrom(LOAN_ID)).thenReturn(this.loan);

        this.loanChargeRepository = mock(LoanChargeRepository.class);
        this.loanDailyLateFeeRepository = mock(LoanDailyLateFeeRepository.class);
        when(this.loanDailyLateFeeRepository.findByLoanIdAndActiveTrueOrderByPenaltyDateAsc(LOAN_ID))
                .thenReturn(Collections.emptyList());
        when(this.loanDailyLateFeeRepository.findByLoanIdAndChargeIdAndPenaltyDate(any(), any(), any()))
                .thenReturn(Optional.empty());

        this.configurationDomainService = mock(ConfigurationDomainService.class);
        when(this.configurationDomainService.retrievePenaltyWaitPeriod()).thenReturn(5L);

        final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository = mock(ApplicationCurrencyRepositoryWrapper.class);
        when(applicationCurrencyRepository.findOneWithNotFoundDetection(any(MonetaryCurrency.class)))
                .thenReturn(mock(ApplicationCurrency.class));

        this.jdbcTemplate = mock(JdbcTemplate.class);
        this.principalReductionRows.clear();
        doAnswer(invocation -> new ArrayList<>(this.principalReductionRows)).when(this.jdbcTemplate).query(anyString(),
                any(RowMapper.class), any());

        this.businessEventNotifierService = mock(BusinessEventNotifierService.class);

        this.service = new LoanDailyLateFeeService(loanAssembler, mock(LoanRepositoryWrapper.class),
                mock(LoanTransactionRepository.class), this.loanChargeRepository, this.loanDailyLateFeeRepository,
                mock(ChargeRepositoryWrapper.class), applicationCurrencyRepository, mock(JournalEntryWritePlatformService.class),
                this.configurationDomainService, mock(AccountAssociationsReadPlatformService.class),
                mock(AccountTransferRepository.class), this.businessEventNotifierService, mock(LoanUtilService.class),
                mock(LoanScheduleHistoryWritePlatformService.class), mock(LoanAccountDomainService.class), this.jdbcTemplate,
                mock(LoanReplayNoteWriter.class));
    }
}
