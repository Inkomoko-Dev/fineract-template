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
package org.apache.fineract.portfolio.loanaccount.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class LoanFutureInterestCancellationReplayTest {

    private static final MonetaryCurrency RWF = new MonetaryCurrency("RWF", 2, 0);
    private static final LocalDate DISBURSED = LocalDate.of(2026, 9, 19);
    private static final LocalDate FIRST_DUE = LocalDate.of(2026, 10, 19);
    private static final LocalDate PAYOFF_DATE = LocalDate.of(2026, 11, 2);
    private static final LocalDate REVERSAL_DATE = LocalDate.of(2026, 11, 9);
    private static final LocalDate CONTRACTUAL_MATURITY = LocalDate.of(2027, 1, 19);

    private static final String INSTALMENT = "130000.00";
    private static final String PAYOFF = "313548.39";
    private static final String EXPECTED_CANCELLATION = "76451.61";

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;
    private long nextId;
    private int nextMinute;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Kigali", null));
        this.nextId = 1;
        this.nextMinute = 0;
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
    }

    @Test
    void originalPayoffCancelsFutureInterestAndClosesTheLoan() {
        final Loan loan = paidOffLoan();

        assertAmount(EXPECTED_CANCELLATION, loan.getTotalInterestCancelled().getAmount());
        assertAmount(EXPECTED_CANCELLATION, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet());
        assertEquals(PAYOFF_DATE, loan.getMaturityDate());
    }

    @Test
    void earlyClosureDateIsNotContractualMaturity() {
        final Loan loan = paidOffLoan();
        businessDate(REVERSAL_DATE);

        assertFalse(loan.getRepaymentScheduleInstallments().get(1).isLoanPastMaturity(),
                "a loan settled early on " + PAYOFF_DATE + " runs to " + CONTRACTUAL_MATURITY + "; replaying it on " + REVERSAL_DATE
                        + " must still treat its pre-maturity payments as advance payments");
    }

    @Test
    void loanPastContractualMaturityStillReplaysOldPaymentsAsOnTime() {
        final Loan loan = loan();
        businessDate(CONTRACTUAL_MATURITY.plusDays(10));

        assertTrue(loan.getRepaymentScheduleInstallments().get(1).isLoanPastMaturity());
    }

    @Test
    void reopeningAClosedLoanByReversalClearsItsClosureAndMaturityDates() {
        final Loan loan = paidOffLoan();
        final LoanTransaction instalment = liveRepaymentOn(loan, FIRST_DUE);

        reverse(loan, instalment);

        assertTrue(loan.getSummary().getTotalOutstanding().compareTo(BigDecimal.ZERO) > 0);
        assertTrue(loan.status().isActive());
        assertNull(loan.getClosedOnDate(), "an active loan must not keep the closing date of the payoff that was unwound");
        assertEquals(CONTRACTUAL_MATURITY, loan.getMaturityDate(), "an active loan must not keep the payoff date as its actual maturity");
    }

    @Test
    void reversingThePayoffReopensTheLoanAndUnwindsItsCancellation() {
        final Loan loan = paidOffLoan();

        reverse(loan, liveRepaymentOn(loan, PAYOFF_DATE));

        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertAmount("390000.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
        assertNull(loan.getClosedOnDate());
        assertEquals(CONTRACTUAL_MATURITY, loan.getMaturityDate());
    }

    @Test
    void repeatedlyReversingAndRepostingThePayoffLeavesExactlyOneCorrectCancellation() {
        final Loan loan = paidOffLoan();

        for (int cycle = 0; cycle < 3; cycle++) {
            reverse(loan, liveRepaymentOn(loan, PAYOFF_DATE));
            repay(loan, PAYOFF_DATE, PAYOFF, REVERSAL_DATE.plusDays(cycle));
        }

        assertAmount(EXPECTED_CANCELLATION, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet());
        assertEquals(PAYOFF_DATE, loan.getClosedOnDate());
    }

    @Test
    void aLoanAlreadyStuckLike421314RecoversWhenItsBackDatedPaymentIsAdjustedAgain() {
        final Loan loan = stuckLikeLoan421314();
        assertTrue(activeCancellations(loan).isEmpty());
        assertTrue(loan.getSummary().getTotalOutstanding().compareTo(BigDecimal.ZERO) > 0);

        reverse(loan, liveRepaymentOn(loan, FIRST_DUE));
        repay(loan, FIRST_DUE, INSTALMENT, REVERSAL_DATE.plusDays(14));

        assertAmount(EXPECTED_CANCELLATION, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertAmount("0.00", liveRepaymentOn(loan, PAYOFF_DATE).getInterestPortion(RWF).minus(earnedOnPayoffDate()).getAmount());
        assertTrue(loan.status().isClosedObligationsMet());
        assertEquals(PAYOFF_DATE, loan.getClosedOnDate());
    }

    @Test
    void reversingAndRepostingAnEarlierPaymentKeepsThePayoffCancellation() {
        final Loan loan = paidOffLoan();
        final LoanTransaction instalment = liveRepaymentOn(loan, FIRST_DUE);

        reverse(loan, instalment);
        final LoanTransaction reposted = repay(loan, FIRST_DUE, INSTALMENT, REVERSAL_DATE);

        assertAmount(EXPECTED_CANCELLATION, loan.getTotalInterestCancelled().getAmount());
        assertAmount(EXPECTED_CANCELLATION, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertAmount("0.00", liveRepaymentOn(loan, PAYOFF_DATE).getInterestPortion(RWF).minus(earnedOnPayoffDate()).getAmount());
        assertTrue(loan.status().isClosedObligationsMet());
        assertFalse(reposted.isReversed());
    }

    @Test
    void reversingAndRepostingThePayoffItselfReappliesTheCancellation() {
        final Loan loan = paidOffLoan();
        final LoanTransaction payoff = liveRepaymentOn(loan, PAYOFF_DATE);

        reverse(loan, payoff);
        assertAmount("0.00", activeCancellationTotal(loan));

        repay(loan, PAYOFF_DATE, PAYOFF, REVERSAL_DATE);

        assertAmount(EXPECTED_CANCELLATION, loan.getTotalInterestCancelled().getAmount());
        assertAmount(EXPECTED_CANCELLATION, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet());
    }

    @Test
    void repeatedReversalAndRepostingCyclesLeaveExactlyOneCorrectCancellation() {
        final Loan loan = paidOffLoan();

        for (int cycle = 0; cycle < 2; cycle++) {
            reverse(loan, liveRepaymentOn(loan, FIRST_DUE));
            repay(loan, FIRST_DUE, INSTALMENT, REVERSAL_DATE.plusDays(cycle));
        }

        assertAmount(EXPECTED_CANCELLATION, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
    }

    @Test
    void reopeningTheSettledLoanOfAnUndoneTopUpUnwindsItsCancellation() {
        final Loan loan = paidOffLoan();
        final LoanTransaction settlement = liveRepaymentOn(loan, PAYOFF_DATE);
        businessDate(REVERSAL_DATE);

        settlement.reverse();
        loan.restoreLoanScheduleAndTransactionsPreservingAccruals();

        assertTrue(activeCancellations(loan).isEmpty(), "the cancellation of a reversed settlement must not stay live");
        assertEquals(FIRST_DUE, loan.getLastUserTransactionDate(),
                "an orphaned cancellation must not hold the last transaction date on the reversed settlement date");
    }

    @Test
    void onTimeInstalmentPaymentCancelsNothing() {
        final Loan loan = loan();
        repay(loan, FIRST_DUE, INSTALMENT, FIRST_DUE);

        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("390000.00", loan.getSummary().getTotalOutstanding());
    }

    private Loan paidOffLoan() {
        final Loan loan = loan();
        repay(loan, FIRST_DUE, INSTALMENT, FIRST_DUE);
        repay(loan, PAYOFF_DATE, PAYOFF, LocalDate.of(2026, 11, 3));
        return loan;
    }

    private Loan stuckLikeLoan421314() {
        final Loan loan = paidOffLoan();
        ReflectionTestUtils.setField(loan, "expectedMaturityDate", PAYOFF_DATE);
        withoutFutureInterestCancellationRows(loan);
        reverse(loan, liveRepaymentOn(loan, FIRST_DUE));
        repay(loan, FIRST_DUE, INSTALMENT, REVERSAL_DATE);
        ReflectionTestUtils.setField(loan, "expectedMaturityDate", CONTRACTUAL_MATURITY);
        ReflectionTestUtils.setField(loan, "loanStatus", LoanStatus.ACTIVE.getValue());
        ReflectionTestUtils.setField(loan, "closedOnDate", PAYOFF_DATE);
        ReflectionTestUtils.setField(loan, "actualMaturityDate", PAYOFF_DATE);
        return loan;
    }

    @SuppressWarnings("unchecked")
    private void withoutFutureInterestCancellationRows(final Loan loan) {
        ((List<LoanTransaction>) ReflectionTestUtils.getField(loan, "loanTransactions"))
                .removeIf(transaction -> transaction.getTypeOf() == LoanTransactionType.FUTURE_INTEREST_CANCELLATION);
    }

    private LoanTransaction repay(final Loan loan, final LocalDate transactionDate, final String amount, final LocalDate businessDate) {
        businessDate(businessDate);
        final LoanTransaction repayment = LoanTransaction.repayment(loan.getOffice(), Money.of(RWF, new BigDecimal(amount)), null,
                transactionDate, null);
        attachReplacements(loan, loan.makeRepayment(repayment, stateMachine(), new ArrayList<>(), new ArrayList<>(), false,
                scheduleGeneratorDTO(), true, true));
        reconcile(loan, repayment, transactionDate);
        return repayment;
    }

    private void reverse(final Loan loan, final LoanTransaction transaction) {
        final LoanTransaction zeroAdjustment = LoanTransaction.repayment(loan.getOffice(), Money.zero(RWF), null,
                DateUtils.getBusinessLocalDate(), null);
        attachReplacements(loan, loan.adjustExistingTransaction(zeroAdjustment, stateMachine(), transaction, new ArrayList<>(),
                new ArrayList<>(), scheduleGeneratorDTO(), false));
        final LoanTransaction latestLive = latestLivePayment(loan);
        reconcile(loan, latestLive == null ? transaction : latestLive,
                latestLive == null ? transaction.getTransactionDate() : latestLive.getTransactionDate());
    }

    private void attachReplacements(final Loan loan, final ChangedTransactionDetail changed) {
        if (changed != null) {
            for (final LoanTransaction replacement : changed.getNewTransactionMappings().values()) {
                if (!loan.getLoanTransactions().contains(replacement)) {
                    loan.addLoanTransaction(replacement);
                }
                replacement.updateLoan(loan);
            }
        }
        persist(loan);
    }

    private void reconcile(final Loan loan, final LoanTransaction settling, final LocalDate date) {
        loan.reconcileFutureInterestCancellation(settling, date);
        persist(loan);
    }

    private LoanTransaction latestLivePayment(final Loan loan) {
        LoanTransaction latest = null;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!transaction.isReversed() && transaction.isRepaymentType()
                    && (latest == null || !transaction.getTransactionDate().isBefore(latest.getTransactionDate()))) {
                latest = transaction;
            }
        }
        return latest;
    }

    private LoanTransaction liveRepaymentOn(final Loan loan, final LocalDate date) {
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!transaction.isReversed() && transaction.isRepaymentType() && transaction.getTransactionDate().isEqual(date)) {
                return transaction;
            }
        }
        throw new IllegalStateException("no live repayment on " + date);
    }

    private List<LoanTransaction> activeCancellations(final Loan loan) {
        final List<LoanTransaction> active = new ArrayList<>();
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isFutureInterestCancellation() && !transaction.isReversed()) {
                active.add(transaction);
            }
        }
        return active;
    }

    private BigDecimal activeCancellationTotal(final Loan loan) {
        Money total = Money.zero(RWF);
        for (final LoanTransaction transaction : activeCancellations(loan)) {
            total = total.plus(transaction.getInterestPortion(RWF));
        }
        return total.getAmount();
    }

    private Money earnedOnPayoffDate() {
        return Money.of(RWF, new BigDecimal("13548.39"));
    }

    private void persist(final Loan loan) {
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.getId() == null) {
                ReflectionTestUtils.setField(transaction, "id", this.nextId++);
                transaction.setCreatedDate(OffsetDateTime.of(2026, 9, 19, 8, 0, 0, 0, ZoneOffset.UTC).plusMinutes(this.nextMinute++));
            }
        }
    }

    private void businessDate(final LocalDate date) {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, date)));
    }

    private Loan loan() {
        businessDate(DISBURSED);
        final Loan loan = new Loan();
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getCurrency()).thenReturn(RWF);
        when(detail.getPrincipal()).thenReturn(Money.of(RWF, new BigDecimal("400000.00")));
        ReflectionTestUtils.setField(loan, "loanStatus", LoanStatus.ACTIVE.getValue());
        ReflectionTestUtils.setField(loan, "office", mock(Office.class));
        ReflectionTestUtils.setField(loan, "loanProduct", mock(LoanProduct.class));
        ReflectionTestUtils.setField(loan, "expectedDisbursementDate", DISBURSED);
        ReflectionTestUtils.setField(loan, "actualDisbursementDate", DISBURSED);
        ReflectionTestUtils.setField(loan, "expectedMaturityDate", CONTRACTUAL_MATURITY);
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", detail);
        ReflectionTestUtils.setField(loan, "summary", LoanSummary.create(BigDecimal.ZERO));
        ReflectionTestUtils.setField(loan, "charges", Collections.emptySet());
        ReflectionTestUtils.setField(loan, "loanTermVariations", new ArrayList<>());
        ReflectionTestUtils.setField(loan, "repaymentScheduleInstallments", installments(loan));
        final LoanTransaction disbursement = LoanTransaction.disbursement(mock(Office.class), Money.of(RWF, new BigDecimal("400000.00")),
                null, DISBURSED, null);
        ReflectionTestUtils.setField(loan, "loanTransactions", new ArrayList<>(List.of(disbursement)));
        disbursement.updateLoan(loan);
        loan.setHelpers(stateMachine(), new LoanSummaryWrapper(), new LoanRepaymentScheduleTransactionProcessorFactory());
        persist(loan);
        return loan;
    }

    private List<LoanRepaymentScheduleInstallment> installments(final Loan loan) {
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
        LocalDate from = DISBURSED;
        for (int number = 1; number <= 4; number++) {
            final LocalDate due = DISBURSED.plusMonths(number);
            installments.add(new LoanRepaymentScheduleInstallment(loan, number, from, due, new BigDecimal("100000.00"),
                    new BigDecimal("30000.00"), BigDecimal.ZERO, BigDecimal.ZERO, false, null));
            from = due;
        }
        return installments;
    }

    private DefaultLoanLifecycleStateMachine stateMachine() {
        return new DefaultLoanLifecycleStateMachine(List.of(LoanStatus.values()));
    }

    private ScheduleGeneratorDTO scheduleGeneratorDTO() {
        final ScheduleGeneratorDTO dto = mock(ScheduleGeneratorDTO.class);
        when(dto.getHolidayDetailDTO()).thenReturn(new HolidayDetailDTO(false, Collections.emptyList(), null, true, true));
        return dto;
    }

    private static void assertAmount(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual == null ? BigDecimal.ZERO : actual),
                () -> "expected " + expected + " but was " + (actual == null ? "null" : actual.toPlainString()));
    }
}
