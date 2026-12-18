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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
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
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** CGLT-852 / GL reversal review: rectify reverses only the removed late fees' share of an accrual. */
class LateFeeRectifyAccrualReversalTest {

    private static final MonetaryCurrency RWF = new MonetaryCurrency("RWF", 0, 0);
    private static final LocalDate ACCRUED_ON = LocalDate.of(2026, 11, 4);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;
    private Loan loan;
    private Office office;
    private LoanCharge removedDailyFee;
    private LoanCharge keptMonthlyFee;
    private LoanRepaymentScheduleInstallment installment;
    private final List<LoanTransaction> transactions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Kigali", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 12, 18))));

        this.loan = mock(Loan.class);
        this.office = mock(Office.class);
        when(this.loan.getCurrency()).thenReturn(RWF);
        when(this.loan.getLoanTransactions()).thenReturn(this.transactions);
        doAnswer(call -> this.transactions.add(call.getArgument(0))).when(this.loan).addLoanTransaction(any(LoanTransaction.class));
        this.removedDailyFee = charge(501L);
        this.keptMonthlyFee = charge(502L);
        this.installment = new LoanRepaymentScheduleInstallment(this.loan, 3, LocalDate.of(2026, 10, 4), LocalDate.of(2026, 11, 4),
                new BigDecimal("75000"), new BigDecimal("7500"), BigDecimal.ZERO, new BigDecimal("2500"), false, null);
        this.installment.updateAccrualPortion(money("7500"), money("0"), money("2500"));
        when(this.loan.fetchRepaymentScheduleInstallment(3)).thenReturn(this.installment);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    @DisplayName("an accrual of interest plus two late fees keeps the interest and the kept fee")
    void onlyTheRemovedPenaltyIsReversed() {
        final LoanTransaction accrual = accrual("7500", "2500");
        paidBy(accrual, this.removedDailyFee, "300");
        paidBy(accrual, this.keptMonthlyFee, "2200");

        assertEquals(1, LoanLateFeeRectifyService.reverseAccruedPenalties(this.loan, Set.of(501L)));

        assertTrue(accrual.isReversed());
        assertEquals(2, this.transactions.size());
        final LoanTransaction replacement = this.transactions.get(1);
        assertFalse(replacement.isReversed());
        assertTrue(replacement.isAccrual());
        assertEquals(ACCRUED_ON, replacement.getTransactionDate());
        assertAmount("9700", replacement.getAmount(RWF));
        assertAmount("7500", replacement.getInterestPortion(RWF));
        assertAmount("2200", replacement.getPenaltyChargesPortion(RWF));
        assertEquals(1, replacement.getLoanChargesPaid().size());
        assertEquals(this.keptMonthlyFee, replacement.getLoanChargesPaid().iterator().next().getLoanCharge());

        assertAmount("2200", this.installment.getPenaltyAccrued(RWF));
        assertAmount("7500", this.installment.getInterestAccrued(RWF));
    }

    @Test
    @DisplayName("an accrual that only carried the removed fee is reversed with no replacement")
    void penaltyOnlyAccrualIsReversedWithoutReplacement() {
        final LoanTransaction accrual = accrual(null, "300");
        paidBy(accrual, this.removedDailyFee, "300");

        assertEquals(1, LoanLateFeeRectifyService.reverseAccruedPenalties(this.loan, Set.of(501L)));

        assertTrue(accrual.isReversed());
        assertEquals(1, this.transactions.size());
    }

    @Test
    @DisplayName("accruals that do not carry a removed fee are left alone")
    void unrelatedAccrualsAreUntouched() {
        final LoanTransaction accrual = accrual("7500", "2200");
        paidBy(accrual, this.keptMonthlyFee, "2200");

        assertEquals(0, LoanLateFeeRectifyService.reverseAccruedPenalties(this.loan, Set.of(501L)));

        assertFalse(accrual.isReversed());
        assertEquals(1, this.transactions.size());
        assertAmount("2500", this.installment.getPenaltyAccrued(RWF));
    }

    private LoanTransaction accrual(final String interest, final String penalty) {
        final BigDecimal i = interest == null ? null : new BigDecimal(interest);
        final BigDecimal p = new BigDecimal(penalty);
        final LoanTransaction accrual = LoanTransaction.accrueTransaction(this.loan, this.office, ACCRUED_ON,
                (i == null ? BigDecimal.ZERO : i).add(p), i, null, p);
        this.transactions.add(accrual);
        return accrual;
    }

    private static void paidBy(final LoanTransaction accrual, final LoanCharge charge, final String amount) {
        accrual.getLoanChargesPaid().add(new LoanChargePaidBy(accrual, charge, new BigDecimal(amount), 3));
    }

    private static LoanCharge charge(final Long id) {
        final LoanCharge charge = mock(LoanCharge.class);
        when(charge.getId()).thenReturn(id);
        return charge;
    }

    private static Money money(final String value) {
        return Money.of(RWF, new BigDecimal(value));
    }

    private static void assertAmount(final String expected, final Money actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual.getAmount()), () -> "expected " + expected + " but was " + actual);
    }
}
