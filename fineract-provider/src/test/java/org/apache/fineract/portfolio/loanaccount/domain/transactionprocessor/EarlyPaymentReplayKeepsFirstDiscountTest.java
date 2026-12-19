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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * CGLT-819 past discounts: a payment from before the cutoff, first entered on or after the day early-payment
 * cancellation went live (8 Oct 2026; 1 Sep here), keeps on replay the discount it was given when first entered.
 * Interest accrued after that day (the due-date accrual above all) no longer counts as already earned. A payment
 * entered before go-live got no discount then and replays as before.
 * <p>
 * Schedule: 75,000 principal + 7,500 interest a month; the first installment runs 14 Sep to 14 Oct 2026.
 */
class EarlyPaymentReplayKeepsFirstDiscountTest {

    private static final MonetaryCurrency RWF = new MonetaryCurrency("RWF", 0, 0);
    private static final LocalDate FIRST_FROM = LocalDate.of(2026, 9, 14);
    private static final LocalDate PAID = LocalDate.of(2026, 10, 10);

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
        originalCutoff = EarlyPaymentInterestCancellationPolicy.getProportionalCancellationFrom();
        // All payments here are from before the cutoff, so they take the earlier rule.
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(LocalDate.of(2027, 1, 1));
        originalKeepFrom = EarlyPaymentInterestCancellationPolicy.getKeepFirstDiscountFrom();
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(LocalDate.of(2026, 9, 1));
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
    void replayedCopyKeepsTheDiscountTheFirstEntryGot() {
        // Entered on the day paid: nothing of installment 1 accrued yet, so 1,000 of its interest is cancelled.
        final LoanTransaction first = enteredOn(PAID, "82500");
        final List<LoanRepaymentScheduleInstallment> atPosting = schedule(loanWithDailyAccrualsTo(null));
        handle(first, atPosting);
        assertAmount("1000", atPosting.get(0).getInterestCancelled(RWF));

        // Replayed on 20 Oct, after the 14 Oct accrual booked the installment's full 7,500.
        final LoanTransaction copy = replayOn(LocalDate.of(2026, 10, 20), first);
        final List<LoanRepaymentScheduleInstallment> replayed = schedule(loanWithDailyAccrualsTo(LocalDate.of(2026, 10, 14)));
        replayed.get(0).updateAccrualPortion(money("7500"), Money.zero(RWF), Money.zero(RWF));
        handle(copy, replayed);

        assertEquals(PAID, copy.getFirstSubmittedOnDate());
        assertAmount("1000", replayed.get(0).getInterestCancelled(RWF));
        assertAmount("6500", copy.getInterestPortion(RWF));
    }

    @Test
    void installmentsPaidAheadKeepTheirCancelledInterestOnReplay() {
        final LoanTransaction first = enteredOn(PAID, "247500");
        handle(first, schedule(loanWithDailyAccrualsTo(null)));

        // Replayed in December: November's and December's interest have since accrued in full.
        final LoanTransaction copy = replayOn(LocalDate.of(2026, 12, 20), first);
        final List<LoanRepaymentScheduleInstallment> replayed = schedule(loanWithDailyAccrualsTo(LocalDate.of(2026, 12, 14)));
        for (int index = 0; index < 3; index++) {
            replayed.get(index).updateAccrualPortion(money("7500"), Money.zero(RWF), Money.zero(RWF));
        }
        handle(copy, replayed);

        assertAmount("1000", replayed.get(0).getInterestCancelled(RWF));
        assertAmount("7500", replayed.get(1).getInterestCancelled(RWF));
        assertAmount("7500", replayed.get(2).getInterestCancelled(RWF));
    }

    @Test
    void theFirstEntryDateSurvivesASecondReplay() {
        final LoanTransaction first = enteredOn(PAID, "82500");
        final LoanTransaction second = replayOn(LocalDate.of(2026, 11, 3), replayOn(LocalDate.of(2026, 10, 20), first));

        assertEquals(PAID, second.getFirstSubmittedOnDate());
    }

    @Test
    void aPaymentEnteredAfterItsDueDateGetsNoCancellationOnThatInstallment() {
        // Dated 10 Oct but entered on 15 Oct, after the due-date accrual: as on the day it was entered, all of
        // installment 1's interest counts as earned.
        final LoanTransaction late = enteredOn(LocalDate.of(2026, 10, 15), "82500");
        final List<LoanRepaymentScheduleInstallment> schedule = schedule(loanWithDailyAccrualsTo(LocalDate.of(2026, 10, 14)));
        schedule.get(0).updateAccrualPortion(money("7500"), Money.zero(RWF), Money.zero(RWF));
        handle(late, schedule);

        assertAmount("0", schedule.get(0).getInterestCancelled(RWF));
        assertAmount("7500", late.getInterestPortion(RWF));
    }

    @Test
    void aPaymentEnteredBeforeGoLiveReplaysAsBefore() {
        // Go-live after the payment was entered: it got no cancellation then, and the replay counts every accrual.
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(LocalDate.of(2026, 10, 15));
        final LoanTransaction copy = replayOn(LocalDate.of(2026, 10, 20), enteredOn(PAID, "82500"));
        final List<LoanRepaymentScheduleInstallment> replayed = schedule(loanWithDailyAccrualsTo(LocalDate.of(2026, 10, 14)));
        replayed.get(0).updateAccrualPortion(money("7500"), Money.zero(RWF), Money.zero(RWF));
        handle(copy, replayed);

        assertAmount("0", replayed.get(0).getInterestCancelled(RWF));
        assertAmount("7500", copy.getInterestPortion(RWF));
    }

    @Test
    void withNoGoLiveDateEveryPaymentReplaysAsBefore() {
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(null);
        final LoanTransaction copy = replayOn(LocalDate.of(2026, 10, 20), enteredOn(PAID, "82500"));
        final List<LoanRepaymentScheduleInstallment> replayed = schedule(loanWithDailyAccrualsTo(LocalDate.of(2026, 10, 14)));
        replayed.get(0).updateAccrualPortion(money("7500"), Money.zero(RWF), Money.zero(RWF));
        handle(copy, replayed);

        assertAmount("0", replayed.get(0).getInterestCancelled(RWF));
    }

    @Test
    void aMaturedLoanKeepsTheDiscountOfAPaymentMadeBeforeMaturity() {
        // CGLT-562 treats every payment on a loan past maturity as on time. A payment that keeps its first discount is
        // exempt unless it is itself dated after maturity.
        final LoanTransaction first = enteredOn(PAID, "82500");
        final Loan matured = loanWithDailyAccrualsTo(LocalDate.of(2026, 10, 14));
        when(matured.getMaturityDate()).thenReturn(LocalDate.of(2026, 12, 14));
        final List<LoanRepaymentScheduleInstallment> replayed = schedule(matured);
        replayed.get(0).updateAccrualPortion(money("7500"), Money.zero(RWF), Money.zero(RWF));
        handle(replayOn(LocalDate.of(2026, 12, 20), first), replayed);

        assertAmount("1000", replayed.get(0).getInterestCancelled(RWF));
    }

    @Test
    void aMaturedLoanStillTreatsAPaymentEnteredBeforeGoLiveAsOnTime() {
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(LocalDate.of(2026, 10, 15));
        final Loan matured = loanWithDailyAccrualsTo(null);
        when(matured.getMaturityDate()).thenReturn(LocalDate.of(2026, 12, 14));
        final List<LoanRepaymentScheduleInstallment> replayed = schedule(matured);
        final LoanTransaction copy = replayOn(LocalDate.of(2026, 12, 20), enteredOn(PAID, "82500"));
        handle(copy, replayed);

        // Without the past-maturity rule, nothing accrued would have meant 1,000 cancelled.
        assertAmount("0", replayed.get(0).getInterestCancelled(RWF));
        assertAmount("7500", copy.getInterestPortion(RWF));
    }

    /** Accruals of 250 a day (7,500 over the 30-day first period), booked for every day up to {@code bookedTo}. */
    private static Loan loanWithDailyAccrualsTo(final LocalDate bookedTo) {
        final Loan loan = mock(Loan.class);
        when(loan.getInterestAccruedBetween(any(), any())).thenAnswer(invocation -> {
            final LocalDate from = invocation.getArgument(0);
            final LocalDate to = invocation.getArgument(1);
            if (bookedTo == null || to == null) {
                return Money.zero(RWF);
            }
            final LocalDate end = to.isBefore(bookedTo) ? to : bookedTo;
            final long days = from == null || !end.isAfter(from) ? 0 : ChronoUnit.DAYS.between(from, end);
            return Money.of(RWF, BigDecimal.valueOf(250L * Math.min(days, 30)));
        });
        return loan;
    }

    private static LoanTransaction enteredOn(final LocalDate businessDate, final String amount) {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, businessDate)));
        return LoanTransaction.repaymentType(LoanTransactionType.REPAYMENT, mock(Office.class), money(amount), null, PAID, null);
    }

    private static LoanTransaction replayOn(final LocalDate businessDate, final LoanTransaction previous) {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, businessDate)));
        return LoanTransaction.copyTransactionProperties(previous);
    }

    private static void handle(final LoanTransaction repayment, final List<LoanRepaymentScheduleInstallment> schedule) {
        new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor().handleTransaction(repayment, RWF, schedule,
                Set.of());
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

    private static Money money(final String amount) {
        return Money.of(RWF, new BigDecimal(amount));
    }

    private static void assertAmount(final String expected, final Money actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual.getAmount()),
                () -> "expected " + expected + " but was " + actual.getAmount());
    }
}
