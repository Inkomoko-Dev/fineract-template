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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.RescheduleFromDateStrategy;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanSummary;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.service.LoanRescheduleRequestWritePlatformService;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BulkRescheduleLoanSnapshotServiceTest {

    private final BulkRescheduleLoanSnapshotService snapshotService = new BulkRescheduleLoanSnapshotService();

    @Mock
    private Loan loan;

    @Mock
    private LoanProductRelatedDetail detail;

    @Test
    void readsNominalRateFromRepaymentScheduleDetail() {
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(detail);
        when(detail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("15.00"));

        assertThat(snapshotService.currentNominalInterestRate(loan)).isEqualByComparingTo("15.00");
    }

    @Test
    void appliesPostSuccessSnapshotFromLoan() {
        final BulkRescheduleResult result = new BulkRescheduleResult();
        result.setOriginalInterestRate(new BigDecimal("15"));
        result.setTotalOutstanding(new BigDecimal("1000"));
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(detail);
        when(detail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("10"));
        when(loan.getSummary()).thenReturn(null);
        when(loan.getRepaymentScheduleInstallments()).thenReturn(Collections.emptyList());

        snapshotService.applyPostSuccessSnapshot(result, loan);

        assertThat(result.getOriginalInterestRate()).isEqualByComparingTo("15");
        assertThat(result.getTotalOutstanding()).isEqualByComparingTo("1000");
        assertThat(result.getNewInterestRate()).isEqualByComparingTo("10");
        assertThat(result.getNewTotalOutstanding()).isNull();
        assertThat(result.getNewTerm()).isEqualTo(0);
        assertThat(result.getNextScheduledInstallment()).isNull();
    }

    @Test
    void previewUsesProjectedOutstandingAndLeavesCurrentOutstandingIntact() {
        final BulkRescheduleResult result = enrichPreview(false);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.PREVIEW_MATCHED);
        assertThat(result.getTotalOutstanding()).isEqualByComparingTo("1000.00");
        assertThat(result.getNewTotalOutstanding()).isEqualByComparingTo("870.29");
        assertThat(result.getNextScheduledInstallment()).isEqualTo(LocalDate.of(2026, 12, 15));
    }

    @Test
    void failedProjectionLeavesProjectedOutstandingAndNextInstallmentEmpty() {
        final BulkRescheduleResult result = enrichPreview(true);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.FAILED);
        assertThat(result.getTotalOutstanding()).isEqualByComparingTo("1000.00");
        assertThat(result.getNewTotalOutstanding()).isNull();
        assertThat(result.getNextScheduledInstallment()).isNull();
        assertThat(result.getErrorMessage()).contains("Schedule calculation failed");
    }

    @Test
    void enginePassesRescheduleTermsToProjectionWithoutCallingCreateOrApprove() {
        final var writeService = mock(LoanRescheduleRequestWritePlatformService.class);
        final var engine = new BulkLoanRescheduleEngine(writeService, new FromJsonHelper());
        final var details = new ReschedulingDetailsDto();
        details.setRescheduleFromDate(LocalDate.of(2026, 12, 15));
        details.setNewInterestRate(new BigDecimal("6.5"));
        details.setRepaymentEvery(2);
        details.setPreserveLoanTermDuration(true);
        details.setCarryForwardChargeId(17L);
        when(loan.getId()).thenReturn(42L);
        when(writeService.projectTotalOutstanding(any(), eq(false))).thenReturn(new BigDecimal("870.29"));

        assertThat(engine.projectTotalOutstanding(loan, details)).isEqualByComparingTo("870.29");

        final var command = ArgumentCaptor.forClass(JsonCommand.class);
        verify(writeService).projectTotalOutstanding(command.capture(), eq(false));
        verifyNoMoreInteractions(writeService);
        final var terms = command.getValue().parsedJson().getAsJsonObject();
        assertThat(terms.get("loanId").getAsLong()).isEqualTo(42L);
        assertThat(terms.get("rescheduleFromDate").getAsString()).isEqualTo("2026-12-15");
        assertThat(terms.get("newInterestRate").getAsBigDecimal()).isEqualByComparingTo("6.5");
        assertThat(terms.get("repaymentEvery").getAsInt()).isEqualTo(2);
        assertThat(terms.get("preserveLoanTermDuration").getAsBoolean()).isTrue();
        assertThat(terms.get("carryForwardChargeId").getAsLong()).isEqualTo(17L);
    }

    @Test
    void previewSkipsLoanOutsideTheSelectedOfficeSubtree() {
        final var resultRepository = mock(BulkRescheduleResultRepository.class);
        final var loanRepository = mock(LoanRepository.class);
        final var validationService = mock(BulkRescheduleValidationService.class);
        final var engine = mock(BulkLoanRescheduleEngine.class);
        final var worker = new BulkReschedulePreviewWorker(resultRepository, loanRepository, validationService, snapshotService, engine);
        final var result = new BulkRescheduleResult();
        result.setLoanId(42L);
        result.setStatus(BulkRescheduleResultStatus.PREVIEW_MATCHED);
        final var execution = previewExecution();
        result.setExecution(execution);
        when(resultRepository.findById(73L)).thenReturn(Optional.of(result));
        when(loanRepository.findById(42L)).thenReturn(Optional.of(loan));
        when(validationService.resolveOfficeIds(execution.getUser(), 2L)).thenReturn(List.of(2L));

        worker.enrichResult(73L, new ReschedulingDetailsDto(), RescheduleFromDateStrategy.NEXT_UNPAID);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(result.getExcludeReason()).contains("outside the selected bulk reschedule office scope");
        verify(validationService).isLoanInOfficeScope(loan, List.of(2L));
        verifyNoInteractions(engine);
        verify(resultRepository).save(result);
    }

    @Test
    void previewLeavesEarlyMismatchRowSkipped() {
        final var resultRepository = mock(BulkRescheduleResultRepository.class);
        final var loanRepository = mock(LoanRepository.class);
        final var validationService = mock(BulkRescheduleValidationService.class);
        final var engine = mock(BulkLoanRescheduleEngine.class);
        final var worker = new BulkReschedulePreviewWorker(resultRepository, loanRepository, validationService, snapshotService, engine);
        final var result = new BulkRescheduleResult();
        result.setLoanId(42L);
        result.setStatus(BulkRescheduleResultStatus.SKIPPED);
        result.setExcludeReason(BulkRescheduleValidationService.SKIP_INTEREST_METHOD_MISMATCH);
        when(resultRepository.findById(73L)).thenReturn(Optional.of(result));

        worker.enrichResult(73L, new ReschedulingDetailsDto(), RescheduleFromDateStrategy.NEXT_UNPAID);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(result.getExcludeReason()).isEqualTo(BulkRescheduleValidationService.SKIP_INTEREST_METHOD_MISMATCH);
        verifyNoInteractions(loanRepository, validationService, engine);
        verify(resultRepository).findById(73L);
        verifyNoMoreInteractions(resultRepository);
    }

    private BulkRescheduleExecution previewExecution() {
        final var execution = new BulkRescheduleExecution();
        execution.setOfficeId(2L);
        execution.setUser(mock(AppUser.class));
        execution.setFiltersJson("{\"officeId\":2,\"interestMethod\":\"" + InterestMethod.FLAT.name() + "\"}");
        return execution;
    }

    private BulkRescheduleResult enrichPreview(final boolean failProjection) {
        final var resultRepository = mock(BulkRescheduleResultRepository.class);
        final var loanRepository = mock(LoanRepository.class);
        final var validationService = mock(BulkRescheduleValidationService.class);
        final var engine = mock(BulkLoanRescheduleEngine.class);
        final var worker = new BulkReschedulePreviewWorker(resultRepository, loanRepository, validationService, snapshotService, engine);
        final var result = new BulkRescheduleResult();
        result.setLoanId(42L);
        result.setStatus(BulkRescheduleResultStatus.PREVIEW_MATCHED);
        final var execution = previewExecution();
        result.setExecution(execution);
        when(validationService.resolveOfficeIds(execution.getUser(), 2L)).thenReturn(List.of(2L, 3L));
        when(validationService.isLoanInOfficeScope(loan, List.of(2L, 3L))).thenReturn(true);
        final var summary = LoanSummary.create(BigDecimal.ZERO);
        summary.updateTotalOutstanding(new BigDecimal("1000.00"));
        final var dueDate = LocalDate.of(2026, 12, 15);
        final var installment = new LoanRepaymentScheduleInstallment(loan, 1, dueDate.minusMonths(1), dueDate, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, false, Collections.emptySet());
        final var details = new ReschedulingDetailsDto();
        details.setNewInterestRate(new BigDecimal("6.5"));

        when(resultRepository.findById(73L)).thenReturn(Optional.of(result));
        when(loanRepository.findById(42L)).thenReturn(Optional.of(loan));
        when(loan.getSummary()).thenReturn(summary);
        when(loan.getRepaymentScheduleInstallments()).thenReturn(List.of(installment));
        when(validationService.validateLoanEligibilityForReschedule(loan)).thenReturn(List.of());
        if (failProjection) {
            when(engine.projectTotalOutstanding(eq(loan), any())).thenThrow(new IllegalStateException("Schedule calculation failed"));
        } else {
            when(engine.projectTotalOutstanding(eq(loan), any())).thenReturn(new BigDecimal("870.29"));
        }

        worker.enrichResult(73L, details, RescheduleFromDateStrategy.NEXT_UNPAID);

        final var projectionDetails = ArgumentCaptor.forClass(ReschedulingDetailsDto.class);
        verify(engine).projectTotalOutstanding(eq(loan), projectionDetails.capture());
        assertThat(projectionDetails.getValue().getRescheduleFromDate()).isEqualTo(dueDate);
        assertThat(details.getRescheduleFromDate()).isNull();
        verify(resultRepository).save(result);
        return result;
    }
}
