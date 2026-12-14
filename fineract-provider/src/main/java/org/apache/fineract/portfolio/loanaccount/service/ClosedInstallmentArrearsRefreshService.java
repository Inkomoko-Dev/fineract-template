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

import lombok.RequiredArgsConstructor;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.springframework.stereotype.Service;

/**
 * Uses the arrears aging service for one loan, including loans aged from the original schedule. Each deployment keeps
 * the rules already implemented by {@link LoanArrearsAgingServiceImpl}.
 */
@Service
@RequiredArgsConstructor
public class ClosedInstallmentArrearsRefreshService implements ClosedInstallmentArrearsRefresh {

    private final LoanAssembler loanAssembler;
    private final LoanArrearsAgingService loanArrearsAgingService;

    @Override
    public void refresh(final Long loanId) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (loan.isOpen() && loan.repaymentScheduleDetail().isInterestRecalculationEnabled()
                && loan.loanProduct().isArrearsBasedOnOriginalSchedule()) {
            this.loanArrearsAgingService.updateLoanArrearsAgeingDetailsWithOriginalSchedule(loan);
        } else {
            this.loanArrearsAgingService.updateLoanArrearsAgeingDetails(loan);
        }
    }
}
