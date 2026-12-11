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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.workingdays.domain.WorkingDays;
import org.apache.fineract.portfolio.common.domain.DaysInMonthType;
import org.apache.fineract.portfolio.common.domain.DaysInYearType;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanSummary;
import org.apache.fineract.portfolio.loanproduct.domain.AmortizationMethod;
import org.apache.fineract.portfolio.loanproduct.domain.InterestCalculationPeriodMethod;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class RescheduleFutureInterestCancellationSnapshotTest {

    private static final BigDecimal PRINCIPAL = new BigDecimal("400000");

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
    void rescheduleSnapshotsTheFutureInterestCancellationBeforeWipingRetainedInstalments() throws Exception {
        final LocalDate disbursement = LocalDate.of(2026, 9, 30);
        final MathContext mathContext = new MathContext(8, RoundingMode.HALF_EVEN);
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, disbursement)));
        try {
            final LoanApplicationTerms terms = terms(disbursement);
            final LoanScheduleGenerator generator = new FlatInterestLoanScheduleGenerator();
            final LoanScheduleModel schedule = generator.generate(mathContext, terms, new HashSet<>(), terms.getHolidayDetailDTO());
            final Loan loan = mock(Loan.class);
            final List<LoanRepaymentScheduleInstallment> installments = schedule.getPeriods().stream()
                    .filter(LoanScheduleModelPeriod::isRepaymentPeriod)
                    .map(period -> new LoanRepaymentScheduleInstallment(loan, period.periodNumber(), period.periodFromDate(),
                            period.periodDueDate(), period.principalDue(), period.interestDue(), period.feeChargesDue(),
                            period.penaltyChargesDue(), false, period.getLoanCompoundingDetails(), period.rescheduleInterestPortion()))
                    .toList();
            ReflectionTestUtils.setField(installments.get(0), "interestCancelled", new BigDecimal("10.00"));
            when(loan.getRepaymentScheduleInstallments()).thenReturn(installments);
            when(loan.getCurrency()).thenReturn(terms.getPrincipal().getCurrency());
            final LoanSummary summary = LoanSummary.create(BigDecimal.ZERO);
            ReflectionTestUtils.setField(summary, "totalInterestCharged", terms.getTotalInterestDue().getAmount());
            when(loan.getLoanSummary()).thenReturn(summary);
            final List<BigDecimal> cancelledWhenSnapshotTaken = new ArrayList<>();
            doAnswer(invocation -> {
                cancelledWhenSnapshotTaken.add((BigDecimal) ReflectionTestUtils.getField(installments.get(0), "interestCancelled"));
                return null;
            }).when(loan).rememberWhetherFutureInterestCancellationIsInStep();

            generator.rescheduleNextInstallments(mathContext, terms, loan, terms.getHolidayDetailDTO(), null,
                    installments.get(1).getDueDate());

            assertEquals(1, cancelledWhenSnapshotTaken.size());
            assertEquals(0, new BigDecimal("10.00").compareTo(cancelledWhenSnapshotTaken.get(0)));
            assertEquals(null, ReflectionTestUtils.getField(installments.get(0), "interestCancelled"));
        } finally {
            ThreadLocalContextUtil.clear();
        }
    }

    private static LoanApplicationTerms terms(final LocalDate disbursement) throws Exception {
        final Constructor<ApplicationCurrency> currencyCtor = ApplicationCurrency.class.getDeclaredConstructor(String.class, String.class,
                int.class, Integer.class, String.class, String.class);
        currencyCtor.setAccessible(true);
        final ApplicationCurrency rwf = currencyCtor.newInstance("RWF", "Rwandan Franc", 2, 0, "currency.RWF", "RF");
        final Constructor<WorkingDays> workingDaysCtor = WorkingDays.class.getDeclaredConstructor(String.class, Integer.class,
                Boolean.class, Boolean.class);
        workingDaysCtor.setAccessible(true);
        final WorkingDays workingDays = workingDaysCtor.newInstance("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,TU,WE,TH,FR,SA,SU", 1, false, false);
        final HolidayDetailDTO holidays = new HolidayDetailDTO(false, new ArrayList<>(), workingDays);
        final Money principal = Money.of(rwf.toData(), PRINCIPAL);
        return LoanApplicationTerms.assembleFrom(rwf, 4, PeriodFrequencyType.MONTHS, 4, 1, PeriodFrequencyType.MONTHS, null, null,
                AmortizationMethod.EQUAL_INSTALLMENTS, InterestMethod.FLAT, new BigDecimal("10"), PeriodFrequencyType.YEARS,
                new BigDecimal("10"), InterestCalculationPeriodMethod.SAME_AS_REPAYMENT_PERIOD, false, principal, disbursement, null, null,
                null, null, null, null, null, principal.zero(), false, null, new ArrayList<>(), null, null, DaysInMonthType.DAYS_30,
                DaysInYearType.DAYS_360, false, null, null, null, null, null, BigDecimal.ZERO, null, null, null, PRINCIPAL,
                new ArrayList<>(), false, null, false, holidays, false, false, false, null, false, false, 4);
    }
}
