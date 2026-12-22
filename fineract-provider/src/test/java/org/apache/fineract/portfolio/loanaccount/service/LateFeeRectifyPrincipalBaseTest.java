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

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** CGLT-852: a gap-fill fee is charged on its own installment's principal, never on another installment's fee base. */
class LateFeeRectifyPrincipalBaseTest {

    private static final BigDecimal PRINCIPAL = new BigDecimal("16666.67");
    private static final BigDecimal OUTSTANDING = new BigDecimal("6666.67");

    @Test
    void installmentWithAnEarlierFeeKeepsThatFeesBase() {
        assertEquals(new BigDecimal("15000.00"),
                LoanLateFeeRectifyService.gapFillPrincipalBase(new BigDecimal("15000.00"), PRINCIPAL, OUTSTANDING));
    }

    @Test
    void installmentWithoutAnEarlierFeeUsesItsOwnScheduledPrincipal() {
        // Before this fix the base of the latest fee on any other installment of the loan was used here.
        assertEquals(PRINCIPAL, LoanLateFeeRectifyService.gapFillPrincipalBase(null, PRINCIPAL, OUTSTANDING));
    }

    @Test
    void installmentWithNoScheduledPrincipalFallsBackToItsOutstanding() {
        assertEquals(OUTSTANDING, LoanLateFeeRectifyService.gapFillPrincipalBase(null, BigDecimal.ZERO, OUTSTANDING));
    }
}
