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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.OverdueLoanScheduleData;
import org.apache.fineract.portfolio.loanproduct.data.LoanOverdueDTO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * CGLT-852, decision of 18 Dec 2026: the overdue penalty job charges 2% of each overdue installment's principal, per
 * installment, through {@code applyChargeToOverdueLoanInstallment}. The flat monthly charge is gone.
 */
class OverdueChargePerInstallmentRuleTest {

    private static final Long LOAN_ID = 412345L;
    private static final Long CHARGE_ID = 9L;
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 18);

    private LoanWritePlatformServiceJpaRepositoryImpl service;
    private LoanReadPlatformService loanReadPlatformService;
    private LoanDailyLateFeeService loanDailyLateFeeService;
    private LoanChargeReadPlatformService loanChargeReadPlatformService;
    private Loan loan;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE)));
        this.service = mock(LoanWritePlatformServiceJpaRepositoryImpl.class, CALLS_REAL_METHODS);
        this.loanReadPlatformService = mock(LoanReadPlatformService.class);
        this.loanDailyLateFeeService = mock(LoanDailyLateFeeService.class);
        final ConfigurationDomainService configurationDomainService = mock(ConfigurationDomainService.class);
        when(configurationDomainService.retrievePenaltyWaitPeriod()).thenReturn(5L);
        this.loan = mock(Loan.class);
        ReflectionTestUtils.setField(this.service, "loanReadPlatformService", this.loanReadPlatformService);
        ReflectionTestUtils.setField(this.service, "loanDailyLateFeeService", this.loanDailyLateFeeService);
        // Rectified loan (no flat late fees left) unless a test says otherwise.
        this.loanChargeReadPlatformService = mock(LoanChargeReadPlatformService.class);
        ReflectionTestUtils.setField(this.service, "loanChargeReadPlatformService", this.loanChargeReadPlatformService);
        ReflectionTestUtils.setField(this.service, "configurationDomainService", configurationDomainService);
        ReflectionTestUtils.setField(this.service, "fromApiJsonHelper", new FromJsonHelper());
    }

    @Test
    void jobChargesEveryOverdueInstallmentAndNeverPostsTheFlatMonthlyCharge() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(1, "2026-10-01", null), overdue(2, "2026-11-01", null)));
        stubCharge(1, new LoanOverdueDTO(this.loan, false, LocalDate.of(2026, 10, 7), LocalDate.of(2026, 10, 7)));
        stubCharge(2, new LoanOverdueDTO(this.loan, true, LocalDate.of(2026, 11, 7), LocalDate.of(2026, 11, 7)));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.service).applyChargeToOverdueLoanInstallment(eq(LOAN_ID), eq(CHARGE_ID), eq(1), any(JsonCommand.class), any(),
                anyList(), anyList());
        verify(this.service).applyChargeToOverdueLoanInstallment(eq(LOAN_ID), eq(CHARGE_ID), eq(2), any(JsonCommand.class), any(),
                anyList(), anyList());
        verify(this.loanDailyLateFeeService).finalizeOverdueCharges(eq(this.loan), anyList(), anyList(), eq(true),
                eq(LocalDate.of(2026, 10, 7)), eq(LocalDate.of(2026, 11, 7)));
        verifyNoMoreInteractions(this.loanDailyLateFeeService);
    }

    @Test
    void chargeIsPercentageOfTheInstallmentsUnpaidPrincipal() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(3, "2026-11-01", null)));
        stubCharge(3, new LoanOverdueDTO(this.loan, false, BUSINESS_DATE, LocalDate.of(2026, 11, 7)));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        final ArgumentCaptor<JsonCommand> command = ArgumentCaptor.forClass(JsonCommand.class);
        verify(this.service).applyChargeToOverdueLoanInstallment(eq(LOAN_ID), eq(CHARGE_ID), eq(3), command.capture(), any(), anyList(),
                anyList());
        // LoanCharge.createNewFromJson takes the charge's percentage of "principal": the installment's unpaid principal.
        assertEquals(new BigDecimal("16666.67"), command.getValue().bigDecimalValueOfParameterNamed("principal"));
        assertEquals(LocalDate.of(2026, 11, 1), command.getValue().localDateValueOfParameterNamed("dueDate"));
    }

    @Test
    void loanWithNothingOverdueIsLeftAlone() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID)).thenReturn(List.of());

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verifyNoInteractions(this.loanDailyLateFeeService);
    }

    @Test
    void installmentWithNothingToChargeDoesNotDropChargesOfEarlierInstallments() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(1, "2026-10-01", null), overdue(2, "2026-11-01", null)));
        stubCharge(1, new LoanOverdueDTO(this.loan, false, LocalDate.of(2026, 10, 7), LocalDate.of(2026, 10, 7)));
        // Inside the arrears tolerance: the classic code answers with no loan and no charge date.
        stubCharge(2, new LoanOverdueDTO(null, false, BUSINESS_DATE, null));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.loanDailyLateFeeService).finalizeOverdueCharges(eq(this.loan), anyList(), anyList(), eq(false),
                eq(LocalDate.of(2026, 10, 7)), eq(LocalDate.of(2026, 10, 7)));
    }

    @Test
    void alreadyChargedInstallmentsLeaveTheLoanUntouched() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(1, "2026-10-01", null)));
        stubCharge(1, new LoanOverdueDTO(null, false, BUSINESS_DATE, LocalDate.of(2026, 10, 1)));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.loanDailyLateFeeService, never()).finalizeOverdueCharges(any(), anyList(), anyList(), anyBoolean(), any(), any());
    }

    @Test
    void onlyInstallmentsUpToTheChargesMaximumOccurrenceAreCharged() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(1, "2026-10-01", 1), overdue(2, "2026-11-01", 1)));
        stubCharge(1, new LoanOverdueDTO(this.loan, false, LocalDate.of(2026, 10, 7), LocalDate.of(2026, 10, 7)));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.service, never()).applyChargeToOverdueLoanInstallment(anyLong(), anyLong(), eq(2), any(), any(), anyList(),
                anyList());
    }

    @Test
    void aLoneOverdueInstallmentPastTheMaximumOccurrenceIsNotCharged() {
        // Limit 1, only installment 2 overdue: the limit used to be checked only when it was below the number of overdue rows.
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(2, "2026-11-01", 1)));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.service, never()).applyChargeToOverdueLoanInstallment(anyLong(), anyLong(), anyInt(), any(), any(), anyList(),
                anyList());
    }

    @Test
    void installmentsWithinTheMaximumOccurrenceAreStillCharged() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(2, "2026-10-01", 3), overdue(3, "2026-11-01", 3), overdue(4, "2026-12-01", 3)));
        stubCharge(2, new LoanOverdueDTO(this.loan, false, LocalDate.of(2026, 10, 7), LocalDate.of(2026, 10, 7)));
        stubCharge(3, new LoanOverdueDTO(this.loan, false, LocalDate.of(2026, 11, 7), LocalDate.of(2026, 11, 7)));

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.service).applyChargeToOverdueLoanInstallment(eq(LOAN_ID), eq(CHARGE_ID), eq(2), any(), any(), anyList(), anyList());
        verify(this.service).applyChargeToOverdueLoanInstallment(eq(LOAN_ID), eq(CHARGE_ID), eq(3), any(), any(), anyList(), anyList());
        verify(this.service, never()).applyChargeToOverdueLoanInstallment(anyLong(), anyLong(), eq(4), any(), any(), anyList(),
                anyList());
    }

    /**
     * D4 (loan 432919): the old flat fees have no installment link, so the per-installment check cannot see them. Charging
     * before rectify added 133.33 next to the flat 400 for December. The job must leave such a loan alone.
     */
    @Test
    void loanStillHoldingFlatLateFeesIsNotChargedUntilRectified() {
        when(this.loanReadPlatformService.retrieveLoanAccountWithOverdueInstallments(5L, Boolean.TRUE, LOAN_ID))
                .thenReturn(List.of(overdue(3, "2026-12-10", null)));
        when(this.loanChargeReadPlatformService.hasLateFeesAwaitingRectify(LOAN_ID)).thenReturn(true);

        this.service.applyOverdueChargesForLoan(LOAN_ID, null);

        verify(this.service, never()).applyChargeToOverdueLoanInstallment(anyLong(), anyLong(), any(), any(), any(), anyList(),
                anyList());
        verifyNoInteractions(this.loanDailyLateFeeService);
    }

    @Test
    void perLoanPenaltyRunRefusesALoanAwaitingRectifyWithAClearMessage() {
        final LoanAssembler loanAssembler = mock(LoanAssembler.class);
        when(loanAssembler.assembleFrom(LOAN_ID)).thenReturn(this.loan);
        when(this.loan.getId()).thenReturn(LOAN_ID);
        ReflectionTestUtils.setField(this.service, "loanAssembler", loanAssembler);
        when(this.loanChargeReadPlatformService.hasLateFeesAwaitingRectify(LOAN_ID)).thenReturn(true);

        final GeneralPlatformDomainRuleException error = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> this.service.runCloneJobForLoanPenalty(LOAN_ID));

        assertEquals("error.msg.loan.late.fees.awaiting.rectify", error.getGlobalisationMessageCode());
        assertTrue(error.getDefaultUserMessage().contains("rectifyLateFees"));
        verify(this.service, never()).applyOverdueChargesForLoan(anyLong(), any());
    }

    private void stubCharge(final int period, final LoanOverdueDTO result) {
        doReturn(result).when(this.service).applyChargeToOverdueLoanInstallment(eq(LOAN_ID), eq(CHARGE_ID), eq(period),
                any(JsonCommand.class), any(), anyList(), anyList());
    }

    private static OverdueLoanScheduleData overdue(final int period, final String dueDate, final Integer maxOccurrence) {
        return new OverdueLoanScheduleData(LOAN_ID, CHARGE_ID, dueDate, new BigDecimal("2"), "yyyy-MM-dd", "en_GB",
                new BigDecimal("16666.67"), BigDecimal.ZERO, period, maxOccurrence);
    }
}
