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

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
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
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * CGLT-797: a waiver must reach the numbers the schedule and loan summary are built from.
 */
public class LoanChargeWaiverScheduleTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);
    private static final LocalDate DISBURSED = LocalDate.of(2026, 1, 5);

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
    @DisplayName("waiving an overdue penalty clears it on the schedule, not only on the charge")
    public void fullWaiverReachesTheSchedule() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanRepaymentScheduleInstallment second = installment(2, LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 2, 11), "125.83");
        final LoanInstallmentCharge row = new LoanInstallmentCharge(new BigDecimal("125.83"), penalty, first);
        penalty.addLoanInstallmentCharges(List.of(row));

        final Money waived = penalty.waive(KES, null);

        assertEquals(0, new BigDecimal("125.83").compareTo(waived.getAmount()));
        assertEquals(0, new BigDecimal("125.83").compareTo(row.getAmountWaived(KES).getAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(row.getAmountOutstanding()));
        assertTrue(row.isWaived());

        reprocess(Set.of(penalty), first, second);

        assertEquals(0, new BigDecimal("125.83").compareTo(first.getPenaltyChargesWaived(KES).getAmount()),
                "the schedule reads the waived amount from the installment row");
        assertEquals(0, BigDecimal.ZERO.compareTo(first.getPenaltyChargesOutstanding(KES).getAmount()),
                "the waived penalty must no longer be owed on the schedule");
    }

    @Test
    @DisplayName("a penalty spread over two installments is waived on both")
    public void fullWaiverCoversEveryInstallmentRow() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanRepaymentScheduleInstallment second = installment(2, LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 3, 11), "200");
        final LoanInstallmentCharge firstRow = new LoanInstallmentCharge(new BigDecimal("80"), penalty, first);
        final LoanInstallmentCharge secondRow = new LoanInstallmentCharge(new BigDecimal("120"), penalty, second);
        penalty.addLoanInstallmentCharges(List.of(secondRow, firstRow));

        penalty.waive(KES, null);
        reprocess(Set.of(penalty), first, second);

        assertEquals(0, BigDecimal.ZERO.compareTo(first.getPenaltyChargesOutstanding(KES).getAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(second.getPenaltyChargesOutstanding(KES).getAmount()));
        assertEquals(0, new BigDecimal("80").compareTo(first.getPenaltyChargesWaived(KES).getAmount()));
        assertEquals(0, new BigDecimal("120").compareTo(second.getPenaltyChargesWaived(KES).getAmount()));
    }

    @Test
    @DisplayName("a partial waiver is spread over the rows from the earliest installment")
    public void partialWaiverIsSpreadEarliestFirst() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanRepaymentScheduleInstallment second = installment(2, LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 3, 11), "200");
        final LoanInstallmentCharge firstRow = new LoanInstallmentCharge(new BigDecimal("80"), penalty, first);
        final LoanInstallmentCharge secondRow = new LoanInstallmentCharge(new BigDecimal("120"), penalty, second);
        penalty.addLoanInstallmentCharges(List.of(secondRow, firstRow));

        penalty.waivePartially(KES, null, new BigDecimal("100"));

        assertEquals(0, new BigDecimal("80").compareTo(firstRow.getAmountWaived(KES).getAmount()));
        assertTrue(firstRow.isWaived());
        assertEquals(0, new BigDecimal("20").compareTo(secondRow.getAmountWaived(KES).getAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(secondRow.getAmountOutstanding()));
        assertFalse(secondRow.isWaived(), "a row with a balance left must not be flagged as waived");

        reprocess(Set.of(penalty), first, second);

        assertEquals(0, BigDecimal.ZERO.compareTo(first.getPenaltyChargesOutstanding(KES).getAmount()));
        assertEquals(0, new BigDecimal("100").compareTo(second.getPenaltyChargesOutstanding(KES).getAmount()));
    }

    @Test
    @DisplayName("the replay's reset does not bring a waived penalty back onto the schedule")
    public void waiverSurvivesTheReplayReset() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 2, 11), "125.83");
        final LoanInstallmentCharge row = new LoanInstallmentCharge(new BigDecimal("125.83"), penalty, first);
        penalty.addLoanInstallmentCharges(List.of(row));

        penalty.waive(KES, null);
        penalty.resetPaidAmount(KES);
        reprocess(Set.of(penalty), first);

        assertEquals(0, BigDecimal.ZERO.compareTo(row.getAmountOutstanding()));
        assertEquals(0, BigDecimal.ZERO.compareTo(first.getPenaltyChargesOutstanding(KES).getAmount()));
    }

    @Test
    @DisplayName("an interest waiver records the full amount and posts only the accrued part as interest")
    public void interestWaiverKeepsTheFullAmountAndPostsOnlyTheAccruedPart() {
        final Money amount = Money.of(KES, new BigDecimal("8000"));
        final Money receivable = Money.of(KES, new BigDecimal("5000"));
        final Money unrecognized = amount.minus(receivable);

        final LoanTransaction waiver = LoanTransaction.waiver(mock(Office.class), mock(Loan.class), amount, DISBURSED, receivable,
                unrecognized, null);

        assertEquals(0, new BigDecimal("8000").compareTo(waiver.getAmount(KES).getAmount()),
                "the transaction must carry the full waiver, not only the receivable part");

        // What the processor does with it: waive 8,000 of scheduled interest, then keep only the accrued part for the GL.
        waiver.resetDerivedComponents();
        waiver.updateComponents(Money.zero(KES), amount, Money.zero(KES), Money.zero(KES));
        waiver.adjustInterestComponent(KES);

        assertEquals(0, new BigDecimal("5000").compareTo(waiver.getInterestPortion(KES).getAmount()));
        assertEquals(0, new BigDecimal("3000").compareTo(waiver.getUnrecognizedIncomePortion(KES).getAmount()));
    }

    @Test
    @DisplayName("a replay keeps an interest waiver's recognised/unrecognised split, so the waiver is not reversed")
    public void replayKeepsTheInterestWaiverSplit() {
        final Money amount = Money.of(KES, new BigDecimal("8000"));
        final Money receivable = Money.of(KES, new BigDecimal("2500"));
        final LoanTransaction stored = LoanTransaction.waiver(mock(Office.class), mock(Loan.class), amount, DISBURSED, receivable,
                amount.minus(receivable), null);
        processWaiver(stored, amount);
        assertEquals(0, new BigDecimal("2500").compareTo(stored.getInterestPortion(KES).getAmount()));

        final LoanTransaction replayed = LoanTransaction.copyTransactionProperties(stored);
        processWaiver(replayed, amount);

        assertEquals(0, new BigDecimal("2500").compareTo(replayed.getInterestPortion(KES).getAmount()),
                "the replay must not book the never-accrued 5,500 as recognised interest");
        assertTrue(LoanTransaction.transactionAmountsMatch(KES, stored, replayed), "an unchanged waiver must not be reversed");
    }

    @Test
    @DisplayName("an interest waiver saved before the fix (amount and interest swapped) replays exactly as before")
    public void legacySwappedWaiverReplaysUnchanged() {
        // Before CGLT-797: amount = the receivable part (5,000), interest = 5,000, unrecognised = 3,000 never applied.
        final Money receivable = Money.of(KES, new BigDecimal("5000"));
        // The factory now refuses parts that don't add up to the amount, so build a consistent waiver and let the
        // processor step below give it the stored legacy shape (interest 5,000 with 3,000 unrecognised).
        final LoanTransaction stored = LoanTransaction.waiver(mock(Office.class), mock(Loan.class), receivable, DISBURSED,
                Money.of(KES, new BigDecimal("2000")), Money.of(KES, new BigDecimal("3000")), null);
        stored.resetDerivedComponents();
        stored.updateComponents(Money.zero(KES), receivable, Money.zero(KES), Money.zero(KES));

        final LoanTransaction replayed = LoanTransaction.copyTransactionProperties(stored);
        processWaiver(replayed, receivable);

        assertEquals(0, new BigDecimal("5000").compareTo(replayed.getInterestPortion(KES).getAmount()));
        assertTrue(LoanTransaction.transactionAmountsMatch(KES, stored, replayed),
                "a legacy waiver must not be reversed and re-posted by the next replay");
    }

    @Test
    @DisplayName("undoing a waiver makes the penalty owed again on the charge, its rows and the schedule")
    public void undoneWaiverIsOwedAgain() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanRepaymentScheduleInstallment second = installment(2, LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 3, 11), "200");
        final LoanInstallmentCharge firstRow = new LoanInstallmentCharge(new BigDecimal("80"), penalty, first);
        final LoanInstallmentCharge secondRow = new LoanInstallmentCharge(new BigDecimal("120"), penalty, second);
        penalty.addLoanInstallmentCharges(List.of(secondRow, firstRow));
        final Money waived = penalty.waive(KES, null);

        final Money restored = penalty.undoWaiver(KES, waived, null);
        reprocess(Set.of(penalty), first, second);

        assertAmount("200", restored.getAmount());
        assertAmount("200", penalty.getAmountOutstanding(KES).getAmount());
        assertAmount("0", penalty.getAmountWaived(KES).getAmount());
        assertFalse(penalty.isWaived());
        assertFalse(firstRow.isWaived());
        assertAmount("80", first.getPenaltyChargesOutstanding(KES).getAmount());
        assertAmount("120", second.getPenaltyChargesOutstanding(KES).getAmount());
    }

    @Test
    @DisplayName("undoing one of two waivers on a penalty keeps the other")
    public void undoingOneOfTwoWaiversKeepsTheOther() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanRepaymentScheduleInstallment second = installment(2, LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 3, 11), "200");
        final LoanInstallmentCharge firstRow = new LoanInstallmentCharge(new BigDecimal("80"), penalty, first);
        final LoanInstallmentCharge secondRow = new LoanInstallmentCharge(new BigDecimal("120"), penalty, second);
        penalty.addLoanInstallmentCharges(List.of(secondRow, firstRow));
        penalty.waivePartially(KES, null, new BigDecimal("50"));
        penalty.waivePartially(KES, null, new BigDecimal("150"));

        penalty.undoWaiver(KES, Money.of(KES, new BigDecimal("150")), null);
        reprocess(Set.of(penalty), first, second);

        assertAmount("150", penalty.getAmountOutstanding(KES).getAmount());
        assertAmount("50", penalty.getAmountWaived(KES).getAmount());
        assertAmount("30", first.getPenaltyChargesOutstanding(KES).getAmount());
        assertAmount("120", second.getPenaltyChargesOutstanding(KES).getAmount());
    }

    @Test
    @DisplayName("undoing a waiver recorded before CGLT-797, whose rows were never waived, does not waive or owe twice")
    public void undoingALegacyWaiverLeavesTheRowsOwedOnce() {
        final LoanRepaymentScheduleInstallment first = installment(1, DISBURSED, LocalDate.of(2026, 2, 5));
        final LoanCharge penalty = overduePenalty(LocalDate.of(2026, 2, 11), "125.83");
        penalty.waive(KES, null);
        final LoanInstallmentCharge row = new LoanInstallmentCharge(new BigDecimal("125.83"), penalty, first);
        penalty.addLoanInstallmentCharges(List.of(row));

        penalty.undoWaiver(KES, Money.of(KES, new BigDecimal("125.83")), null);
        reprocess(Set.of(penalty), first);

        assertAmount("125.83", penalty.getAmountOutstanding(KES).getAmount());
        assertAmount("125.83", row.getAmountOutstanding());
        assertAmount("125.83", first.getPenaltyChargesOutstanding(KES).getAmount());
    }

    private static void assertAmount(final String expected, final BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    /** What the repayment processor does to an interest waiver: waive the scheduled interest, then keep the recognised part. */
    private void processWaiver(final LoanTransaction waiver, final Money interestWaivedOnSchedule) {
        waiver.resetDerivedComponents();
        waiver.updateComponents(Money.zero(KES), interestWaivedOnSchedule, Money.zero(KES), Money.zero(KES));
        waiver.adjustInterestComponent(KES);
    }

    private void reprocess(final Set<LoanCharge> charges, final LoanRepaymentScheduleInstallment... installments) {
        new LoanRepaymentScheduleProcessingWrapper().reprocess(KES, DISBURSED, List.of(installments), charges);
    }

    private LoanRepaymentScheduleInstallment installment(final Integer installmentNumber, final LocalDate fromDate,
            final LocalDate dueDate) {
        return new LoanRepaymentScheduleInstallment(null, installmentNumber, fromDate, dueDate, new BigDecimal("1666.67"),
                new BigDecimal("83.33"), BigDecimal.ZERO, BigDecimal.ZERO, false, null);
    }

    private LoanCharge overduePenalty(final LocalDate dueDate, final String amount) {
        final BigDecimal value = new BigDecimal(amount);
        final LoanCharge loanCharge = new LoanCharge();
        ReflectionTestUtils.setField(loanCharge, "penaltyCharge", true);
        ReflectionTestUtils.setField(loanCharge, "chargeTime", ChargeTimeType.OVERDUE_INSTALLMENT.getValue());
        ReflectionTestUtils.setField(loanCharge, "chargeCalculation", ChargeCalculationType.FLAT.getValue());
        ReflectionTestUtils.setField(loanCharge, "dueDate", dueDate);
        ReflectionTestUtils.setField(loanCharge, "amount", value);
        ReflectionTestUtils.setField(loanCharge, "amountOutstanding", value);
        ReflectionTestUtils.setField(loanCharge, "amountOrPercentage", value);
        return loanCharge;
    }
}
