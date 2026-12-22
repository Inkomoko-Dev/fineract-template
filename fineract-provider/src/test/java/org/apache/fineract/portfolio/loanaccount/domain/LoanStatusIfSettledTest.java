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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** CGLT-873: a late-fee rectify can settle a loan; its status must then follow, as it does after a repayment. */
class LoanStatusIfSettledTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);
    private static final LocalDate DISBURSED_ON = LocalDate.of(2026, 1, 1);
    private static final LocalDate PAID_ON = LocalDate.of(2026, 2, 1);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 3, 1))));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void aSettledLoanHoldingACreditBecomesOverpaid() {
        final Loan loan = loan(LoanStatus.ACTIVE, "100.00", "125.00");

        assertTrue(loan.updateStatusIfSettled());

        assertEquals(LoanStatus.OVERPAID.getValue(), loan.getLoanStatus());
        assertNull(loan.getClosedOnDate());
    }

    @Test
    void aSettledLoanWithNothingOverCloses() {
        final Loan loan = loan(LoanStatus.ACTIVE, "100.00", "100.00");

        assertTrue(loan.updateStatusIfSettled());

        assertEquals(LoanStatus.CLOSED_OBLIGATIONS_MET.getValue(), loan.getLoanStatus());
        assertEquals(PAID_ON, loan.getClosedOnDate());
    }

    @Test
    void aLoanThatStillOwesStaysActive() {
        final Loan loan = loan(LoanStatus.ACTIVE, "60.00", "60.00");

        assertFalse(loan.updateStatusIfSettled());

        assertEquals(LoanStatus.ACTIVE.getValue(), loan.getLoanStatus());
    }

    @Test
    void aLoanThatIsNotActiveIsLeftAlone() {
        final Loan loan = loan(LoanStatus.CLOSED_WRITTEN_OFF, "100.00", "125.00");

        assertFalse(loan.updateStatusIfSettled());

        assertEquals(LoanStatus.CLOSED_WRITTEN_OFF.getValue(), loan.getLoanStatus());
    }

    private static Loan loan(final LoanStatus status, final String principalPaid, final String repaid) {
        final LoanRepaymentScheduleInstallment installment = new LoanRepaymentScheduleInstallment(null, 1, DISBURSED_ON, PAID_ON,
                new BigDecimal("100.00"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, null);
        installment.payPrincipalComponent(PAID_ON, Money.of(KES, new BigDecimal(principalPaid)));

        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getCurrency()).thenReturn(KES);
        when(detail.getPrincipal()).thenReturn(Money.of(KES, new BigDecimal("100.00")));

        final Loan loan = new Loan();
        ReflectionTestUtils.setField(loan, "loanStatus", status.getValue());
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", detail);
        ReflectionTestUtils.setField(loan, "summary", LoanSummary.create(BigDecimal.ZERO));
        ReflectionTestUtils.setField(loan, "loanSummaryWrapper", new LoanSummaryWrapper());
        ReflectionTestUtils.setField(loan, "loanLifecycleStateMachine",
                new DefaultLoanLifecycleStateMachine(List.of(LoanStatus.values())));
        loan.setActualDisbursementDate(DISBURSED_ON);
        loan.addLoanTransaction(LoanTransaction.disbursement(null, Money.of(KES, new BigDecimal("100.00")), null, DISBURSED_ON, null));
        loan.addLoanTransaction(LoanTransaction.repayment(null, Money.of(KES, new BigDecimal(repaid)), null, PAID_ON, null));
        loan.getRepaymentScheduleInstallments().add(installment);
        loan.updateLoanSummaryDerivedFields();
        return loan;
    }
}
