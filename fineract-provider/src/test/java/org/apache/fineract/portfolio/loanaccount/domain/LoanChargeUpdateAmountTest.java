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

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class LoanChargeUpdateAmountTest {

    @Test
    void cappedLateFeeKeepsItsOutstandingInStepWithTheAmount() {
        // CGLT-852: the penalty job cuts the fee that crosses the disbursed-principal cap. Loan.addLoanCharge rebuilds an
        // overdue-installment charge from its outstanding amount, so the outstanding must follow the cut amount.
        final LoanCharge charge = new LoanCharge();
        ReflectionTestUtils.setField(charge, "amount", new BigDecimal("1000.00"));
        ReflectionTestUtils.setField(charge, "amountOutstanding", new BigDecimal("1000.00"));

        charge.updateAmount(new BigDecimal("100.00"));

        assertEquals(0, new BigDecimal("100.00").compareTo(charge.amount()));
        assertEquals(0, new BigDecimal("100.00").compareTo(charge.amountOutstanding()));
    }
}
