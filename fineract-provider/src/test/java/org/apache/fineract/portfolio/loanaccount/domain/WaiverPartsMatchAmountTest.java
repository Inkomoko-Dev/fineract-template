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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** CGLT-797: a waiver whose parts don't add up to its amount is refused instead of saved. */
class WaiverPartsMatchAmountTest {

    private static final MonetaryCurrency RWF = new MonetaryCurrency("RWF", 0, 0);
    private static final LocalDate DATE = LocalDate.of(2026, 12, 8);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Kigali", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, DATE)));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    @DisplayName("the old swapped shape (amount 0, interest above 0) is refused")
    void zeroAmountCarryingInterestIsRefused() {
        assertThrows(GeneralPlatformDomainRuleException.class, () -> interestWaiver("0", "1000", "0"));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> interestWaiver("5000", "8000", "3000"));
    }

    @Test
    @DisplayName("an interest waiver split into accrued and unaccrued parts is accepted")
    void consistentInterestWaiverIsAccepted() {
        assertDoesNotThrow(() -> interestWaiver("8000", "5000", "3000"));
        assertDoesNotThrow(() -> interestWaiver("8000", "8000", "0"));
    }

    @Test
    @DisplayName("the zero waiver used as the waive-interest form default is still allowed")
    void zeroTemplateIsAccepted() {
        assertDoesNotThrow(() -> interestWaiver("0", "0", "0"));
    }

    @Test
    @DisplayName("a charge waiver must match its fee, penalty and unaccrued parts")
    void chargeWaiverPartsMustMatch() {
        assertDoesNotThrow(() -> chargeWaiver("2500", "0", "2000", "500"));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> chargeWaiver("0", "0", "2500", "0"));
        assertThrows(GeneralPlatformDomainRuleException.class, () -> chargeWaiver("2500", "0", "1000", "0"));
    }

    private static LoanTransaction interestWaiver(final String amount, final String interest, final String unrecognized) {
        return LoanTransaction.waiver(mock(Office.class), mock(Loan.class), money(amount), DATE, money(interest), money(unrecognized),
                null);
    }

    private static LoanTransaction chargeWaiver(final String amount, final String fee, final String penalty, final String unrecognized) {
        return LoanTransaction.waiveLoanCharge(mock(Loan.class), mock(Office.class), money(amount), DATE, money(fee), money(penalty),
                money(unrecognized));
    }

    private static Money money(final String value) {
        return Money.of(RWF, new BigDecimal(value));
    }
}
