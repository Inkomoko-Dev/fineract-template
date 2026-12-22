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
import static org.mockito.Mockito.mock;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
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
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.CreocoreLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.FineractStyleLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.InterestPrincipalPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.RBILoanRepaymentScheduleTransactionProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A late fee waived before CGLT-797 is waived on the charge but its per-installment row still shows the fee owing. The
 * replay reads the schedule's penalty from that row, so a later repayment paid the "owing" fee, found no unpaid charge
 * to attach it to and parked the money as overpayment while the installment's interest stayed owing (loans 433654 and
 * 420744 after a late-fee rectify).
 */
public class LegacyWaivedPenaltyRowReplayTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, null);
    private static final LocalDate DISBURSED = LocalDate.of(2026, 1, 1);
    private static final LocalDate JANUARY_DUE = LocalDate.of(2026, 1, 15);
    private static final LocalDate FEBRUARY_DUE = LocalDate.of(2026, 2, 15);
    private static final LocalDate MARCH_DUE = LocalDate.of(2026, 3, 15);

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

    static List<AbstractLoanRepaymentScheduleTransactionProcessor> processors() {
        return List.of(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(),
                new InterestPrincipalPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(),
                new CreocoreLoanRepaymentScheduleTransactionProcessor(),
                new FineractStyleLoanRepaymentScheduleTransactionProcessor(), new RBILoanRepaymentScheduleTransactionProcessor());
    }

    @ParameterizedTest
    @MethodSource("processors")
    void aRepaymentIsNotParkedAsOverpaymentBehindALegacyWaivedFee(final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = installments();
        final LoanCharge waivedFee = legacyWaivedFee(installments.get(0), "50");
        final Set<LoanCharge> charges = new LinkedHashSet<>(List.of(waivedFee));

        // January paid on time; February paid in full, five days late.
        final List<LoanTransaction> transactions = new ArrayList<>(
                List.of(repayment(1L, JANUARY_DUE, "2625"), repayment(2L, FEBRUARY_DUE.plusDays(5), "2625")));

        final ChangedTransactionDetail changed = processor.handleTransaction(DISBURSED, transactions, KES, installments, charges);
        final List<LoanTransaction> surviving = surviving(transactions, changed);

        assertAmount("0", sum(surviving, t -> t.getPenaltyChargesPortion(KES)), "no repayment may pay a waived fee");
        assertAmount("0", sum(surviving, t -> t.getOverPaymentPortion(KES)), "nothing is overpaid while the loan is owed");
        assertAmount("5000", sum(surviving, t -> t.getPrincipalPortion(KES)), "principal paid");
        assertAmount("250", sum(surviving, t -> t.getInterestPortion(KES)), "interest paid");
        assertAmount("0", installments.get(1).getInterestOutstanding(KES).getAmount(), "February's interest is fully paid");
        assertAmount("0", installments.get(0).getPenaltyChargesOutstanding(KES).getAmount(), "the waived fee is not owed");
        assertAmount("50", installments.get(0).getPenaltyChargesWaived(KES).getAmount(), "the schedule shows the fee as waived");
        assertAmount("50", waivedFee.getAmountWaived(KES).getAmount(), "the charge keeps its waiver");
    }

    @ParameterizedTest
    @MethodSource("processors")
    void aPartlyRecordedLegacyWaiverIsCompletedOnTheRowsOnce(final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = installments();
        final LoanCharge fee = legacyWaivedFee(installments.get(0), "50");
        // The charge says 30 waived and 20 still owed; the row recorded none of the waiver.
        ReflectionTestUtils.setField(fee, "amountWaived", new BigDecimal("30"));
        ReflectionTestUtils.setField(fee, "amountOutstanding", new BigDecimal("20"));
        ReflectionTestUtils.setField(fee, "waived", false);
        final Set<LoanCharge> charges = new LinkedHashSet<>(List.of(fee));
        final List<LoanTransaction> transactions = new ArrayList<>(List.of(repayment(1L, JANUARY_DUE.plusDays(10), "2645")));

        final List<LoanTransaction> persisted = surviving(transactions,
                processor.handleTransaction(DISBURSED, transactions, KES, installments, charges));
        final LoanInstallmentCharge row = fee.installmentCharges().iterator().next();
        assertAmount("30", row.getAmountWaived(KES).getAmount(), "the row carries the charge's waiver");
        assertAmount("20", fee.getAmountPaid(KES).getAmount(), "the unwaived 20 is still collected");

        // A second replay must not waive the row again.
        final ChangedTransactionDetail second = processor.handleTransaction(DISBURSED, persisted, KES, installments, charges);
        assertAmount("30", row.getAmountWaived(KES).getAmount(), "the row carries the charge's waiver, once");
        assertAmount("30", installments.get(0).getPenaltyChargesWaived(KES).getAmount(), "schedule waived");
        assertAmount("20", fee.getAmountPaid(KES).getAmount(), "the unwaived 20 is still collected after a second replay");
        assertAmount("20", sum(surviving(persisted, second), t -> t.getPenaltyChargesPortion(KES)), "only the unwaived 20 is paid");
        assertAmount("0", sum(surviving(persisted, second), t -> t.getOverPaymentPortion(KES)), "nothing is overpaid");
    }

    private List<LoanRepaymentScheduleInstallment> installments() {
        final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
        installments.add(installment(1, DISBURSED, JANUARY_DUE));
        installments.add(installment(2, JANUARY_DUE, FEBRUARY_DUE));
        installments.add(installment(3, FEBRUARY_DUE, MARCH_DUE));
        return installments;
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due) {
        return new LoanRepaymentScheduleInstallment(null, number, from, due, new BigDecimal("2500"), new BigDecimal("125"),
                BigDecimal.ZERO, BigDecimal.ZERO, false, null);
    }

    /** A flat late fee on January's installment, waived on the charge only, as waivers were stored before CGLT-797. */
    private LoanCharge legacyWaivedFee(final LoanRepaymentScheduleInstallment overdueInstallment, final String amount) {
        final BigDecimal value = new BigDecimal(amount);
        final LoanCharge loanCharge = BeanUtils.instantiateClass(LoanCharge.class);
        ReflectionTestUtils.setField(loanCharge, "penaltyCharge", true);
        ReflectionTestUtils.setField(loanCharge, "chargeTime", ChargeTimeType.OVERDUE_INSTALLMENT.getValue());
        ReflectionTestUtils.setField(loanCharge, "chargeCalculation", ChargeCalculationType.FLAT.getValue());
        ReflectionTestUtils.setField(loanCharge, "dueDate", JANUARY_DUE.plusDays(6));
        ReflectionTestUtils.setField(loanCharge, "amount", value);
        ReflectionTestUtils.setField(loanCharge, "amountOrPercentage", value);
        ReflectionTestUtils.setField(loanCharge, "amountWaived", value);
        ReflectionTestUtils.setField(loanCharge, "amountOutstanding", BigDecimal.ZERO);
        ReflectionTestUtils.setField(loanCharge, "waived", true);
        loanCharge.addLoanInstallmentCharges(List.of(new LoanInstallmentCharge(value, loanCharge, overdueInstallment)));
        return loanCharge;
    }

    private LoanTransaction repayment(final Long id, final LocalDate date, final String amount) {
        final LoanTransaction transaction = LoanTransaction.repayment(mock(Office.class), Money.of(KES, new BigDecimal(amount)), null, date,
                null);
        ReflectionTestUtils.setField(transaction, "id", id);
        return transaction;
    }

    private List<LoanTransaction> surviving(final List<LoanTransaction> originals, final ChangedTransactionDetail changed) {
        final List<LoanTransaction> surviving = new ArrayList<>();
        for (final LoanTransaction original : originals) {
            final LoanTransaction replacement = changed.getNewTransactionMappings().get(original.getId());
            if (replacement != null) {
                surviving.add(replacement);
            } else if (!original.isReversed()) {
                surviving.add(original);
            }
        }
        return surviving;
    }

    private BigDecimal sum(final List<LoanTransaction> transactions, final java.util.function.Function<LoanTransaction, Money> part) {
        BigDecimal total = BigDecimal.ZERO;
        for (final LoanTransaction transaction : transactions) {
            total = total.add(part.apply(transaction).getAmount());
        }
        return total;
    }

    private static void assertAmount(final String expected, final BigDecimal actual, final String message) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> message + ": expected " + expected + " but was " + actual);
    }
}
