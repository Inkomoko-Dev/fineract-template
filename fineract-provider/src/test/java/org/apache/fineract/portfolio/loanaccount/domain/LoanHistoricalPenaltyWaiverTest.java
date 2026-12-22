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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargePaymentMode;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Covers {@code Loan.waiveLoanChargeHistorically}: waiving a penalty a repayment already settled, and handing back the
 * repayments the replay reversed and replaced.
 */
public class LoanHistoricalPenaltyWaiverTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, null);
    private static final LocalDate DISBURSEMENT_DATE = LocalDate.of(2026, 1, 1);
    private static final LocalDate JANUARY_DUE = LocalDate.of(2026, 1, 15);
    private static final LocalDate FEBRUARY_DUE = LocalDate.of(2026, 2, 15);
    private static final LocalDate MARCH_DUE = LocalDate.of(2026, 3, 15);
    private static final BigDecimal PENALTY_AMOUNT = new BigDecimal("5000.00");

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 4, 1))));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    @DisplayName("waives a fully paid penalty and reports every repayment the replay had to reverse")
    public void waivesAFullyPaidPenaltyAndReportsTheAffectedRepayments() {
        final Fixture fixture = new Fixture();

        assertTrue(fixture.penalty.isPaid(), "fixture precondition: the penalty is settled by the January repayment");

        final Map<String, Object> changes = new LinkedHashMap<>();
        final List<Long> existingTransactionIds = new ArrayList<>();
        final List<Long> existingReversedTransactionIds = new ArrayList<>();

        final HistoricalPenaltyWaiverResult result = fixture.loan.waiveLoanChargeHistorically(fixture.penalty, changes,
                existingTransactionIds, existingReversedTransactionIds, null, null, JANUARY_DUE, Money.zero(KES));

        assertNotNull(result, "the historical waiver must report its outcome");
        assertNotNull(result.getWaiveTransaction());
        assertNotNull(result.getChangedTransactionDetail(),
                "the reprocessed repayments must be handed back, not discarded as the existing waive path does");

        // The penalty is genuinely waived for its full amount, even though it had been fully paid.
        assertAmount("5000.00", result.getWaiveTransaction().getAmount(KES).getAmount());
        assertAmount("5000.00", result.getWaiveTransaction().getPenaltyChargesPortion(KES).getAmount());
        assertAmount("5000.00", fixture.penalty.getAmountWaived(KES).getAmount());
        assertAmount("0.00", fixture.penalty.getAmountPaid(KES).getAmount());
        assertAmount("0.00", fixture.penalty.getAmountOutstanding(KES).getAmount());
        assertFalse(fixture.penalty.isPaid(), "the waived penalty must not be re-absorbed by a later repayment");

        // The waiver is dated at the caller's effective date, not silently derived.
        assertEquals(JANUARY_DUE, result.getWaiveTransaction().getTransactionDate());

        // The repayment that had settled the penalty is reversed and a replacement supplied, in one action.
        assertTrue(fixture.january.isReversed(), "the repayment that settled the penalty must be reversed automatically");
        final LoanTransaction replacement = result.getChangedTransactionDetail().getNewTransactionMappings()
                .get(fixture.january.getId());
        assertNotNull(replacement, "a replacement must be supplied for the reversed repayment");
        assertAmount("0.00", replacement.getPenaltyChargesPortion(KES).getAmount());

        // The snapshot needed to post the correcting journal entries was taken before anything was reversed.
        assertTrue(existingTransactionIds.contains(fixture.january.getId()),
                "the pre-replay snapshot must contain the repayments, so their journal entries can be reversed");
        assertFalse(existingReversedTransactionIds.contains(fixture.january.getId()),
                "the January repayment was not reversed before the correction ran");

        assertAmount("5000.00", (BigDecimal) changes.get("amount"));
    }

    @Test
    @DisplayName("a waiver replay brings the cancelled-interest memo back in line with the schedule")
    public void waiverReplayKeepsTheCancellationMemoWithTheSchedule() {
        final Fixture fixture = new Fixture();
        final LoanTransaction staleMemo = LoanTransaction.futureInterestCancellation(fixture.loan, fixture.loan.getOffice(),
                Money.of(KES, new BigDecimal("100.00")), JANUARY_DUE, fixture.january);
        ReflectionTestUtils.setField(staleMemo, "id", 900L);
        fixture.loan.addLoanTransaction(staleMemo);
        assertAmount("0.00", fixture.loan.getTotalInterestCancelled().getAmount());

        final HistoricalPenaltyWaiverResult result = fixture.loan.waiveLoanChargeHistorically(fixture.penalty, new LinkedHashMap<>(),
                new ArrayList<>(), new ArrayList<>(), null, null, JANUARY_DUE, Money.zero(KES));

        assertTrue(staleMemo.isReversed(), "a memo the schedule no longer carries is reversed with the waiver");
        assertAmount(fixture.loan.getTotalInterestCancelled().getAmount().toPlainString(), activeCancellation(fixture.loan));

        adoptReplacements(fixture.loan, result);
        ReflectionTestUtils.setField(fixture.loan.getRepaymentScheduleInstallments().get(0), "interestCancelled",
                new BigDecimal("25.00"));

        final LoanTransaction recreated = fixture.loan.resyncFutureInterestCancellation();

        assertNotNull(recreated);
        assertTrue(staleMemo.isReversed());
        // The replay's own cancellations depend on the early-payment rule in force, so compare with the schedule.
        final String scheduleCancelled = fixture.loan.getTotalInterestCancelled().getAmount().toPlainString();
        assertAmount(scheduleCancelled, recreated.getInterestPortion(KES).getAmount());
        assertAmount(scheduleCancelled, activeCancellation(fixture.loan));
        final LoanTransaction linked = transactionById(fixture.loan, recreated.getOriginalTransactionId());
        assertNotNull(linked);
        assertTrue(linked.isRepayment() && linked.isNotReversed(),
                "the memo links to the live receipt, not the receipt the waiver reversed");
        assertTrue(fixture.january.isReversed());
        assertFalse(fixture.january.getId().equals(recreated.getOriginalTransactionId()));
    }

    @Test
    @DisplayName("a waiver that cancels interest links the memo to the reversed receipt, then moves it to the live one")
    public void waiverMovesTheCancellationMemoFromTheReversedReceiptToTheLiveOne() {
        final Loan loan = new Loan();
        final LoanProductRelatedDetail scheduleDetail = mock(LoanProductRelatedDetail.class);
        when(scheduleDetail.getCurrency()).thenReturn(KES);
        when(scheduleDetail.isInterestRecalculationEnabled()).thenReturn(false);
        final org.apache.fineract.portfolio.loanproduct.domain.LoanProduct loanProduct = mock(
                org.apache.fineract.portfolio.loanproduct.domain.LoanProduct.class);
        when(loanProduct.isPeriodicAccrualAccountingEnabled()).thenReturn(false);
        final org.apache.fineract.portfolio.client.domain.Client client = mock(org.apache.fineract.portfolio.client.domain.Client.class);
        when(client.getOffice()).thenReturn(mock(Office.class));

        final LoanCharge penalty = penaltyDue(loan, DISBURSEMENT_DATE.plusDays(1), "500.00");
        final LoanRepaymentScheduleInstallment period = installment(1, DISBURSEMENT_DATE, JANUARY_DUE);
        ReflectionTestUtils.setField(period, "principal", new BigDecimal("10000.00"));
        ReflectionTestUtils.setField(period, "interestCharged", new BigDecimal("1000.00"));
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>(List.of(period));

        ReflectionTestUtils.setField(loan, "client", client);
        ReflectionTestUtils.setField(loan, "actualDisbursementDate", DISBURSEMENT_DATE);
        ReflectionTestUtils.setField(loan, "expectedDisbursementDate", DISBURSEMENT_DATE);
        ReflectionTestUtils.setField(loan, "loanProduct", loanProduct);
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", scheduleDetail);
        ReflectionTestUtils.setField(loan, "charges", new LinkedHashSet<>(List.of(penalty)));
        ReflectionTestUtils.setField(loan, "repaymentScheduleInstallments", installments);
        ReflectionTestUtils.setField(loan, "transactionProcessorFactory", new LoanRepaymentScheduleTransactionProcessorFactory());
        ReflectionTestUtils.setField(loan, "summary", new LoanSummary());

        final LoanTransaction payoff = repayment(40L, DISBURSEMENT_DATE, "10500.00");
        final ChangedTransactionDetail settled = new LoanRepaymentScheduleTransactionProcessorFactory().determineProcessor(null)
                .handleTransaction(DISBURSEMENT_DATE, new ArrayList<>(List.of(payoff)), KES, installments, Set.of(penalty));
        final LoanTransaction persistedPayoff = settled.getNewTransactionMappings().get(40L) == null ? payoff
                : settled.getNewTransactionMappings().get(40L);
        ReflectionTestUtils.setField(persistedPayoff, "id", 40L);
        ReflectionTestUtils.setField(loan, "loanTransactions", new ArrayList<>(List.of(persistedPayoff)));
        assertTrue(loan.getTotalInterestCancelled().isGreaterThanZero(),
                "the early receipt must cancel interest before the waiver, otherwise the memo is never created");

        final HistoricalPenaltyWaiverResult result = loan.waiveLoanChargeHistorically(penalty, new LinkedHashMap<>(), new ArrayList<>(),
                new ArrayList<>(), null, null, DISBURSEMENT_DATE, Money.zero(KES));

        final LoanTransaction memoOnReversedReceipt = activeCancellationTransaction(loan);
        assertNotNull(memoOnReversedReceipt, "the waiver must write the memo while the replacement is still off the loan");
        assertTrue(persistedPayoff.isReversed());
        assertEquals(persistedPayoff.getId(), memoOnReversedReceipt.getOriginalTransactionId(),
                "before the replacement is saved, the memo is tied to the receipt the waiver reversed");
        assertAmount(loan.getTotalInterestCancelled().getAmount().toPlainString(),
                memoOnReversedReceipt.getInterestPortion(KES).getAmount());

        adoptReplacements(loan, result);
        final LoanTransaction liveReceipt = result.getChangedTransactionDetail().getNewTransactionMappings()
                .get(persistedPayoff.getId());
        assertNotNull(liveReceipt);

        loan.resyncFutureInterestCancellation();

        final LoanTransaction memoOnLiveReceipt = activeCancellationTransaction(loan);
        assertNotNull(memoOnLiveReceipt);
        assertEquals(liveReceipt.getId(), memoOnLiveReceipt.getOriginalTransactionId(),
                "once the replacement is saved, the memo must leave the reversed receipt");
        assertTrue(liveReceipt.isNotReversed());
        assertAmount(loan.getTotalInterestCancelled().getAmount().toPlainString(), activeCancellation(loan));
    }

    @Test
    @DisplayName("waives only the requested portion when a partial waiver amount is supplied")
    public void waivesOnlyTheRequestedPortion() {
        final Fixture fixture = new Fixture();

        final HistoricalPenaltyWaiverResult result = fixture.loan.waiveLoanChargeHistorically(fixture.penalty,
                new LinkedHashMap<>(), new ArrayList<>(), new ArrayList<>(), null, new BigDecimal("2000.00"), JANUARY_DUE,
                Money.zero(KES));

        assertAmount("2000.00", result.getWaiveTransaction().getAmount(KES).getAmount());
        assertAmount("2000.00", fixture.penalty.getAmountWaived(KES).getAmount());
        // The unwaived remainder is still a genuine obligation and is still collected by the repayments.
        assertAmount("3000.00", fixture.penalty.getAmountPaid(KES).getAmount());
        // Nothing left owing, so it cannot be mistaken for a CGLT-624 residual (waived-but-still-outstanding). The
        // charge does end up flagged waived: updatePaidAmountBy sets that on any fully covered charge with a waived
        // amount.
        assertAmount("0.00", fixture.penalty.getAmountOutstanding(KES).getAmount());
    }

    @Test
    @DisplayName("falls back to the charge due date when no effective date is supplied")
    public void fallsBackToTheChargeDueDate() {
        final Fixture fixture = new Fixture();

        final HistoricalPenaltyWaiverResult result = fixture.loan.waiveLoanChargeHistorically(fixture.penalty,
                new LinkedHashMap<>(), new ArrayList<>(), new ArrayList<>(), null, null, null, Money.zero(KES));

        assertEquals(JANUARY_DUE, result.getWaiveTransaction().getTransactionDate());
    }

    @Test
    @DisplayName("releases the cash that paid the penalty so the client stops paying for a waived charge")
    public void releasesTheCashThatPaidTheWaivedPenalty() {
        final Fixture fixture = new Fixture();

        final BigDecimal paidBefore = totalOfEveryLiveRepayment(fixture.loan);
        final BigDecimal penaltyPaidBefore = penaltyPortionOfEveryLiveRepayment(fixture.loan);

        final HistoricalPenaltyWaiverResult result = fixture.loan.waiveLoanChargeHistorically(fixture.penalty,
                new LinkedHashMap<>(), new ArrayList<>(), new ArrayList<>(), null, null, JANUARY_DUE, Money.zero(KES));

        adoptReplacements(fixture.loan, result);

        assertAmount("5000.00", fixture.penalty.getAmountWaived(KES).getAmount());
        assertAmount("0.00", fixture.penalty.getAmountPaid(KES).getAmount());

        // The whole point of the correction: no live repayment may still be paying a waived penalty.
        assertEquals(BigDecimal.ZERO.setScale(2), penaltyStillPaidByRepayments(fixture.loan, fixture.penalty).setScale(2),
                "a repayment is still allocated to the waived penalty, so the client paid for it and got nothing back");

        // The client paid what they paid; only the split may move.
        assertAmount(paidBefore.toPlainString(), totalOfEveryLiveRepayment(fixture.loan));

        // The repayments stop funding penalties by exactly the waived amount, so that money now buys something else.
        assertAmount(penaltyPaidBefore.subtract(PENALTY_AMOUNT).toPlainString(),
                penaltyPortionOfEveryLiveRepayment(fixture.loan));

        // Nothing may leak: every repayment still splits exactly into its components.
        for (final LoanTransaction transaction : fixture.loan.getLoanTransactions()) {
            if (transaction.isReversed() || !transaction.isRepayment()) {
                continue;
            }
            final BigDecimal split = transaction.getPrincipalPortion(KES).getAmount()
                    .add(transaction.getInterestPortion(KES).getAmount()).add(transaction.getFeeChargesPortion(KES).getAmount())
                    .add(transaction.getPenaltyChargesPortion(KES).getAmount())
                    .add(transaction.getOverPaymentPortion(KES).getAmount());
            assertAmount(transaction.getAmount(KES).getAmount().toPlainString(), split);
        }
    }

    @Test
    @DisplayName("undoing the waiver reverses it and makes the penalty owed again, so the repayments settle it as before")
    public void undoingTheWaiverMakesThePenaltyOwedAgain() {
        final Fixture fixture = new Fixture();
        final HistoricalPenaltyWaiverResult result = fixture.loan.waiveLoanChargeHistorically(fixture.penalty, new LinkedHashMap<>(),
                new ArrayList<>(), new ArrayList<>(), null, null, JANUARY_DUE, Money.zero(KES));
        adoptReplacements(fixture.loan, result);
        final LoanTransaction waiver = result.getWaiveTransaction();
        assertAmount("0.00", penaltyPortionOfEveryLiveRepayment(fixture.loan));
        ReflectionTestUtils.setField(fixture.loan, "loanStatus", LoanStatus.ACTIVE.getValue());
        final HolidayDetailDTO holidays = mock(HolidayDetailDTO.class);
        when(holidays.isAllowTransactionsOnHoliday()).thenReturn(true);
        when(holidays.isAllowTransactionsOnNonWorkingDay()).thenReturn(true);
        final ScheduleGeneratorDTO schedule = mock(ScheduleGeneratorDTO.class);
        when(schedule.getHolidayDetailDTO()).thenReturn(holidays);
        final LoanTransaction nothing = LoanTransaction.repayment(fixture.loan.getOffice(), Money.zero(KES), null,
                waiver.getTransactionDate(), null);

        final LoanLifecycleStateMachine lifecycle = mock(LoanLifecycleStateMachine.class, call -> LoanStatus.ACTIVE);
        fixture.loan.adjustExistingTransaction(nothing, lifecycle, waiver, new ArrayList<>(), new ArrayList<>(), schedule, false);

        assertTrue(waiver.isReversed());
        assertAmount("0.00", fixture.penalty.getAmountWaived(KES).getAmount());
        assertFalse(fixture.penalty.isWaived());
        assertAmount("5000.00", fixture.penalty.getAmountPaid(KES).add(fixture.penalty.getAmountOutstanding(KES)).getAmount());
    }

    private LoanTransaction activeCancellationTransaction(final Loan loan) {
        LoanTransaction active = null;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isFutureInterestCancellation()) {
                active = transaction;
            }
        }
        return active;
    }

    private LoanCharge penaltyDue(final Loan loan, final LocalDate dueDate, final String amount) {
        final Charge definition = mock(Charge.class);
        when(definition.isPenalty()).thenReturn(true);
        when(definition.getChargeTimeType()).thenReturn(ChargeTimeType.SPECIFIED_DUE_DATE.getValue());
        final BigDecimal value = new BigDecimal(amount);
        return new LoanCharge(loan, definition, value, value, ChargeTimeType.SPECIFIED_DUE_DATE, ChargeCalculationType.FLAT, dueDate,
                ChargePaymentMode.REGULAR, 1, value);
    }

    private LoanTransaction transactionById(final Loan loan, final Long id) {
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (id != null && id.equals(transaction.getId())) {
                return transaction;
            }
        }
        return null;
    }

    private BigDecimal activeCancellation(final Loan loan) {
        BigDecimal total = BigDecimal.ZERO;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isFutureInterestCancellation()) {
                total = total.add(transaction.getInterestPortion(KES).getAmount());
            }
        }
        return total;
    }

    private BigDecimal penaltyPortionOfEveryLiveRepayment(final Loan loan) {
        BigDecimal total = BigDecimal.ZERO;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!transaction.isReversed() && transaction.isRepayment()) {
                total = total.add(transaction.getPenaltyChargesPortion(KES).getAmount());
            }
        }
        return total;
    }

    /** Sum of the amounts non-reversed repayments still allocate to the given charge. */
    private BigDecimal penaltyStillPaidByRepayments(final Loan loan, final LoanCharge charge) {
        BigDecimal total = BigDecimal.ZERO;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isReversed() || !transaction.isRepayment()) {
                continue;
            }
            for (final LoanChargePaidBy paidBy : transaction.getLoanChargesPaid()) {
                if (paidBy.getLoanCharge() == charge) {
                    total = total.add(paidBy.getAmount());
                }
            }
        }
        return total;
    }

    private BigDecimal totalOfEveryLiveRepayment(final Loan loan) {
        BigDecimal total = BigDecimal.ZERO;
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (!transaction.isReversed() && transaction.isRepayment()) {
                total = total.add(transaction.getAmount(KES).getAmount());
            }
        }
        return total;
    }

    /** Mirrors what HistoricalPenaltyWaiverService persists once the replay returns. */
    private void adoptReplacements(final Loan loan, final HistoricalPenaltyWaiverResult result) {
        long nextId = 500L;
        for (final LoanTransaction replacement : result.getChangedTransactionDetail().getNewTransactionMappings().values()) {
            ReflectionTestUtils.setField(replacement, "id", nextId++);
            loan.getLoanTransactions().add(replacement);
        }
    }

    /** A three-instalment loan whose January repayment settled a 5,000 penalty. */
    private final class Fixture {

        private final Loan loan = new Loan();
        private final LoanCharge penalty;
        private final LoanTransaction january;

        private Fixture() {
            final LoanProductRelatedDetail scheduleDetail = mock(LoanProductRelatedDetail.class);
            when(scheduleDetail.getCurrency()).thenReturn(KES);
            when(scheduleDetail.isInterestRecalculationEnabled()).thenReturn(false);

            this.penalty = januaryPenalty(this.loan);

            final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>(
                    List.of(installment(1, DISBURSEMENT_DATE, JANUARY_DUE), installment(2, JANUARY_DUE, FEBRUARY_DUE),
                            installment(3, FEBRUARY_DUE, MARCH_DUE)));

            final org.apache.fineract.portfolio.loanproduct.domain.LoanProduct loanProduct = mock(
                    org.apache.fineract.portfolio.loanproduct.domain.LoanProduct.class);
            when(loanProduct.isPeriodicAccrualAccountingEnabled()).thenReturn(false);

            final org.apache.fineract.portfolio.client.domain.Client client = mock(
                    org.apache.fineract.portfolio.client.domain.Client.class);
            when(client.getOffice()).thenReturn(mock(Office.class));

            ReflectionTestUtils.setField(this.loan, "client", client);
            ReflectionTestUtils.setField(this.loan, "actualDisbursementDate", DISBURSEMENT_DATE);
            ReflectionTestUtils.setField(this.loan, "expectedDisbursementDate", DISBURSEMENT_DATE);
            ReflectionTestUtils.setField(this.loan, "loanProduct", loanProduct);
            ReflectionTestUtils.setField(this.loan, "loanRepaymentScheduleDetail", scheduleDetail);
            ReflectionTestUtils.setField(this.loan, "charges", new LinkedHashSet<>(List.of(this.penalty)));
            ReflectionTestUtils.setField(this.loan, "repaymentScheduleInstallments", installments);
            ReflectionTestUtils.setField(this.loan, "transactionProcessorFactory",
                    new LoanRepaymentScheduleTransactionProcessorFactory());
            ReflectionTestUtils.setField(this.loan, "summary", new LoanSummary());

            final List<LoanTransaction> seed = new ArrayList<>(List.of(repayment(1L, JANUARY_DUE, "16000.00"),
                    repayment(2L, FEBRUARY_DUE, "11000.00"), repayment(3L, MARCH_DUE, "11000.00")));
            ReflectionTestUtils.setField(this.loan, "loanTransactions", seed);

            // Establish the "before" state: replay once so the penalty is settled by January, then adopt the
            // replacements as persisted, as the write service does.
            final ChangedTransactionDetail changed = new LoanRepaymentScheduleTransactionProcessorFactory()
                    .determineProcessor(null)
                    .handleTransaction(DISBURSEMENT_DATE, seed, KES, installments, Set.of(this.penalty));
            final List<LoanTransaction> persisted = new ArrayList<>();
            long nextId = 100L;
            for (final LoanTransaction original : seed) {
                final LoanTransaction replacement = changed.getNewTransactionMappings().get(original.getId());
                if (replacement != null) {
                    ReflectionTestUtils.setField(replacement, "id", nextId++);
                    persisted.add(replacement);
                } else if (!original.isReversed()) {
                    persisted.add(original);
                }
            }
            ReflectionTestUtils.setField(this.loan, "loanTransactions", persisted);
            this.january = persisted.get(0);
        }
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due) {
        return new LoanRepaymentScheduleInstallment(null, number, from, due, new BigDecimal("10000.00"), new BigDecimal("1000.00"),
                BigDecimal.ZERO, BigDecimal.ZERO, false, null);
    }

    private LoanCharge januaryPenalty(final Loan loan) {
        final Charge definition = mock(Charge.class);
        when(definition.isPenalty()).thenReturn(true);
        when(definition.getChargeTimeType()).thenReturn(ChargeTimeType.SPECIFIED_DUE_DATE.getValue());
        return new LoanCharge(loan, definition, PENALTY_AMOUNT, PENALTY_AMOUNT, ChargeTimeType.SPECIFIED_DUE_DATE,
                ChargeCalculationType.FLAT, JANUARY_DUE, ChargePaymentMode.REGULAR, 1, PENALTY_AMOUNT);
    }

    private LoanTransaction repayment(final Long id, final LocalDate date, final String amount) {
        final LoanTransaction transaction = LoanTransaction.repayment(mock(Office.class), Money.of(KES, new BigDecimal(amount)), null,
                date, null);
        ReflectionTestUtils.setField(transaction, "id", id);
        return transaction;
    }

    private static void assertAmount(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "expected " + expected + " but was " + actual);
    }
}
