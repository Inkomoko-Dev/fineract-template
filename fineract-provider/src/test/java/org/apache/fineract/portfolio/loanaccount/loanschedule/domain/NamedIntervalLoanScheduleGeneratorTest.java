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
package org.apache.fineract.portfolio.loanaccount.loanschedule.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.workingdays.domain.WorkingDays;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargePaymentMode;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.common.domain.DaysInMonthType;
import org.apache.fineract.portfolio.common.domain.DaysInYearType;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanproduct.domain.AmortizationMethod;
import org.apache.fineract.portfolio.loanproduct.domain.InterestCalculationPeriodMethod;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Schedule generation for quarterly (every 3 months) and semi-annual (every 6 months) repayments.
 */
class NamedIntervalLoanScheduleGeneratorTest {

    private static final LocalDate DISBURSED = LocalDate.of(2026, 1, 15);
    private static final LocalDate FIRST_REPAYMENT = LocalDate.of(2026, 7, 15);
    private static final BigDecimal PRINCIPAL = new BigDecimal("12000");

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
    }

    @Test
    void twelveMonthQuarterlyFlatScheduleHasFourInstallmentsThreeMonthsApart() throws Exception {
        assertNamedIntervalSchedule(InterestMethod.FLAT, 3, 4, LocalDate.of(2026, 7, 15), LocalDate.of(2026, 10, 15),
                LocalDate.of(2027, 1, 15), LocalDate.of(2027, 4, 15));
    }

    @Test
    void twelveMonthQuarterlyDecliningScheduleHasFourInstallmentsThreeMonthsApart() throws Exception {
        assertNamedIntervalSchedule(InterestMethod.DECLINING_BALANCE, 3, 4, LocalDate.of(2026, 7, 15), LocalDate.of(2026, 10, 15),
                LocalDate.of(2027, 1, 15), LocalDate.of(2027, 4, 15));
    }

    @Test
    void twelveMonthSemiAnnualFlatScheduleHasTwoInstallmentsSixMonthsApart() throws Exception {
        assertNamedIntervalSchedule(InterestMethod.FLAT, 6, 2, LocalDate.of(2026, 7, 15), LocalDate.of(2027, 1, 15));
    }

    @Test
    void twelveMonthSemiAnnualDecliningScheduleHasTwoInstallmentsSixMonthsApart() throws Exception {
        assertNamedIntervalSchedule(InterestMethod.DECLINING_BALANCE, 6, 2, LocalDate.of(2026, 7, 15), LocalDate.of(2027, 1, 15));
    }

    @Test
    void icConvertedTwelveMonthSemiAnnualTermProducesTwoInstallmentsSixMonthsApart() throws Exception {
        final Integer months = PeriodFrequencyType.MONTHS.getValue();
        final int installments = LoanRepaymentFrequency.installmentsForRecommendedTerm(12, months, 6, months);
        assertEquals(2, installments);
        assertNamedIntervalSchedule(InterestMethod.FLAT, 6, installments, LocalDate.of(2026, 7, 15), LocalDate.of(2027, 1, 15));
    }

    @Test
    void icConvertedOneYearQuarterlyTermProducesFourInstallmentsThreeMonthsApart() throws Exception {
        final Integer months = PeriodFrequencyType.MONTHS.getValue();
        final Integer years = PeriodFrequencyType.YEARS.getValue();
        final int installments = LoanRepaymentFrequency.installmentsForRecommendedTerm(1, years, 3, months);
        assertEquals(4, installments);
        assertNamedIntervalSchedule(InterestMethod.DECLINING_BALANCE, 3, installments, LocalDate.of(2026, 7, 15),
                LocalDate.of(2026, 10, 15), LocalDate.of(2027, 1, 15), LocalDate.of(2027, 4, 15));
    }

    @Test
    void quarterlyFlatScheduleRejectsPrincipalGraceCoveringEveryInstallment() {
        final ExecutionException exception = assertThrows(ExecutionException.class, () -> generate(InterestMethod.FLAT, 3, 2, 2));
        assertEquals(PlatformApiDataValidationException.class, exception.getCause().getClass());
    }

    @Test
    void quarterlyFlatScheduleAmortizesPrincipalAfterGrace() throws Exception {
        final List<LoanScheduleModelPeriod> periods = generate(InterestMethod.FLAT, 3, 6, 2);
        assertEquals(6, periods.size());
        assertEquals(0, BigDecimal.ZERO.compareTo(totalPrincipal(periods.subList(0, 2))));
        assertEquals(0, PRINCIPAL.compareTo(totalPrincipal(periods)));
        for (int i = 0; i < periods.size(); i++) {
            assertEquals(FIRST_REPAYMENT.plusMonths(3L * i), periods.get(i).periodDueDate());
        }
    }

    @Test
    void quarterlyFlatInterestUsesTwelveMonthsWhenIcTermIsOneYear() throws Exception {
        assertFlatInterest(1, PeriodFrequencyType.YEARS, 3, "5000");
        assertFlatInterest(12, PeriodFrequencyType.MONTHS, 3, "5000");
    }

    @Test
    void semiAnnualFlatInterestUsesTwentyFourMonthsWhenIcTermIsTwoYears() throws Exception {
        assertFlatInterest(2, PeriodFrequencyType.YEARS, 6, "10000");
        assertFlatInterest(24, PeriodFrequencyType.MONTHS, 6, "10000");
    }

    @Test
    void extraRepaymentWithinTheSameQuarterlyTermDoesNotIncreaseFlatInterest() throws Exception {
        final var terms = terms(InterestMethod.FLAT, 3, 4, 12, PeriodFrequencyType.MONTHS, new BigDecimal("200000"),
                DISBURSED.plusMonths(3));
        ReflectionTestUtils.setField(terms, "actualNumberOfRepayments", 5);
        final Money interest = terms.calculateTotalInterestCharged(new DefaultPaymentPeriodsInOneYearCalculator(),
                new MathContext(8, RoundingMode.HALF_EVEN));
        assertEquals(0, new BigDecimal("20000").compareTo(interest.getAmount()), () -> "term interest: " + interest.getAmount());
    }

    @Test
    void semiAnnualPrincipalGraceDefersOneInstallmentAndFeesFollowBothDueDates() throws Exception {
        final var fee = LoanCharge.createNewWithoutLoan(mock(Charge.class), PRINCIPAL, new BigDecimal("150"),
                ChargeTimeType.INSTALMENT_FEE, ChargeCalculationType.FLAT, null, ChargePaymentMode.REGULAR, 2);
        final var periods = generate(InterestMethod.FLAT, 6, 2, 1, 12, PeriodFrequencyType.MONTHS, PRINCIPAL, FIRST_REPAYMENT,
                Set.of(fee));
        assertEquals(2, periods.size());
        assertEquals(0, BigDecimal.ZERO.compareTo(periods.get(0).principalDue()));
        assertEquals(0, PRINCIPAL.compareTo(periods.get(1).principalDue()));
        for (int i = 0; i < periods.size(); i++) {
            assertEquals(FIRST_REPAYMENT.plusMonths(6L * i), periods.get(i).periodDueDate());
            assertEquals(0, new BigDecimal("150").compareTo(periods.get(i).feeChargesDue()));
        }
    }

    private void assertFlatInterest(final int term, final PeriodFrequencyType unit, final int interval, final String interest)
            throws Exception {
        final BigDecimal principal = new BigDecimal("200000");
        final int installments = LoanRepaymentFrequency.installmentsForRecommendedTerm(term, unit.getValue(), interval,
                PeriodFrequencyType.MONTHS.getValue());
        final List<LoanScheduleModelPeriod> periods = generate(InterestMethod.FLAT, interval, installments, 0, term, unit, principal,
                DISBURSED.plusMonths(interval), Set.of());
        assertEquals(4, periods.size());
        assertEquals(0, principal.compareTo(totalPrincipal(periods)));
        for (int i = 0; i < periods.size(); i++) {
            assertEquals(DISBURSED.plusMonths((long) interval * (i + 1)), periods.get(i).periodDueDate());
            assertEquals(0, new BigDecimal(interest).compareTo(periods.get(i).interestDue()), "interest for installment " + (i + 1) + ": " + periods.get(i).interestDue());
        }
    }

    private void assertNamedIntervalSchedule(final InterestMethod interestMethod, final int repayEvery, final int expectedInstallments,
            final LocalDate... expectedDueDates) throws Exception {
        final List<LoanScheduleModelPeriod> periods = generate(interestMethod, repayEvery, expectedInstallments);

        assertEquals(expectedInstallments, periods.size());
        assertEquals(expectedDueDates.length, periods.size());
        for (int i = 0; i < expectedDueDates.length; i++) {
            assertEquals(expectedDueDates[i], periods.get(i).periodDueDate());
        }
        assertEquals(0, PRINCIPAL.compareTo(totalPrincipal(periods)), "principal must amortize fully");
    }

    private static List<LoanScheduleModelPeriod> generate(final InterestMethod interestMethod, final int repayEvery,
            final int numberOfRepayments) throws Exception {
        return generate(interestMethod, repayEvery, numberOfRepayments, 0);
    }

    private static List<LoanScheduleModelPeriod> generate(final InterestMethod interestMethod, final int repayEvery,
            final int numberOfRepayments, final int principalGrace) throws Exception {
        return generate(interestMethod, repayEvery, numberOfRepayments, principalGrace, numberOfRepayments * repayEvery,
                PeriodFrequencyType.MONTHS, PRINCIPAL, FIRST_REPAYMENT, Set.of());
    }

    private static List<LoanScheduleModelPeriod> generate(final InterestMethod interestMethod, final int repayEvery,
            final int numberOfRepayments, final int principalGrace, final int term, final PeriodFrequencyType unit,
            final BigDecimal amount, final LocalDate firstRepayment, final Set<LoanCharge> fees) throws Exception {
        final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            final Thread t = new Thread(r, "named-interval-schedule-generator");
            t.setDaemon(true);
            return t;
        });
        try {
            final Future<List<LoanScheduleModelPeriod>> future = executor.submit(() -> {
                ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
                ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 1, 15))));
                final LoanApplicationTerms terms = terms(interestMethod, repayEvery, numberOfRepayments, term, unit, amount, firstRepayment);
                terms.updatePrincipalGrace(principalGrace);
                terms.updatePeriodNumberApplicableForPrincipalOrInterestGrace(1);
                final LoanScheduleGenerator generator = interestMethod.isDecliningBalnce()
                        ? new DecliningBalanceInterestLoanScheduleGenerator()
                        : new FlatInterestLoanScheduleGenerator();
                final LoanScheduleModel model = generator.generate(new MathContext(8, RoundingMode.HALF_EVEN), terms, new HashSet<>(fees),
                        terms.getHolidayDetailDTO());
                final List<LoanScheduleModelPeriod> repayments = new ArrayList<>();
                for (final LoanScheduleModelPeriod period : model.getPeriods()) {
                    if (period.isRepaymentPeriod()) {
                        repayments.add(period);
                    }
                }
                return repayments;
            });
            try {
                return future.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                fail("schedule generation did not terminate within 10s");
                return null;
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static LoanApplicationTerms terms(final InterestMethod interestMethod, final int repayEvery, final int numberOfRepayments,
            final int term, final PeriodFrequencyType unit, final BigDecimal amount, final LocalDate firstRepayment) throws Exception {
        final Constructor<ApplicationCurrency> currencyCtor = ApplicationCurrency.class.getDeclaredConstructor(String.class, String.class,
                int.class, Integer.class, String.class, String.class);
        currencyCtor.setAccessible(true);
        final ApplicationCurrency rwf = currencyCtor.newInstance("RWF", "Rwandan Franc", 2, 0, "currency.RWF", "RF");

        final Constructor<WorkingDays> workingDaysCtor = WorkingDays.class.getDeclaredConstructor(String.class, Integer.class, Boolean.class,
                Boolean.class);
        workingDaysCtor.setAccessible(true);
        final WorkingDays workingDays = workingDaysCtor.newInstance("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,TU,WE,TH,FR,SA,SU", 1, false, false);
        final HolidayDetailDTO holidays = new HolidayDetailDTO(false, new ArrayList<>(), workingDays);

        final Money principal = Money.of(rwf.toData(), amount);
        return LoanApplicationTerms.assembleFrom(rwf, term, unit, numberOfRepayments, repayEvery,
                PeriodFrequencyType.MONTHS, null, null, AmortizationMethod.EQUAL_INSTALLMENTS, interestMethod, new BigDecimal("10"),
                PeriodFrequencyType.YEARS, new BigDecimal("10"), InterestCalculationPeriodMethod.SAME_AS_REPAYMENT_PERIOD, false, principal,
                DISBURSED, firstRepayment, firstRepayment, null, null, null, null, null, principal.zero(), false, null, new ArrayList<>(),
                null, null, DaysInMonthType.DAYS_30, DaysInYearType.DAYS_360, false, null, null, null, null, null, BigDecimal.ZERO, null,
                null, null, amount, new ArrayList<>(), false, null, false, holidays, false, false, false, null, false, false,
                numberOfRepayments);
    }

    private static BigDecimal totalPrincipal(final List<LoanScheduleModelPeriod> periods) {
        return periods.stream().map(LoanScheduleModelPeriod::principalDue).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
