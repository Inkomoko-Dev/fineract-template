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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowProjectionData;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowReport;
import org.apache.fineract.portfolio.loanaccount.data.LoanNetCashFlowData;
import org.apache.fineract.portfolio.loanaccount.domain.IcReviewLevelConfigRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrixLevelRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagementRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleAssembler;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.junit.jupiter.api.Test;

/** CGLT-876: cashflow ceiling must not collapse to 0 from integer half-horizon or null Month0. */
class LoanDecisionCashflowCeilingTest {

    @Test
    void missingNetCashflowReturnsZero() {
        final LoanReadPlatformService reads = mock(LoanReadPlatformService.class);
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(1L);
        when(reads.retrieveCashFlowReport(1L)).thenReturn(new LoanCashFlowReport());
        assertEquals(0, newService(reads).getMaxLoanAmountFromCashFlow(loan).compareTo(BigDecimal.ZERO));
    }

    @Test
    void oneProjectionMonthUsesHalfHorizonNotIntegerZero() {
        final LoanReadPlatformService reads = mock(LoanReadPlatformService.class);
        final Loan loan = mock(Loan.class);
        final LoanProduct product = mock(LoanProduct.class);
        when(loan.getId()).thenReturn(2L);
        when(loan.getLoanProduct()).thenReturn(product);
        when(product.getAllowableDSCR()).thenReturn(new BigDecimal("1.5"));

        final LoanNetCashFlowData net = new LoanNetCashFlowData();
        net.setMonth0(new BigDecimal("100000"));
        final LoanCashFlowReport report = new LoanCashFlowReport();
        report.setNetCashFlowData(net);
        report.setCashFlowProjectionDataList(List.of(new LoanCashFlowProjectionData()));
        when(reads.retrieveCashFlowReport(2L)).thenReturn(report);

        // 1.5 * 100000 * (1/2) = 75000
        assertEquals(0, new BigDecimal("75000.00000000").compareTo(newService(reads).getMaxLoanAmountFromCashFlow(loan)));
    }

    @Test
    void emptyProjectionsReturnZero() {
        final LoanReadPlatformService reads = mock(LoanReadPlatformService.class);
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(3L);
        final LoanNetCashFlowData net = new LoanNetCashFlowData();
        net.setMonth0(new BigDecimal("100000"));
        final LoanCashFlowReport report = new LoanCashFlowReport();
        report.setNetCashFlowData(net);
        report.setCashFlowProjectionDataList(Collections.emptyList());
        when(reads.retrieveCashFlowReport(3L)).thenReturn(report);

        assertEquals(0, newService(reads).getMaxLoanAmountFromCashFlow(loan).compareTo(BigDecimal.ZERO));
    }

    private static LoanDecisionStateUtilService newService(final LoanReadPlatformService reads) {
        return new LoanDecisionStateUtilService(mock(ConfigurationReadPlatformService.class), mock(LoanDecisionRepository.class),
                mock(CalendarInstanceRepository.class), mock(ConfigurationDomainService.class), mock(LoanUtilService.class),
                mock(LoanScheduleAssembler.class), mock(LoanRepositoryWrapper.class), reads,
                mock(LoanCollateralManagementRepository.class), mock(DynamicIcReviewLevelHelper.class),
                mock(IcReviewLevelConfigRepository.class), mock(LoanApprovalMatrixLevelRepository.class));
    }
}
