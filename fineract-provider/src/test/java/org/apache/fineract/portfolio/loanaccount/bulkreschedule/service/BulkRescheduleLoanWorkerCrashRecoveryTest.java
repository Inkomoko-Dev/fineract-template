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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.persistence.EntityManager;
import javax.persistence.LockModeType;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution.BulkRescheduleExecutionStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleExecutionRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRescheduleRequestToTermVariationMapping;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariationType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariations;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class BulkRescheduleLoanWorkerCrashRecoveryTest {

    @Mock
    private BulkRescheduleExecutionRepository executionRepository;
    @Mock
    private BulkRescheduleResultRepository resultRepository;
    @Mock
    private LoanRepository loanRepository;
    @Mock
    private BulkLoanRescheduleEngine rescheduleEngine;
    @Mock
    private BulkRescheduleValidationService validationService;
    @Mock
    private BulkRescheduleNoteService noteService;
    @Mock
    private BulkRescheduleLoanSnapshotService snapshotService;
    @Mock
    private LoanRescheduleRequestRepository loanRescheduleRequestRepository;

    @Mock
    private EntityManager entityManager;

    @InjectMocks
    private BulkRescheduleLoanWorker worker;

    @BeforeEach
    void injectEntityManager() {
        ReflectionTestUtils.setField(worker, "entityManager", entityManager);
    }

    @Test
    void rejectsHigherIdApprovedRequestWithUnrelatedInterestRate() {
        final BulkRescheduleResult result = resultWithId(11L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        final LoanRescheduleRequest unrelatedMaxId = approvedRequest(99L, new BigDecimal("12"), LocalDate.of(2024, 11, 2), 7L);
        final LoanRescheduleRequest attributable = approvedRequest(50L, new BigDecimal("10"), LocalDate.of(2024, 11, 2), 7L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt()))
                .thenReturn(List.of(unrelatedMaxId, attributable));
        when(resultRepository.findByRescheduleRequestId(50L)).thenReturn(Optional.empty());

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(407618L, result,
                execution, new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.SUCCEEDED);
        assertThat(resolution.getRequestId()).isEqualTo(50L);
    }

    @Test
    void acceptsExactlyOneAttributableTargetRateRequest() {
        final BulkRescheduleResult result = resultWithId(22L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        final LoanRescheduleRequest match = approvedRequest(77L, new BigDecimal("10"), LocalDate.of(2024, 11, 1), 7L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(1L, LoanStatus.APPROVED.getValue())).thenReturn(List.of(match));
        when(resultRepository.findByRescheduleRequestId(77L)).thenReturn(Optional.empty());

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(1L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.SUCCEEDED);
        assertThat(resolution.getRequestId()).isEqualTo(77L);
    }

    @Test
    void trustsEarlyPersistedRequestIdWithoutLookup() {
        final BulkRescheduleResult result = resultWithId(22L);
        result.setRescheduleRequestId(123L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(1L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.SUCCEEDED);
        assertThat(resolution.getRequestId()).isEqualTo(123L);
    }

    @Test
    void rejectsTargetRateRequestWithoutExecutionMarker() {
        final BulkRescheduleResult result = resultWithId(22L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        final LoanRescheduleRequest match = approvedRequest(77L, new BigDecimal("10"), LocalDate.of(2024, 11, 1), 99L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(1L, LoanStatus.APPROVED.getValue())).thenReturn(List.of(match));

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(1L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(resolution.getRequestId()).isNull();
    }

    @Test
    void zeroMatchesYieldsSkippedNotSucceeded() {
        final BulkRescheduleResult result = resultWithId(33L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt())).thenReturn(List.of());

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(1L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(resolution.getRequestId()).isNull();
        assertThat(resolution.getReason()).contains("no attributable");
    }

    @Test
    void journalFailureShapeWithoutRequestIdDoesNotSucceed() {
        // Approve threw during journal posting: no early-persisted request id, no attributable approved request.
        final BulkRescheduleResult result = resultWithId(66L);
        assertThat(result.getRescheduleRequestId()).isNull();
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt())).thenReturn(List.of());

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(407618L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isNotEqualTo(BulkRescheduleResultStatus.SUCCEEDED);
        assertThat(resolution.getRequestId()).isNull();
    }

    @Test
    void multipleMatchesYieldsFailedNotSucceeded() {
        final BulkRescheduleResult result = resultWithId(44L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        final LoanRescheduleRequest first = approvedRequest(10L, new BigDecimal("10"), LocalDate.of(2024, 11, 1), 7L);
        final LoanRescheduleRequest second = approvedRequest(11L, new BigDecimal("10"), LocalDate.of(2024, 11, 1), 7L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt())).thenReturn(List.of(first, second));
        when(resultRepository.findByRescheduleRequestId(10L)).thenReturn(Optional.empty());
        when(resultRepository.findByRescheduleRequestId(11L)).thenReturn(Optional.empty());

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(1L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.FAILED);
        assertThat(resolution.getRequestId()).isNull();
        assertThat(resolution.getReason()).contains("multiple");
    }

    @Test
    void claimedByAnotherResultIsNotAttributed() {
        final BulkRescheduleResult result = resultWithId(55L);
        final BulkRescheduleExecution execution = executionStartedAt(7L, LocalDateTime.of(2024, 11, 1, 10, 0));
        final LoanRescheduleRequest match = approvedRequest(88L, new BigDecimal("10"), LocalDate.of(2024, 11, 1), 7L);
        final BulkRescheduleResult otherOwner = resultWithId(999L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt())).thenReturn(List.of(match));
        when(resultRepository.findByRescheduleRequestId(88L)).thenReturn(Optional.of(otherOwner));

        final BulkRescheduleLoanWorker.CrashRecoveryResolution resolution = worker.resolveCrashRecoveryRequestId(1L, result, execution,
                new BigDecimal("10"));

        assertThat(resolution.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(resolution.getRequestId()).isNull();
    }

    @Test
    void stampBulkExecutionMarkerAppendsExecutionId() {
        final org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto details =
                new org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto();
        details.setRescheduleReasonComment("CRF-0004");
        BulkRescheduleLoanWorker.stampBulkExecutionMarker(details, 42L);
        assertThat(details.getRescheduleReasonComment()).isEqualTo("CRF-0004 bulkExecutionId=42");
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"officeId\":3}" })
    void executeRejectsAbsentOrConflictingPersistedOffice(final String filtersJson) {
        queuedExecutionResult(filtersJson);

        assertThatThrownBy(() -> worker.executeLoan(7L, 55L, new ReschedulingDetailsDto()))
                .hasMessageContaining("same office as the execution");
        verifyNoInteractions(loanRepository, validationService, rescheduleEngine);
    }

    @Test
    void executeSkipsLoanOutsideResolvedOfficeScope() {
        final BulkRescheduleResult result = queuedExecutionResult("{\"officeId\":2}");
        final Loan loan = lockLoan();
        when(validationService.resolveOfficeIds(result.getExecution().getUser(), 2L)).thenReturn(List.of(2L));
        when(validationService.isLoanInOfficeScope(loan, List.of(2L))).thenReturn(false);

        worker.executeLoan(7L, 55L, new ReschedulingDetailsDto());

        assertSkipped(result, "Loan is outside the selected bulk reschedule office scope");
        verify(validationService, never()).findAlreadyAtTargetSkipReason(any(), any(), any());
    }

    @Test
    void executeSkipsCustomScheduleBeforeCheckingForFilterMismatch() {
        final BulkRescheduleResult result = queuedExecutionResult("{\"officeId\":2}");
        final Loan loan = scopedExecutionLoan(result);
        when(validationService.findCustomScheduleSkipReason(eq(loan), any(), any())).thenReturn(Optional.of("Custom schedule"));

        worker.executeLoan(7L, 55L, new ReschedulingDetailsDto());

        assertSkipped(result, "Custom schedule");
        verify(validationService, never()).findMatchingMismatchReason(any(), any());
    }

    @Test
    void executeSkipsLoanThatNoLongerMatchesPersistedFilters() {
        final BulkRescheduleResult result = queuedExecutionResult("{\"officeId\":2,\"currentInterestRate\":10}");
        final Loan loan = scopedExecutionLoan(result);
        when(validationService.findMatchingMismatchReason(eq(loan), argThat(filters -> BigDecimal.TEN
                .compareTo(filters.getCurrentInterestRate()) == 0))).thenReturn(Optional.of("Current rate does not match"));

        worker.executeLoan(7L, 55L, new ReschedulingDetailsDto());

        assertSkipped(result, "Current rate does not match");
    }

    @Test
    void executeRecoversAlreadyTargetLoanBeforeCustomAndMismatchChecks() {
        final BulkRescheduleResult result = queuedExecutionResult("{\"officeId\":2,\"currentInterestRate\":10}");
        final Loan loan = scopedExecutionLoan(result);
        final ReschedulingDetailsDto details = new ReschedulingDetailsDto();
        details.setNewInterestRate(new BigDecimal("12"));
        result.setOriginalInterestRate(new BigDecimal("10"));
        result.setRescheduleRequestId(77L);
        when(loan.getId()).thenReturn(1L);
        when(loanRepository.findById(1L)).thenReturn(Optional.of(loan));
        when(validationService.findAlreadyAtTargetSkipReason(loan, new BigDecimal("12"), null)).thenReturn(Optional.of("Already at target"));
        when(validationService.looksLikeCompletedRateChange(new BigDecimal("10"), loan)).thenReturn(true);

        worker.executeLoan(7L, 55L, details);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SUCCEEDED);
        verify(validationService).findCustomScheduleSkipReason(eq(loan), any(), any());
        verify(validationService, never()).findMatchingMismatchReason(any(), any());
        verifyNoInteractions(rescheduleEngine);
    }

    private BulkRescheduleResult queuedExecutionResult(final String filtersJson) {
        final BulkRescheduleExecution execution = executionStartedAt(7L, null);
        execution.setOfficeId(2L);
        execution.setFiltersJson(filtersJson);
        execution.setUser(mock(AppUser.class));
        final BulkRescheduleResult result = resultWithId(55L);
        result.setExecution(execution);
        result.setStatus(BulkRescheduleResultStatus.PREVIEW_MATCHED);
        result.setLoanId(1L);
        when(executionRepository.findById(7L)).thenReturn(Optional.of(execution));
        when(entityManager.find(BulkRescheduleResult.class, 55L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(result);
        return result;
    }

    private Loan scopedExecutionLoan(final BulkRescheduleResult result) {
        final Loan loan = lockLoan();
        when(validationService.resolveOfficeIds(result.getExecution().getUser(), 2L)).thenReturn(List.of(2L));
        when(validationService.isLoanInOfficeScope(loan, List.of(2L))).thenReturn(true);
        return loan;
    }

    private void assertSkipped(final BulkRescheduleResult result, final String reason) {
        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(result.getExcludeReason()).isEqualTo(reason);
        verify(resultRepository).save(result);
        verifyNoInteractions(rescheduleEngine);
    }

    @Test
    void rollbackRestoresOwnedApprovedRequestAndRecordsSuccess() {
        final BulkRescheduleResult result = claimedRollbackResult();
        final Loan loan = lockLoan();
        final LoanRescheduleRequest request = lockRollbackRequest(loan, "Bulk loan reschedule");
        when(request.getStatusEnum()).thenReturn(LoanStatus.APPROVED.getValue());
        when(loan.getId()).thenReturn(1L);
        when(request.getId()).thenReturn(77L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(1L, LoanStatus.APPROVED.getValue()))
                .thenReturn(List.of(request));
        result.setOriginalInterestRate(new BigDecimal("10"));
        result.setNewInterestRate(new BigDecimal("12.00"));
        when(snapshotService.currentNominalInterestRate(loan)).thenReturn(new BigDecimal("12"));

        worker.rollbackLoan(7L, 55L, "worker", " Restore original ");

        verify(rescheduleEngine).undoApprovedReschedule(77L, null, new BigDecimal("10"));
        verify(noteService).addRollbackNoteToLoan(loan, result.getExecution(), 55L, " Restore original ");
        verify(resultRepository).save(result);
        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.ROLLED_BACK);
        assertThat(result.getErrorMessage()).isEqualTo("ROLLBACK_REASON: Restore original");
    }

    @Test
    void rollbackIgnoresStaleWorkerAndItsFailure() {
        final BulkRescheduleResult result = claimedRollbackResult();

        worker.rollbackLoan(7L, 55L, "stale-worker", "Restore original");
        worker.markRollbackFailed(7L, 55L, "stale-worker", "QA rollback", new IllegalStateException("Previous worker failed"));

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SUCCEEDED);
        verifyNoInteractions(rescheduleEngine, loanRepository, resultRepository);
    }

    @Test
    void rollbackIgnoresResultThatWasNeverSuccessfullyChanged() {
        final BulkRescheduleResult result = resultWithId(55L);
        result.setStatus(BulkRescheduleResultStatus.SKIPPED);
        when(entityManager.find(BulkRescheduleResult.class, 55L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(result);

        worker.rollbackLoan(7L, 55L, "worker", "Restore original");

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        verifyNoInteractions(rescheduleEngine, loanRepository, resultRepository);
    }

    @Test
    void rollbackRejectsRequestWithMarkerForAnotherExecution() {
        claimedRollbackResult();
        final Loan loan = lockLoan();
        when(loan.getId()).thenReturn(1L);
        lockRollbackRequest(loan, "bulkExecutionId=70");

        assertThatThrownBy(() -> worker.rollbackLoan(7L, 55L, "worker", "Restore original"))
                .hasMessageContaining("not owned by this bulk result");
        verifyNoInteractions(rescheduleEngine);
    }

    @Test
    void rollbackRejectsRequestForDifferentLoan() {
        claimedRollbackResult();
        lockLoan();
        final Loan otherLoan = mock(Loan.class);
        when(otherLoan.getId()).thenReturn(2L);
        lockRollbackRequest(otherLoan, null);

        assertThatThrownBy(() -> worker.rollbackLoan(7L, 55L, "worker", "Restore original"))
                .hasMessageContaining("not owned by this bulk result");
        verifyNoInteractions(rescheduleEngine);
    }

    @Test
    void rollbackRejectsRequestSupersededByAnotherApproval() {
        final BulkRescheduleResult result = claimedRollbackResult();
        final Loan loan = lockLoan();
        when(loan.getId()).thenReturn(1L);
        final LoanRescheduleRequest request = lockRollbackRequest(loan, "bulkExecutionId=7");
        when(request.getStatusEnum()).thenReturn(LoanStatus.APPROVED.getValue());
        when(request.getId()).thenReturn(77L);
        final LoanRescheduleRequest newer = mock(LoanRescheduleRequest.class);
        when(newer.getId()).thenReturn(78L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(1L, LoanStatus.APPROVED.getValue()))
                .thenReturn(List.of(request, newer));

        final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> worker.rollbackLoan(7L, 55L, "worker", "Restore original"));
        assertThat(failure).hasMessageContaining("newer approved reschedule request");
        worker.markRollbackFailed(7L, 55L, "worker", "QA rollback", failure);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.ROLLBACK_FAILED);
        assertThat(result.getErrorMessage()).contains("newer approved reschedule request");
        verifyNoInteractions(rescheduleEngine);
    }

    @Test
    void rollbackRejectsRateDriftSinceSuccessfulChange() {
        final BulkRescheduleResult result = claimedRollbackResult();
        result.setNewInterestRate(new BigDecimal("12"));
        final Loan loan = lockLoan();
        when(loan.getId()).thenReturn(1L);
        final LoanRescheduleRequest request = lockRollbackRequest(loan, "bulkExecutionId=7");
        when(request.getStatusEnum()).thenReturn(LoanStatus.APPROVED.getValue());
        when(snapshotService.currentNominalInterestRate(loan)).thenReturn(new BigDecimal("15"));

        assertThatThrownBy(() -> worker.rollbackLoan(7L, 55L, "worker", "Restore original"))
                .hasMessageContaining("interest rate has changed");
        verifyNoInteractions(rescheduleEngine);
    }

    private BulkRescheduleResult claimedRollbackResult() {
        final BulkRescheduleExecution execution = executionStartedAt(7L, null);
        execution.setStatus(BulkRescheduleExecutionStatus.ROLLING_BACK);
        execution.setWorkerToken("worker");
        final BulkRescheduleResult result = resultWithId(55L);
        result.setExecution(execution);
        result.setLoanId(1L);
        result.setStatus(BulkRescheduleResultStatus.SUCCEEDED);
        result.setRescheduleRequestId(77L);
        result.setOriginalRescheduleRequestId(77L);
        when(entityManager.find(BulkRescheduleResult.class, 55L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(result);
        when(entityManager.find(BulkRescheduleExecution.class, 7L, LockModeType.PESSIMISTIC_READ)).thenReturn(execution);
        return result;
    }

    private Loan lockLoan() {
        final Loan loan = mock(Loan.class);
        when(loanRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(loan));
        return loan;
    }

    private LoanRescheduleRequest lockRollbackRequest(final Loan loan, final String comment) {
        final LoanRescheduleRequest request = mock(LoanRescheduleRequest.class);
        when(request.getLoan()).thenReturn(loan);
        if (comment != null) {
            when(request.getRescheduleReasonComment()).thenReturn(comment);
        }
        when(loanRescheduleRequestRepository.findRequestForUpdate(77L)).thenReturn(Optional.of(request));
        return request;
    }

    private static BulkRescheduleResult resultWithId(final Long id) {
        final BulkRescheduleResult result = new BulkRescheduleResult();
        ReflectionTestUtils.setField(result, "id", id);
        return result;
    }

    private static BulkRescheduleExecution executionStartedAt(final Long id, final LocalDateTime startedAt) {
        final BulkRescheduleExecution execution = new BulkRescheduleExecution();
        ReflectionTestUtils.setField(execution, "id", id);
        execution.setExecutionStartedAt(startedAt);
        return execution;
    }

    private static LoanRescheduleRequest approvedRequest(final Long id, final BigDecimal rate, final LocalDate submittedOn,
            final Long executionId) {
        final LoanRescheduleRequest request = mock(LoanRescheduleRequest.class);
        when(request.getId()).thenReturn(id);
        lenient().when(request.getSubmittedOnDate()).thenReturn(submittedOn);
        lenient().when(request.getApprovedOnDate()).thenReturn(null);
        lenient().when(request.getRescheduleReasonComment())
                .thenReturn(BulkRescheduleLoanWorker.BULK_EXECUTION_MARKER_PREFIX + executionId);

        final LoanTermVariations variation = mock(LoanTermVariations.class);
        when(variation.getTermType()).thenReturn(LoanTermVariationType.INTEREST_RATE_FROM_INSTALLMENT);
        when(variation.getTermValue()).thenReturn(rate);

        final LoanRescheduleRequestToTermVariationMapping mapping = mock(LoanRescheduleRequestToTermVariationMapping.class);
        when(mapping.getLoanTermVariations()).thenReturn(variation);
        when(request.getLoanRescheduleRequestToTermVariationMappings()).thenReturn(Set.of(mapping));
        return request;
    }
}
