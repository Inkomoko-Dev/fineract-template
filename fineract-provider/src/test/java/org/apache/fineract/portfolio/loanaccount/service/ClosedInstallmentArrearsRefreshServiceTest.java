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

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ClosedInstallmentArrearsRefreshServiceTest {

    @Mock
    private LoanAssembler loanAssembler;

    @Mock
    private LoanArrearsAgingService loanArrearsAgingService;

    @Mock
    private Loan loan;

    @Mock
    private LoanProduct loanProduct;

    @Mock
    private LoanProductRelatedDetail scheduleDetail;

    @Test
    void currentScheduleUsesTheLoanAgingUpdate() {
        when(this.loanAssembler.assembleFrom(41L)).thenReturn(this.loan);
        when(this.loan.isOpen()).thenReturn(true);
        when(this.loan.repaymentScheduleDetail()).thenReturn(this.scheduleDetail);
        when(this.scheduleDetail.isInterestRecalculationEnabled()).thenReturn(false);

        refresh().refresh(41L);

        verify(this.loanArrearsAgingService).updateLoanArrearsAgeingDetails(this.loan);
        verify(this.loanArrearsAgingService, never()).updateLoanArrearsAgeingDetailsWithOriginalSchedule(this.loan);
    }

    @Test
    void originalScheduleUsesTheHistoryPath() {
        when(this.loanAssembler.assembleFrom(42L)).thenReturn(this.loan);
        when(this.loan.isOpen()).thenReturn(true);
        when(this.loan.repaymentScheduleDetail()).thenReturn(this.scheduleDetail);
        when(this.scheduleDetail.isInterestRecalculationEnabled()).thenReturn(true);
        when(this.loan.loanProduct()).thenReturn(this.loanProduct);
        when(this.loanProduct.isArrearsBasedOnOriginalSchedule()).thenReturn(true);

        refresh().refresh(42L);

        verify(this.loanArrearsAgingService).updateLoanArrearsAgeingDetailsWithOriginalSchedule(this.loan);
        verify(this.loanArrearsAgingService, never()).updateLoanArrearsAgeingDetails(this.loan);
    }

    @Test
    void closedLoanUsesTheCurrentScheduleUpdate() {
        when(this.loanAssembler.assembleFrom(43L)).thenReturn(this.loan);
        when(this.loan.isOpen()).thenReturn(false);

        refresh().refresh(43L);

        verify(this.loanArrearsAgingService).updateLoanArrearsAgeingDetails(this.loan);
        verify(this.loanArrearsAgingService, never()).updateLoanArrearsAgeingDetailsWithOriginalSchedule(this.loan);
    }

    private ClosedInstallmentArrearsRefreshService refresh() {
        return new ClosedInstallmentArrearsRefreshService(this.loanAssembler, this.loanArrearsAgingService);
    }
}
