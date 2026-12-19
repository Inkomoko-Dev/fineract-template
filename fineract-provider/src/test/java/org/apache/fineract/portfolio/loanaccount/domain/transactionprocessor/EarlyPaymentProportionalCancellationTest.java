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
package org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.FineractStyleLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * CGLT-819 business decision (18 Dec 2026) on the agreed worked example: 900,000 over 12 months, each installment
 * 75,000 principal + 7,500 interest, the first running 14 Sep to 14 Oct 2026 (30 days), paid 4 days early on 10 Oct.
 */
class EarlyPaymentProportionalCancellationTest {

    private static final MonetaryCurrency RWF = new MonetaryCurrency("RWF", 0, 0);
    private static final LocalDate FIRST_FROM = LocalDate.of(2026, 9, 14);
    private static final LocalDate FOUR_DAYS_EARLY = LocalDate.of(2026, 10, 10);
    private static final LocalDate SIXTEEN_DAYS_IN = LocalDate.of(2026, 9, 30);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;
    private LocalDate originalCutoff;
    private LocalDate originalKeepFrom;

    @BeforeEach
    void setUp() {
        originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Kigali", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, FOUR_DAYS_EARLY)));
        originalCutoff = EarlyPaymentInterestCancellationPolicy.getProportionalCancellationFrom();
        originalKeepFrom = EarlyPaymentInterestCancellationPolicy.getKeepFirstDiscountFrom();
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(LocalDate.of(2026, 9, 1));
    }

    @AfterEach
    void tearDown() {
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(originalCutoff);
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(originalKeepFrom);
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void scenario1PartPaymentSavesOnlyTheShareItSettlesInProductOrderPrincipalFirst() {
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final LoanTransaction repayment = pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule,
                "40000", FOUR_DAYS_EARLY);

        // Settlement amount 75,000 + 6,500 earned = 81,500; 40,000 of it saves 40,000 / 81,500 of the 1,000 unearned.
        assertAmount("491", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("40000", repayment.getPrincipalPortion(RWF));
        assertAmount("0", repayment.getInterestPortion(RWF));
        assertAmount("42009", schedule.get(0).getTotalOutstanding(RWF));
        assertUntouched(schedule, 1, 11);
    }

    @Test
    void scenario1PartPaymentFollowsAnInterestFirstProductOrder() {
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final LoanTransaction repayment = pay(new FineractStyleLoanRepaymentScheduleTransactionProcessor(), schedule, "40000",
                FOUR_DAYS_EARLY);

        assertAmount("491", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("7009", repayment.getInterestPortion(RWF));
        assertAmount("32991", repayment.getPrincipalPortion(RWF));
        assertAmount("42009", schedule.get(0).getTotalOutstanding(RWF));
    }

    @Test
    void scenario2FullInstallmentEarlyPaysEarnedInterestAndTheSavingComesOffTheLastInstallment() {
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final LoanTransaction repayment = pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule,
                "82500", FOUR_DAYS_EARLY);

        assertAmount("1000", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("0", schedule.get(0).getTotalOutstanding(RWF));
        assertTrue(schedule.get(0).isObligationsMet());
        assertAmount("6500", repayment.getInterestPortion(RWF));
        assertAmount("76000", repayment.getPrincipalPortion(RWF));
        // November keeps its full amount; no advance is created on it.
        assertUntouched(schedule, 1, 10);
        assertAmount("74000", schedule.get(11).getPrincipalOutstanding(RWF));
        assertAmount("7500", schedule.get(11).getInterestOutstanding(RWF));
        assertAmount("0", schedule.get(11).getInterestCancelled(RWF));
    }

    @Test
    void scenario3SeveralInstallmentsAheadCancelOnlyThoseMonthsInterest() {
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final LoanTransaction repayment = pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule,
                "247500", FOUR_DAYS_EARLY);

        assertAmount("1000", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("7500", schedule.get(1).getInterestCancelled(RWF));
        assertAmount("7500", schedule.get(2).getInterestCancelled(RWF));
        for (int index = 0; index < 3; index++) {
            assertAmount("0", schedule.get(index).getTotalOutstanding(RWF));
        }
        assertUntouched(schedule, 3, 10);
        assertAmount("59000", schedule.get(11).getPrincipalOutstanding(RWF));
        assertAmount("16000", totalCancelled(schedule));
        assertAmount("241000", repayment.getPrincipalPortion(RWF));
        assertAmount("6500", repayment.getInterestPortion(RWF));
    }

    @Test
    void scenario4FullSettlementPaysPrincipalPlusInterestEarnedToDate() {
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final LoanTransaction repayment = pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule,
                "906500", FOUR_DAYS_EARLY);

        for (final LoanRepaymentScheduleInstallment installment : schedule) {
            assertAmount("0", installment.getTotalOutstanding(RWF));
        }
        assertAmount("83500", totalCancelled(schedule));
        assertAmount("900000", repayment.getPrincipalPortion(RWF));
        assertAmount("6500", repayment.getInterestPortion(RWF));
        assertAmount("0", repayment.getOverPaymentPortion(RWF));
    }

    @Test
    void loan432147PatternTwoEarlyPaymentsSettleTheInstallmentWithNoFalseAdvance() {
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final AbstractLoanRepaymentScheduleTransactionProcessor processor = principalFirst();
        pay(processor, schedule, "48500", SIXTEEN_DAYS_IN);
        final LoanTransaction second = pay(processor, schedule, "34000", FOUR_DAYS_EARLY);

        assertAmount("0", schedule.get(0).getTotalOutstanding(RWF));
        assertTrue(schedule.get(0).isObligationsMet());
        // 2,149 on the 48,500 paid 14 days early, then 713 on the rest paid 4 days early.
        assertAmount("2862", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("4638", schedule.get(0).getInterestPaid(RWF));
        assertUntouched(schedule, 1, 10);
        assertAmount("72138", schedule.get(11).getPrincipalOutstanding(RWF));
        assertAmount("4638", second.getInterestPortion(RWF));
    }

    @Test
    void paymentsDatedBeforeTheCutoffKeepTheEarlierRule() {
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(LocalDate.of(2026, 11, 1));
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        final LoanTransaction repayment = pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule,
                "40000", FOUR_DAYS_EARLY);

        // Earlier rule: earned interest first, then all 1,000 unearned is cancelled whatever the amount.
        assertAmount("1000", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("6500", repayment.getInterestPortion(RWF));
        assertAmount("33500", repayment.getPrincipalPortion(RWF));
    }

    @Test
    void noCutoffConfiguredKeepsTheEarlierRule() {
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(null);
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(null);
        pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule, "40000", FOUR_DAYS_EARLY);

        assertAmount("1000", schedule.get(0).getInterestCancelled(RWF));
    }

    @Test
    void anAccrualPostedAfterThePaymentDoesNotUndoTheCancellationOnReplay() {
        // Replay after the 14 Oct accrual: the installment's accrued total is 7,500, but none of it is dated by 10 Oct.
        final Loan loan = mock(Loan.class);
        when(loan.getInterestAccruedBetween(any(), any())).thenReturn(Money.zero(RWF));
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(loan);
        schedule.get(0).updateAccrualPortion(Money.of(RWF, new BigDecimal("7500")), Money.zero(RWF), Money.zero(RWF));

        pay(principalFirst(), schedule, "82500", FOUR_DAYS_EARLY);

        assertAmount("1000", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("0", schedule.get(0).getTotalOutstanding(RWF));
    }

    @Test
    void repaymentsBeforeTheCutoffKeepTheDiscountTheyWereFirstGivenOnReplay() {
        // The earlier rule counts only accruals dated by the day the payment was first entered (10 Oct), so the 14 Oct
        // accrual no longer undoes the cancellation it got then.
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(LocalDate.of(2026, 11, 1));
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(LocalDate.of(2026, 10, 8));
        final Loan loan = mock(Loan.class);
        when(loan.getInterestAccruedBetween(any(), any())).thenReturn(Money.zero(RWF));
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(loan);
        schedule.get(0).updateAccrualPortion(Money.of(RWF, new BigDecimal("7500")), Money.zero(RWF), Money.zero(RWF));

        pay(principalFirst(), schedule, "82500", FOUR_DAYS_EARLY);

        assertAmount("1000", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("0", schedule.get(0).getTotalOutstanding(RWF));
    }

    @Test
    void anAccrualDatedBeforeThePaymentIsNotCancelled() {
        final Loan loan = mock(Loan.class);
        when(loan.getInterestAccruedBetween(any(), any())).thenReturn(Money.of(RWF, new BigDecimal("7500")));
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(loan);
        schedule.get(0).updateAccrualPortion(Money.of(RWF, new BigDecimal("7500")), Money.zero(RWF), Money.zero(RWF));

        pay(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(), schedule, "82500", FOUR_DAYS_EARLY);

        assertAmount("0", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("0", schedule.get(0).getTotalOutstanding(RWF));
    }

    private static AbstractLoanRepaymentScheduleTransactionProcessor principalFirst() {
        return new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor();
    }

    private static List<LoanRepaymentScheduleInstallment> schedule(final Loan loan) {
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
        for (int number = 1; number <= 12; number++) {
            final LocalDate from = FIRST_FROM.plusMonths(number - 1);
            installments.add(new LoanRepaymentScheduleInstallment(loan, number, from, from.plusMonths(1), new BigDecimal("75000"),
                    new BigDecimal("7500"), BigDecimal.ZERO, BigDecimal.ZERO, false, null));
        }
        return installments;
    }

    private static LoanTransaction pay(final AbstractLoanRepaymentScheduleTransactionProcessor processor,
            final List<LoanRepaymentScheduleInstallment> schedule, final String amount, final LocalDate date) {
        final LoanTransaction repayment = LoanTransaction.repaymentType(LoanTransactionType.REPAYMENT, mock(Office.class),
                Money.of(RWF, new BigDecimal(amount)), null, date, null);
        processor.handleTransaction(repayment, RWF, schedule, Set.of());
        return repayment;
    }

    private static void assertUntouched(final List<LoanRepaymentScheduleInstallment> schedule, final int fromIndex, final int toIndex) {
        for (int index = fromIndex; index <= toIndex; index++) {
            assertAmount("75000", schedule.get(index).getPrincipalOutstanding(RWF));
            assertAmount("7500", schedule.get(index).getInterestOutstanding(RWF));
        }
    }

    private static Money totalCancelled(final List<LoanRepaymentScheduleInstallment> schedule) {
        Money total = Money.zero(RWF);
        for (final LoanRepaymentScheduleInstallment installment : schedule) {
            total = total.plus(installment.getInterestCancelled(RWF));
        }
        return total;
    }

    private static void assertAmount(final String expected, final Money actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual.getAmount()),
                () -> "expected " + expected + " but was " + actual.getAmount());
    }
}
