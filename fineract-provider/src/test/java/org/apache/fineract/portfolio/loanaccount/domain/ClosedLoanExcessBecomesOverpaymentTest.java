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
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.FineractStyleLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * CGLT-394: cash received after the schedule is already settled is an overpayment liability, not a redraw deposit.
 * The repayment's overpayment portion is the amount the cash accounting processor credits to the overpayment account
 * ({@code CashBasedAccountingProcessorForLoan} credits {@code CashAccountsForLoan.OVERPAYMENT} for that portion).
 */
class ClosedLoanExcessBecomesOverpaymentTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);
    private static final LocalDate DISBURSED_ON = LocalDate.of(2026, 1, 1);
    private static final LocalDate DUE_ON = LocalDate.of(2026, 2, 1);
    private static final LocalDate PAID_ON = LocalDate.of(2026, 2, 1);
    private static final LocalDate EXCESS_ON = LocalDate.of(2026, 3, 2);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, EXCESS_ON)));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void excessAfterTheScheduleIsSettledBecomesAnOverpaymentAndNotADeposit() {
        final LoanRepaymentScheduleInstallment installment = new LoanRepaymentScheduleInstallment(null, 1, DISBURSED_ON, DUE_ON,
                new BigDecimal("100.00"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, null);
        installment.payPrincipalComponent(PAID_ON, Money.of(KES, new BigDecimal("100.00")));
        assertTrue(installment.isObligationsMet());

        final LoanTransaction settlingRepayment = LoanTransaction.repayment(null, Money.of(KES, new BigDecimal("100.00")), null, PAID_ON,
                null);
        final LoanTransaction excess = LoanTransaction.repayment(null, Money.of(KES, new BigDecimal("25.00")), null, EXCESS_ON, null);
        new FineractStyleLoanRepaymentScheduleTransactionProcessor().handleTransaction(excess, KES, List.of(installment), Set.of());

        assertEquals(0, new BigDecimal("25.00").compareTo(excess.getOverPaymentPortion(KES).getAmount()));
        assertEquals(0, new BigDecimal("100.00").compareTo(installment.getPrincipalCompleted(KES).getAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(installment.getInterestCancelled(KES).getAmount()));
        assertFalse(excess.isDepositRedraw());

        final Loan loan = closedLoan(installment, settlingRepayment, excess);
        loan.updateLoanSummaryDerivedFields();
        ReflectionTestUtils.invokeMethod(loan, "doPostLoanTransactionChecks", EXCESS_ON,
                new DefaultLoanLifecycleStateMachine(List.of(LoanStatus.values())));

        assertEquals(LoanStatus.OVERPAID.getValue(), loan.getLoanStatus());
        assertEquals(0, new BigDecimal("25.00").compareTo(loan.getTotalOverpaid()));
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            assertFalse(transaction.isDepositRedraw());
        }
    }

    private static Loan closedLoan(final LoanRepaymentScheduleInstallment installment, final LoanTransaction settlingRepayment,
            final LoanTransaction excess) {
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getCurrency()).thenReturn(KES);
        when(detail.getPrincipal()).thenReturn(Money.of(KES, new BigDecimal("100.00")));

        final Loan loan = new Loan();
        ReflectionTestUtils.setField(loan, "loanStatus", LoanStatus.CLOSED_OBLIGATIONS_MET.getValue());
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", detail);
        ReflectionTestUtils.setField(loan, "summary", LoanSummary.create(BigDecimal.ZERO));
        ReflectionTestUtils.setField(loan, "loanSummaryWrapper", new LoanSummaryWrapper());
        loan.setActualDisbursementDate(DISBURSED_ON);
        loan.addLoanTransaction(LoanTransaction.disbursement(null, Money.of(KES, new BigDecimal("100.00")), null, DISBURSED_ON, null));
        loan.addLoanTransaction(settlingRepayment);
        loan.addLoanTransaction(excess);
        loan.getRepaymentScheduleInstallments().add(installment);
        return loan;
    }
}
