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
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.HeavensFamilyLoanRepaymentScheduleTransactionProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class HeavensFamilyChargesWaiverTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 1, 16))));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void chargesWaiverBeforeTheDueDateDoesNotCancelLaterInterest() {
        final LoanRepaymentScheduleInstallment current = new LoanRepaymentScheduleInstallment(null, 1, LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 2, 1), new BigDecimal("500.00"), new BigDecimal("50.00"), new BigDecimal("10.00"), BigDecimal.ZERO,
                false, null);
        final LoanRepaymentScheduleInstallment later = new LoanRepaymentScheduleInstallment(null, 2, LocalDate.of(2026, 2, 1),
                LocalDate.of(2026, 3, 1), new BigDecimal("500.00"), new BigDecimal("50.00"), BigDecimal.ZERO, BigDecimal.ZERO, false,
                null);
        final LoanTransaction waiver = LoanTransaction.waiveLoanCharge(null, null, Money.of(KES, new BigDecimal("10.00")),
                LocalDate.of(2026, 1, 16), Money.of(KES, new BigDecimal("10.00")), Money.zero(KES), Money.zero(KES));

        new HeavensFamilyLoanRepaymentScheduleTransactionProcessor().handleTransaction(waiver, KES, List.of(current, later), Set.of());

        assertEquals(0, BigDecimal.ZERO.compareTo(later.getInterestCancelled(KES).getAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(current.getInterestCancelled(KES).getAmount()));
    }
}
