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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * CGLT-394: money received above the outstanding balance of a loan that is already closed (obligations met) is a
 * Closed-Overpaid liability. The lifecycle must accept that overpayment. Written-off loans stay written off.
 */
class DefaultLoanLifecycleStateMachineClosedOverpaymentTest {

    @Test
    void closedObligationsMetLoanCanAcceptAnOverpayment() {
        final DefaultLoanLifecycleStateMachine machine = machine();

        assertThat(machine.transition(LoanEvent.LOAN_OVERPAYMENT, LoanStatus.CLOSED_OBLIGATIONS_MET))
                .isEqualTo(LoanStatus.OVERPAID);
        assertThat(machine.transition(LoanEvent.LOAN_REPAYMENT_OR_WAIVER, LoanStatus.CLOSED_OBLIGATIONS_MET))
                .isEqualTo(LoanStatus.ACTIVE);
        assertThat(machine.transition(LoanEvent.LOAN_OVERPAYMENT, LoanStatus.ACTIVE)).isEqualTo(LoanStatus.OVERPAID);
        assertThat(machine.transition(LoanEvent.LOAN_REPAYMENT_OR_WAIVER, LoanStatus.OVERPAID)).isEqualTo(LoanStatus.ACTIVE);
    }

    @Test
    void overpaidLoanKeepsTheOverpaymentLiability() {
        final DefaultLoanLifecycleStateMachine machine = machine();

        assertThat(machine.transition(LoanEvent.LOAN_OVERPAYMENT, LoanStatus.OVERPAID)).isEqualTo(LoanStatus.OVERPAID);
    }

    @Test
    void writtenOffLoanDoesNotAcceptAnOverpayment() {
        final DefaultLoanLifecycleStateMachine machine = machine();

        assertThat(machine.transition(LoanEvent.LOAN_OVERPAYMENT, LoanStatus.CLOSED_WRITTEN_OFF))
                .isEqualTo(LoanStatus.CLOSED_WRITTEN_OFF);
        assertThat(machine.transition(LoanEvent.LOAN_REPAYMENT_OR_WAIVER, LoanStatus.CLOSED_WRITTEN_OFF))
                .isEqualTo(LoanStatus.CLOSED_WRITTEN_OFF);
    }

    private static DefaultLoanLifecycleStateMachine machine() {
        return new DefaultLoanLifecycleStateMachine(Arrays.asList(LoanStatus.values()));
    }
}
