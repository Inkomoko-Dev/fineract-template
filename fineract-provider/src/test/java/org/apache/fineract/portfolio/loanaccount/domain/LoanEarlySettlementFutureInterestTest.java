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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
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
import org.apache.fineract.portfolio.loanproduct.domain.LoanTransactionProcessingStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

class LoanEarlySettlementFutureInterestTest {

    private static final MonetaryCurrency RWF = new MonetaryCurrency("RWF", 2, 0);
    private static final LocalDate DISBURSED = LocalDate.of(2024, 12, 19);
    private static final int INSTALMENTS = 30;
    private static final int PAID_INSTALMENTS = 20;
    private static final LocalDate CURRENT_FROM = DISBURSED.plusMonths(PAID_INSTALMENTS);
    private static final LocalDate CURRENT_DUE = DISBURSED.plusMonths(PAID_INSTALMENTS + 1);
    private static final LocalDate SETTLED_ON = LocalDate.of(2026, 9, 11);
    private static final LocalDate MATURITY = DISBURSED.plusMonths(INSTALMENTS);
    private static final BigDecimal INSTALMENT_INTEREST = new BigDecimal("25000.00");

    private static final String PRINCIPAL_OUTSTANDING = "1000000.00";
    private static final String EARNED_ON_SETTLEMENT = "18548.39";
    private static final String SETTLEMENT_AMOUNT = "1018548.39";
    private static final String UNEARNED = "231451.61";
    private static final String STANDARD = "mifos-standard-strategy";
    private static final String PRINCIPAL_FIRST = "principal-interest-penalties-fees-order-strategy";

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

    @ParameterizedTest
    @ValueSource(strings = { PRINCIPAL_FIRST, STANDARD })
    void settlementQuotedAndPaidOnTheDayClosesTheLoan(final String strategy) {
        final Loan loan = loanDueForSettlement(strategy);
        accrueDailyThrough(loan, SETTLED_ON);

        assertAmount(SETTLEMENT_AMOUNT, quoteOn(loan, SETTLED_ON));
        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        assertSettledAndClosed(loan, settlement);
    }

    @ParameterizedTest
    @ValueSource(strings = { PRINCIPAL_FIRST, STANDARD })
    void backDatedSettlementEarnsInterestOnlyUpToItsEffectiveDate(final String strategy) {
        final Loan loan = loanDueForSettlement(strategy);
        accrueDailyThrough(loan, SETTLED_ON.plusDays(2));

        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON.plusDays(3));

        assertSettledAndClosed(loan, settlement);
    }

    @ParameterizedTest
    @ValueSource(strings = { PRINCIPAL_FIRST, STANDARD })
    void quoteMatchesWhatTheRepaymentChargesWhenAccrualRoundsAbovePeriodPortion(final String strategy) {
        final Loan loan = loanDueForSettlement(strategy);
        accrueFlatDailyThrough(loan, SETTLED_ON, new BigDecimal("806.46"));
        final BigDecimal quote = quoteOn(loan, SETTLED_ON);

        repay(loan, SETTLED_ON, quote.toPlainString(), SETTLED_ON);

        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet(), "paying the quoted settlement amount must close the loan");
    }

    @ParameterizedTest
    @ValueSource(strings = { PRINCIPAL_FIRST, STANDARD })
    void settlementShortOfEarnedInterestLikeLoan407050LeavesOnlyTheShortfall(final String strategy) {
        final Loan loan = loanDueForSettlement(strategy);
        accrueDailyThrough(loan, LocalDate.of(2026, 10, 13));

        final LoanTransaction settlement = repay(loan, SETTLED_ON, PRINCIPAL_OUTSTANDING, LocalDate.of(2026, 10, 14));

        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount(UNEARNED, activeCancellationTotal(loan));
        assertAmount(EARNED_ON_SETTLEMENT, settlement.getInterestPortion(RWF).getAmount());
        assertAmount(EARNED_ON_SETTLEMENT, loan.getSummary().getTotalOutstanding());
        assertAmount("0.00", loan.getSummary().getTotalInterestOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void shortPayOffCancelsUnearnedInterestAndLeavesOnlyTheShortfall() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);

        final LoanTransaction payOff = pay(loan, LoanTransactionType.PAY_OFF, SETTLED_ON, "1010000.00", SETTLED_ON);

        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount(EARNED_ON_SETTLEMENT, payOff.getInterestPortion(RWF).getAmount());
        assertAmount("8548.39", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void payOffFarBelowPrincipalStillCancelsEveryFutureInstalmentsInterest() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);

        pay(loan, LoanTransactionType.PAY_OFF, SETTLED_ON, "900000.00", SETTLED_ON);

        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount("0.00", loan.getSummary().getTotalInterestOutstanding());
        assertAmount("118548.39", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void earlyPaymentOfOneInstalmentIsNotASettlement() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);

        final LoanTransaction instalment = repay(loan, SETTLED_ON, "125000.00", SETTLED_ON);

        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("25000.00", instalment.getInterestPortion(RWF).getAmount());
        assertAmount("1125000.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void paymentAboveTheSettlementAmountRecordsTheExcessAsOverpayment() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);

        final LoanTransaction settlement = repay(loan, SETTLED_ON, "1100000.00", SETTLED_ON);

        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount("81451.61", settlement.getOverPaymentPortion(RWF).getAmount());
        assertTrue(loan.status().isOverpaid());
    }

    @Test
    void settlementReversesAccrualsPostedAfterItsEffectiveDate() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        final List<LoanTransaction> accruals = accrueDailyThrough(loan, LocalDate.of(2026, 10, 13));

        repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, LocalDate.of(2026, 10, 14));

        for (final LoanTransaction accrual : accruals) {
            assertEquals(accrual.getTransactionDate().isAfter(SETTLED_ON), accrual.isReversed(),
                    "accrual dated " + accrual.getTransactionDate() + " after a settlement on " + SETTLED_ON + " must be reversed");
        }
        assertAmount(EARNED_ON_SETTLEMENT, instalment(loan, PAID_INSTALMENTS + 1).getInterestAccrued(RWF).getAmount());
        assertAmount("0.00", instalment(loan, PAID_INSTALMENTS + 2).getInterestAccrued(RWF).getAmount());
    }

    @Test
    void replayingAnEarlierPaymentKeepsTheSettlementCancellation() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        reverse(loan, liveRepaymentOn(loan, CURRENT_FROM), SETTLED_ON.plusDays(5));
        repay(loan, CURRENT_FROM, "125000.00", SETTLED_ON.plusDays(5));

        assertSettledAndClosed(loan, liveRepaymentOn(loan, SETTLED_ON));
    }

    @Test
    void replayingAnEarlierPaymentKeepsAPayOffAllocated() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        pay(loan, LoanTransactionType.PAY_OFF, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        reverse(loan, liveRepaymentOn(loan, CURRENT_FROM), SETTLED_ON.plusDays(5));
        repay(loan, CURRENT_FROM, "125000.00", SETTLED_ON.plusDays(5));

        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet(), "a replay must not drop the pay-off and reinstate cancelled interest");
    }

    @Test
    void settlementBackDatedAndEnteredAfterContractualMaturityStillCancelsUnearnedInterest() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);

        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, MATURITY.plusDays(12));

        assertSettledAndClosed(loan, settlement);
    }

    @Test
    void replayAfterContractualMaturityKeepsTheSettlementCancellation() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        reverse(loan, liveRepaymentOn(loan, CURRENT_FROM), MATURITY.plusDays(12));
        repay(loan, CURRENT_FROM, "125000.00", MATURITY.plusDays(12));

        assertSettledAndClosed(loan, liveRepaymentOn(loan, SETTLED_ON));
    }

    @Test
    void reversingTheSettlementRestoresScheduleAndCancellation() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        reverse(loan, settlement, SETTLED_ON.plusDays(1));

        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("1250000.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void reversingAPayOffRestoresScheduleAndCancellation() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction payOff = pay(loan, LoanTransactionType.PAY_OFF, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        reverse(loan, payOff, SETTLED_ON.plusDays(1));

        assertTrue(payOff.isReversed());
        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("1250000.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void editingAPayOffKeepsItAPayOffAndKeepsTheCancellation() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction payOff = pay(loan, LoanTransactionType.PAY_OFF, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        businessDate(SETTLED_ON.plusDays(5));
        final LoanTransaction edited = LoanTransaction.repaymentType(LoanTransactionType.PAY_OFF, loan.getOffice(),
                Money.of(RWF, new BigDecimal(SETTLEMENT_AMOUNT)), null, SETTLED_ON, null);
        attachReplacements(loan, loan.adjustExistingTransaction(edited, stateMachine(), payOff, new ArrayList<>(), new ArrayList<>(),
                scheduleGeneratorDTO(), false));
        reconcile(loan, edited, SETTLED_ON);

        assertTrue(payOff.isReversed());
        assertTrue(edited.isPayoff());
        assertSettledAndClosed(loan, edited);
        assertEquals(edited.getId(), activeCancellations(loan).get(0).getOriginalTransactionId());
    }

    @Test
    void retryingTheCancellationDoesNotDuplicateIt() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        reconcile(loan, settlement, SETTLED_ON);
        reconcile(loan, settlement, SETTLED_ON);

        assertEquals(1, activeCancellations(loan).size());
        assertAmount(UNEARNED, activeCancellationTotal(loan));
    }

    @ParameterizedTest
    @ValueSource(ints = { 10, 400 })
    void chargeOrLateFeeReplayAfterAShortSettlementKeepsTheCancellation(final int daysAfterSettlement) {
        final Loan loan = shortSettledLikeLoan407050();

        businessDate(SETTLED_ON.plusDays(daysAfterSettlement));
        attachReplacements(loan, loan.reprocessTransactions());

        assertShortSettlementHolds(loan);
    }

    @ParameterizedTest
    @ValueSource(ints = { 10, 400 })
    void scheduleRegenerationAfterAShortSettlementKeepsTheCancellation(final int daysAfterSettlement) {
        final Loan loan = shortSettledLikeLoan407050();

        businessDate(SETTLED_ON.plusDays(daysAfterSettlement));
        loan.updateLoanSchedule(installments(loan));
        attachReplacements(loan, loan.processTransactions());

        assertShortSettlementHolds(loan);
    }

    @Test
    void rateChangeRegenerationAfterASettlementKeepsTheCancellationRecordInStepWithTheSchedule() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        businessDate(SETTLED_ON.plusDays(10));
        final List<LoanRepaymentScheduleInstallment> regenerated = installments(loan);
        for (final LoanRepaymentScheduleInstallment installment : regenerated) {
            if (installment.getInstallmentNumber() > PAID_INSTALMENTS + 1) {
                ReflectionTestUtils.setField(installment, "interestCharged", new BigDecimal("20000.00"));
            }
        }
        loan.updateLoanSchedule(regenerated);
        attachReplacements(loan, loan.processTransactions());

        assertAmount("186451.61", loan.getTotalInterestCancelled().getAmount());
        assertAmount("186451.61", activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertEquals(SETTLED_ON, activeCancellations(loan).get(0).getTransactionDate());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet(), "the settled loan must stay closed, but was " + loan.status());
    }

    @Test
    void rescheduleApprovalThatWipesRetainedInstalmentsKeepsTheCancellationRecordInStep() {
        final Loan loan = shortSettledLikeLoan407050();

        businessDate(SETTLED_ON.plusDays(10));
        loan.rememberWhetherFutureInterestCancellationIsInStep();
        final List<LoanRepaymentScheduleInstallment> rescheduled = new ArrayList<>();
        for (final LoanRepaymentScheduleInstallment installment : installments(loan)) {
            if (installment.getInstallmentNumber() <= PAID_INSTALMENTS + 1) {
                loan.fetchRepaymentScheduleInstallment(installment.getInstallmentNumber()).resetDerivedComponents();
                rescheduled.add(installment);
            } else {
                ReflectionTestUtils.setField(installment, "interestCharged", new BigDecimal("20000.00"));
                rescheduled.add(installment);
            }
        }
        loan.updateLoanSchedule(rescheduled);
        attachReplacements(loan, loan.processTransactions());

        assertAmount("186451.61", loan.getTotalInterestCancelled().getAmount());
        assertAmount("186451.61", activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertEquals(SETTLED_ON, activeCancellations(loan).get(0).getTransactionDate());
        assertAmount("18548.39", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void trancheRebuildThatChangesScheduledInterestKeepsTheCancellationRecordInStep() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        businessDate(SETTLED_ON.plusDays(10));
        final List<LoanRepaymentScheduleInstallment> rebuilt = installments(loan);
        for (final LoanRepaymentScheduleInstallment installment : rebuilt) {
            if (installment.getInstallmentNumber() > PAID_INSTALMENTS + 1) {
                ReflectionTestUtils.setField(installment, "interestCharged", new BigDecimal("20000.00"));
            }
        }
        loan.updateLoanSchedule(rebuilt);
        loan.processPostDisbursementTransactions();

        assertAmount("186451.61", loan.getTotalInterestCancelled().getAmount());
        assertAmount("186451.61", activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertEquals(SETTLED_ON, activeCancellations(loan).get(0).getTransactionDate());
    }

    @Test
    void payOffBelowTheEarnedInterestStillCancelsTheCurrentInstalmentsUnearnedTail() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);

        final LoanTransaction payOff = pay(loan, LoanTransactionType.PAY_OFF, SETTLED_ON, "10000.00", SETTLED_ON);

        assertAmount("10000.00", payOff.getInterestPortion(RWF).getAmount());
        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount(UNEARNED, activeCancellationTotal(loan));
        assertAmount("8548.39", loan.getSummary().getTotalInterestOutstanding());
        assertAmount(PRINCIPAL_OUTSTANDING, loan.getSummary().getTotalPrincipalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @Test
    void replayLeavesCancellationDriftThatPredatesItForTheApprovedCorrection() {
        final Loan loan = shortSettledLikeLoan407050();
        for (final LoanTransaction cancellation : activeCancellations(loan)) {
            cancellation.reverse();
        }

        businessDate(SETTLED_ON.plusDays(10));
        attachReplacements(loan, loan.reprocessTransactions());

        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty(), "a replay must not correct an existing loan without approval");
    }

    @Test
    void replayOfALoanWithoutASettlementCreatesNoCancellation() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, "125000.00", SETTLED_ON);

        businessDate(SETTLED_ON.plusDays(10));
        attachReplacements(loan, loan.reprocessTransactions());
        loan.updateLoanSchedule(installments(loan));
        attachReplacements(loan, loan.processTransactions());

        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("1125000.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive());
    }

    @ParameterizedTest
    @ValueSource(ints = { 10, 400 })
    void restoringScheduleAndTransactionsAfterAShortSettlementKeepsTheCancellation(final int daysAfterSettlement) {
        final Loan loan = shortSettledLikeLoan407050();

        businessDate(SETTLED_ON.plusDays(daysAfterSettlement));
        loan.restoreLoanScheduleAndTransactions();
        persist(loan);

        assertShortSettlementHolds(loan);
    }

    @ParameterizedTest
    @ValueSource(ints = { 10, 400 })
    void restoringAClosedSettledLoanKeepsItClosed(final int daysAfterSettlement) {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        businessDate(SETTLED_ON.plusDays(daysAfterSettlement));
        loan.restoreLoanScheduleAndTransactions();
        persist(loan);

        assertSettledAndClosed(loan, settlement);
    }

    @Test
    void payingTheShortfallLaterClosesTheLoanWithoutMovingTheCancellation() {
        final Loan loan = shortSettledLikeLoan407050();

        final LoanTransaction shortfall = repay(loan, LocalDate.of(2026, 10, 14), EARNED_ON_SETTLEMENT, LocalDate.of(2026, 10, 14));

        assertAmount(EARNED_ON_SETTLEMENT, shortfall.getPrincipalPortion(RWF).getAmount());
        assertAmount("0.00", shortfall.getInterestPortion(RWF).getAmount());
        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount(UNEARNED, activeCancellationTotal(loan));
        for (final LoanTransaction cancellation : activeCancellations(loan)) {
            assertEquals(SETTLED_ON, cancellation.getTransactionDate(), "the cancellation belongs to the settlement date");
        }
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet(), "paying the shortfall must close the loan, but was " + loan.status());
    }

    @Test
    void replayDoesNotTurnALegacyPaymentOfAllPrincipalIntoASettlement() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        businessDate(SETTLED_ON.plusDays(10));
        final LoanTransaction legacy = LoanTransaction.repayment(loan.getOffice(), Money.of(RWF, new BigDecimal(PRINCIPAL_OUTSTANDING)),
                null, SETTLED_ON, null);
        legacy.updateLoan(loan);
        loan.addLoanTransaction(legacy);
        persist(loan);

        attachReplacements(loan, loan.reprocessTransactions());
        attachReplacements(loan, loan.reprocessTransactions());

        assertAmount("0.00", loan.getTotalInterestCancelled().getAmount());
        assertTrue(activeCancellations(loan).isEmpty());
        assertAmount("250000.00", loan.getSummary().getTotalOutstanding());
    }

    @Test
    void editingTheSettlementWithTheSameValuesKeepsTheCancellationLinkedToTheLivePayment() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        businessDate(SETTLED_ON.plusDays(5));
        final LoanTransaction edited = LoanTransaction.repayment(loan.getOffice(), Money.of(RWF, new BigDecimal(SETTLEMENT_AMOUNT)), null,
                SETTLED_ON, null);
        attachReplacements(loan, loan.adjustExistingTransaction(edited, stateMachine(), settlement, new ArrayList<>(), new ArrayList<>(),
                scheduleGeneratorDTO(), false));
        reconcile(loan, edited, SETTLED_ON);

        assertTrue(settlement.isReversed());
        assertSettledAndClosed(loan, edited);
        assertEquals(edited.getId(), activeCancellations(loan).get(0).getOriginalTransactionId());
    }

    @Test
    void editingAnEarlierPaymentKeepsTheCancellationWithTheSettlement() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);
        replaceCancellationWithStaleAmount(loan);

        final LoanTransaction edited = adjust(loan, liveRepaymentOn(loan, CURRENT_FROM), "124000.00", CURRENT_FROM);

        assertCancellationBelongsTo(loan, liveRepaymentOn(loan, SETTLED_ON));
        assertFalse(edited.hasCancelledFutureInterest());
    }

    @Test
    void editingAnEarlierPaymentWithoutACancellationRecordDatesItOnTheSettlement() {
        final Loan loan = shortSettledLikeLoan407050();
        repay(loan, LocalDate.of(2026, 10, 14), "1000.00", LocalDate.of(2026, 10, 14));
        for (final LoanTransaction cancellation : activeCancellations(loan)) {
            cancellation.reverse();
        }

        adjust(loan, liveRepaymentOn(loan, CURRENT_FROM), "125000.00", CURRENT_FROM);

        assertCancellationBelongsTo(loan, liveRepaymentOn(loan, SETTLED_ON));
    }

    @Test
    void undoingALaterPaymentKeepsTheCancellationWithTheSettlement() {
        final Loan loan = shortSettledLikeLoan407050();
        final LoanTransaction later = repay(loan, LocalDate.of(2026, 10, 14), "1000.00", LocalDate.of(2026, 10, 14));
        replaceCancellationWithStaleAmount(loan);

        adjust(loan, later, "0.00", LocalDate.of(2026, 10, 14));

        assertCancellationBelongsTo(loan, liveRepaymentOn(loan, SETTLED_ON));
    }

    @Test
    void movingTheSettlementDateMovesTheCancellationWithIt() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        final LoanTransaction settlement = repay(loan, SETTLED_ON, SETTLEMENT_AMOUNT, SETTLED_ON);

        final LoanTransaction moved = adjust(loan, settlement, SETTLEMENT_AMOUNT, SETTLED_ON.minusDays(2));

        assertEquals(SETTLED_ON.minusDays(2), activeCancellations(loan).get(0).getTransactionDate());
        assertCancellationBelongsTo(loan, moved);
    }

    private void replaceCancellationWithStaleAmount(final Loan loan) {
        final LoanTransaction settlement = liveRepaymentOn(loan, SETTLED_ON);
        for (final LoanTransaction cancellation : activeCancellations(loan)) {
            cancellation.reverse();
        }
        loan.addLoanTransaction(LoanTransaction.futureInterestCancellation(loan, loan.getOffice(),
                Money.of(RWF, new BigDecimal("1000.00")), SETTLED_ON, settlement));
        persist(loan);
    }

    private LoanTransaction adjust(final Loan loan, final LoanTransaction original, final String amount, final LocalDate date) {
        businessDate(LocalDate.of(2026, 10, 20));
        final LoanTransaction edited = LoanTransaction.repayment(loan.getOffice(), Money.of(RWF, new BigDecimal(amount)), null, date,
                null);
        attachReplacements(loan, loan.adjustExistingTransaction(edited, stateMachine(), original, new ArrayList<>(), new ArrayList<>(),
                scheduleGeneratorDTO(), false));
        loan.reconcileFutureInterestCancellationAfterAdjustment(original);
        persist(loan);
        return edited;
    }

    private void assertCancellationBelongsTo(final Loan loan, final LoanTransaction settlement) {
        assertEquals(1, activeCancellations(loan).size());
        final LoanTransaction cancellation = activeCancellations(loan).get(0);
        assertEquals(settlement.getTransactionDate(), cancellation.getTransactionDate());
        assertEquals(settlement.getId(), cancellation.getOriginalTransactionId());
        assertAmount(loan.getTotalInterestCancelled().getAmount().toPlainString(), activeCancellationTotal(loan));
    }

    private Loan shortSettledLikeLoan407050() {
        final Loan loan = loanDueForSettlement(PRINCIPAL_FIRST);
        accrueDailyThrough(loan, SETTLED_ON);
        repay(loan, SETTLED_ON, PRINCIPAL_OUTSTANDING, SETTLED_ON);
        return loan;
    }

    private void assertShortSettlementHolds(final Loan loan) {
        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount(UNEARNED, activeCancellationTotal(loan));
        assertAmount("0.00", loan.getSummary().getTotalInterestOutstanding());
        assertAmount(EARNED_ON_SETTLEMENT, loan.getSummary().getTotalPrincipalOutstanding());
        assertAmount(EARNED_ON_SETTLEMENT, loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isActive(), "the shortfall keeps the loan active, but was " + loan.status());
    }

    private void assertSettledAndClosed(final Loan loan, final LoanTransaction settlement) {
        assertAmount(UNEARNED, loan.getTotalInterestCancelled().getAmount());
        assertAmount(UNEARNED, activeCancellationTotal(loan));
        assertEquals(1, activeCancellations(loan).size());
        assertAmount(EARNED_ON_SETTLEMENT, settlement.getInterestPortion(RWF).getAmount());
        assertAmount(PRINCIPAL_OUTSTANDING, settlement.getPrincipalPortion(RWF).getAmount());
        assertAmount("0.00", loan.getSummary().getTotalOutstanding());
        assertTrue(loan.status().isClosedObligationsMet(), "a loan settled in full must close, but was " + loan.status());
    }

    private BigDecimal quoteOn(final Loan loan, final LocalDate date) {
        return loan.fetchPrepaymentDetail(null, date).getTotalOutstanding(RWF).getAmount();
    }

    private List<LoanTransaction> accrueDailyThrough(final Loan loan, final LocalDate through) {
        final List<LoanTransaction> accruals = new ArrayList<>();
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            if (installment.getInstallmentNumber() <= PAID_INSTALMENTS || !installment.getFromDate().isBefore(through)) {
                continue;
            }
            final long periodDays = ChronoUnit.DAYS.between(installment.getFromDate(), installment.getDueDate());
            BigDecimal accruedSoFar = BigDecimal.ZERO;
            for (LocalDate day = installment.getFromDate().plusDays(1); !day.isAfter(through)
                    && !day.isAfter(installment.getDueDate()); day = day.plusDays(1)) {
                final long elapsed = ChronoUnit.DAYS.between(installment.getFromDate(), day);
                final BigDecimal cumulative = INSTALMENT_INTEREST.multiply(BigDecimal.valueOf(elapsed))
                        .divide(BigDecimal.valueOf(periodDays), 2, RoundingMode.HALF_EVEN);
                accruals.add(accrue(loan, day, cumulative.subtract(accruedSoFar)));
                accruedSoFar = cumulative;
            }
        }
        syncAccrualDerivedFields(loan, through);
        return accruals;
    }

    private void accrueFlatDailyThrough(final Loan loan, final LocalDate through, final BigDecimal daily) {
        for (LocalDate day = CURRENT_FROM.plusDays(1); !day.isAfter(through); day = day.plusDays(1)) {
            accrue(loan, day, daily);
        }
        syncAccrualDerivedFields(loan, through);
    }

    private LoanTransaction accrue(final Loan loan, final LocalDate day, final BigDecimal amount) {
        final LoanTransaction accrual = LoanTransaction.accrueTransaction(loan, loan.getOffice(), day, amount, amount, null, null);
        loan.addLoanTransaction(accrual);
        return accrual;
    }

    private void syncAccrualDerivedFields(final Loan loan, final LocalDate accruedTill) {
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            if (installment.getInstallmentNumber() <= PAID_INSTALMENTS) {
                continue;
            }
            Money interest = Money.zero(RWF);
            for (final LoanTransaction transaction : loan.getLoanTransactions()) {
                if (transaction.isAccrual() && !transaction.isReversed()
                        && transaction.getTransactionDate().isAfter(installment.getFromDate())
                        && !transaction.getTransactionDate().isAfter(installment.getDueDate())) {
                    interest = interest.plus(transaction.getInterestPortion(RWF));
                }
            }
            installment.updateAccrualPortion(interest, Money.zero(RWF), Money.zero(RWF));
        }
        ReflectionTestUtils.setField(loan, "accruedTill", accruedTill);
        persist(loan);
    }

    private Loan loanDueForSettlement(final String strategy) {
        final Loan loan = loan(strategy);
        for (int number = 1; number <= PAID_INSTALMENTS; number++) {
            final LocalDate due = DISBURSED.plusMonths(number);
            repay(loan, due, "125000.00", due);
            for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
                if (installment.getInstallmentNumber() == number) {
                    installment.updateAccrualPortion(Money.of(RWF, INSTALMENT_INTEREST), Money.zero(RWF), Money.zero(RWF));
                }
            }
        }
        ReflectionTestUtils.setField(loan, "accruedTill", CURRENT_FROM);
        return loan;
    }

    private LoanTransaction repay(final Loan loan, final LocalDate transactionDate, final String amount, final LocalDate businessDate) {
        return pay(loan, LoanTransactionType.REPAYMENT, transactionDate, amount, businessDate);
    }

    private LoanTransaction pay(final Loan loan, final LoanTransactionType type, final LocalDate transactionDate, final String amount,
            final LocalDate businessDate) {
        businessDate(businessDate);
        final LoanTransaction repayment = LoanTransaction.repaymentType(type, loan.getOffice(), Money.of(RWF, new BigDecimal(amount)),
                null, transactionDate, null);
        attachReplacements(loan, loan.makeRepayment(repayment, stateMachine(), new ArrayList<>(), new ArrayList<>(), false,
                scheduleGeneratorDTO(), true, true));
        reconcile(loan, repayment, transactionDate);
        return repayment;
    }

    private void reverse(final Loan loan, final LoanTransaction transaction, final LocalDate businessDate) {
        businessDate(businessDate);
        final LoanTransaction zeroAdjustment = LoanTransaction.repayment(loan.getOffice(), Money.zero(RWF), null,
                DateUtils.getBusinessLocalDate(), null);
        attachReplacements(loan, loan.adjustExistingTransaction(zeroAdjustment, stateMachine(), transaction, new ArrayList<>(),
                new ArrayList<>(), scheduleGeneratorDTO(), false));
        loan.reconcileFutureInterestCancellationAfterAdjustment(transaction);
        persist(loan);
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

    private LoanTransaction liveRepaymentOn(final Loan loan, final LocalDate date) {
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!transaction.isReversed() && (transaction.isRepaymentType() || transaction.isPayoff())
                    && transaction.getTransactionDate().isEqual(date)) {
                return transaction;
            }
        }
        throw new IllegalStateException("no live repayment on " + date);
    }

    private LoanRepaymentScheduleInstallment instalment(final Loan loan, final int number) {
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            if (installment.getInstallmentNumber() == number) {
                return installment;
            }
        }
        throw new IllegalStateException("no instalment " + number);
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

    private void persist(final Loan loan) {
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.getId() == null) {
                ReflectionTestUtils.setField(transaction, "id", this.nextId++);
                transaction.setCreatedDate(OffsetDateTime.of(2024, 12, 19, 8, 0, 0, 0, ZoneOffset.UTC).plusMinutes(this.nextMinute++));
            }
        }
    }

    private void businessDate(final LocalDate date) {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, date)));
    }

    private Loan loan(final String strategyCode) {
        businessDate(DISBURSED);
        final Loan loan = new Loan();
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getCurrency()).thenReturn(RWF);
        when(detail.getPrincipal()).thenReturn(Money.of(RWF, new BigDecimal("3000000.00")));
        final LoanProduct product = mock(LoanProduct.class);
        when(product.isPeriodicAccrualAccountingEnabled()).thenReturn(true);
        when(product.isAccrualBasedAccountingEnabled()).thenReturn(true);
        final LoanTransactionProcessingStrategy strategy = mock(LoanTransactionProcessingStrategy.class);
        when(strategy.isStandardStrategy()).thenReturn(STANDARD.equals(strategyCode));
        when(strategy.isPrincipalInterestPenaltiesFeesOrderStrategy()).thenReturn(PRINCIPAL_FIRST.equals(strategyCode));
        ReflectionTestUtils.setField(loan, "loanStatus", LoanStatus.ACTIVE.getValue());
        ReflectionTestUtils.setField(loan, "office", mock(Office.class));
        ReflectionTestUtils.setField(loan, "loanProduct", product);
        ReflectionTestUtils.setField(loan, "transactionProcessingStrategy", strategy);
        ReflectionTestUtils.setField(loan, "expectedDisbursementDate", DISBURSED);
        ReflectionTestUtils.setField(loan, "actualDisbursementDate", DISBURSED);
        ReflectionTestUtils.setField(loan, "expectedMaturityDate", MATURITY);
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", detail);
        ReflectionTestUtils.setField(loan, "summary", LoanSummary.create(BigDecimal.ZERO));
        ReflectionTestUtils.setField(loan, "charges", Collections.emptySet());
        ReflectionTestUtils.setField(loan, "loanTermVariations", new ArrayList<>());
        ReflectionTestUtils.setField(loan, "repaymentScheduleInstallments", installments(loan));
        final LoanTransaction disbursement = LoanTransaction.disbursement(mock(Office.class), Money.of(RWF, new BigDecimal("3000000.00")),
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
        for (int number = 1; number <= INSTALMENTS; number++) {
            final LocalDate due = DISBURSED.plusMonths(number);
            installments.add(new LoanRepaymentScheduleInstallment(loan, number, from, due, new BigDecimal("100000.00"),
                    INSTALMENT_INTEREST, BigDecimal.ZERO, BigDecimal.ZERO, false, null));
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
