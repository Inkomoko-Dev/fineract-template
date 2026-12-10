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

import com.google.gson.Gson;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.persistence.EntityManager;
import javax.persistence.LockModeType;
import javax.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.GoogleGsonSerializerHelper;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.BulkRescheduleFilterDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution.BulkRescheduleExecutionStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.RescheduleFromDateStrategy;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleExecutionRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRescheduleRequestToTermVariationMapping;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariations;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Dedicated Spring proxy for the atomic unit of one bulk loan operation. */
@Service
@RequiredArgsConstructor
public class BulkRescheduleLoanWorker {

    private static final Logger LOG = LoggerFactory.getLogger(BulkRescheduleLoanWorker.class);

    static final String BULK_EXECUTION_MARKER_PREFIX = "bulkExecutionId=";
    static final String ROLLBACK_REASON_PREFIX = "ROLLBACK_REASON: ";
    private static final Pattern BULK_EXECUTION_MARKER = Pattern.compile("(?<!\\w)" + BULK_EXECUTION_MARKER_PREFIX + "(\\d+)(?!\\w)");

    private final Gson gson = GoogleGsonSerializerHelper.createGsonBuilder().create();

    private final BulkRescheduleExecutionRepository executionRepository;
    private final BulkRescheduleResultRepository resultRepository;
    private final LoanRepository loanRepository;
    private final BulkLoanRescheduleEngine rescheduleEngine;
    private final BulkRescheduleValidationService validationService;
    private final BulkRescheduleNoteService noteService;
    private final BulkRescheduleLoanSnapshotService snapshotService;
    private final LoanRescheduleRequestRepository loanRescheduleRequestRepository;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void executeLoan(final Long executionId, final Long resultId, final ReschedulingDetailsDto details) {
        final BulkRescheduleExecution execution = executionRepository.findById(executionId).orElseThrow();
        final BulkRescheduleResult result = entityManager.find(BulkRescheduleResult.class, resultId, LockModeType.PESSIMISTIC_WRITE);
        if (result == null || result.getStatus() != BulkRescheduleResultStatus.PREVIEW_MATCHED) {
            return;
        }
        if (!executionId.equals(result.getExecution().getId())) {
            throw new IllegalArgumentException("Loan result does not belong to this bulk execution");
        }
        final BulkRescheduleFilterDto filters = gson.fromJson(execution.getFiltersJson(), BulkRescheduleFilterDto.class);
        if (filters == null || filters.getOfficeId() == null || !filters.getOfficeId().equals(execution.getOfficeId())) {
            throw new IllegalArgumentException("Bulk reschedule filters must specify the same office as the execution");
        }
        final List<Long> officeIds = validationService.resolveOfficeIds(execution.getUser(), execution.getOfficeId());
        final Loan loan = loanRepository.findByIdForUpdate(result.getLoanId()).orElseThrow();
        if (!validationService.isLoanInOfficeScope(loan, officeIds)) {
            markSkipped(result, "Loan is outside the selected bulk reschedule office scope");
            return;
        }
        final ReschedulingDetailsDto loanDetails = gson.fromJson(gson.toJson(details), ReschedulingDetailsDto.class);
        final Optional<String> scheduleSkipReason = validationService.findCustomScheduleSkipReason(loan, loanDetails, filters);
        if (scheduleSkipReason.isPresent()) {
            markSkipped(result, scheduleSkipReason.get());
            return;
        }
        final InterestMethod interestMethod = LoanBulkRescheduleSpecification.parseInterestMethod(filters.getInterestMethod());
        final Optional<String> alreadyAtTarget = validationService.findAlreadyAtTargetSkipReason(loan, loanDetails.getNewInterestRate(),
                interestMethod);
        if (alreadyAtTarget.isPresent()) {
            if (validationService.looksLikeCompletedRateChange(result.getOriginalInterestRate(), loan)) {
                recoverSucceededAfterCrash(result, loan, execution, loanDetails.getNewInterestRate());
                return;
            }
            markSkipped(result, alreadyAtTarget.get());
            return;
        }
        if (result.getRescheduleRequestId() != null) {
            markSkipped(result, "Already processed in this execution");
            return;
        }
        final Optional<String> skipReason = validationService.findMatchingMismatchReason(loan, filters);
        if (skipReason.isPresent()) {
            markSkipped(result, skipReason.get());
            return;
        }
        loanDetails.setRescheduleFromDate(resolveRescheduleFromDate(loan, filters.getRescheduleFromDateStrategy()));
        if (loanDetails.getRescheduleFromDate() == null) {
            throw new IllegalArgumentException("Loan has no repayment installment available for the selected strategy");
        }
        final List<String> errors = validationService.validateLoanEligibilityForReschedule(loan);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        validationService.validateRescheduleParameters(loanDetails, loan);
        stampBulkExecutionMarker(loanDetails, executionId);
        final Long requestId = rescheduleEngine.performReschedule(loan, loanDetails);
        rescheduleEngine.approveReschedule(requestId,
                BulkRescheduleValidationService.shouldPreserveApprovedDueDates(loan, loanDetails));
        // Persist request id before note/snapshot so crash recovery can attribute this execution's request.
        result.setRescheduleRequestId(requestId);
        result.setOriginalRescheduleRequestId(requestId);
        resultRepository.save(result);
        noteService.addRescheduleNoteToLoan(loan, execution);
        result.recordExecution();
        markSucceeded(result, loan, requestId);
    }

    private void markSkipped(final BulkRescheduleResult result, final String reason) {
        result.setStatus(BulkRescheduleResultStatus.SKIPPED);
        result.setExcludeReason(reason);
        result.setErrorMessage(null);
        resultRepository.save(result);
    }

    private void recoverSucceededAfterCrash(final BulkRescheduleResult result, final Loan loan,
            final BulkRescheduleExecution execution, final BigDecimal targetInterestRate) {
        final CrashRecoveryResolution resolution = resolveCrashRecoveryRequestId(loan.getId(), result, execution, targetInterestRate);
        if (resolution.status == BulkRescheduleResultStatus.SUCCEEDED && resolution.requestId != null) {
            noteService.addRescheduleNoteToLoan(loan, execution);
            markSucceeded(result, loan, resolution.requestId);
            return;
        }
        result.setRescheduleRequestId(null);
        result.setOriginalRescheduleRequestId(null);
        result.setStatus(resolution.status);
        if (resolution.status == BulkRescheduleResultStatus.SKIPPED) {
            result.setExcludeReason(resolution.reason);
            result.setErrorMessage(null);
        } else {
            result.setExcludeReason(null);
            result.setErrorMessage(resolution.reason);
        }
        resultRepository.save(result);
        LOG.warn("Crash recovery for loan {} result {}: {}", loan.getId(), result.getId(), resolution.reason);
    }

    /**
     * Returns a request only when exactly one approved target-rate candidate is attributable to this execution.
     */
    CrashRecoveryResolution resolveCrashRecoveryRequestId(final Long loanId, final BulkRescheduleResult result,
            final BulkRescheduleExecution execution, final BigDecimal targetInterestRate) {
        // Early-persisted id is written only after approve succeeds — safe to trust for crash recovery.
        if (result != null && result.getRescheduleRequestId() != null) {
            return CrashRecoveryResolution.succeeded(result.getRescheduleRequestId());
        }
        // Journal/approve failure leaves no request id: never invent SUCCEEDED from rate-only heuristics.
        if (targetInterestRate == null) {
            return CrashRecoveryResolution.failed("Crash recovery failed: target interest rate is missing");
        }
        final List<LoanRescheduleRequest> approved = loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(loanId,
                LoanStatus.APPROVED.getValue());
        if (approved == null || approved.isEmpty()) {
            return CrashRecoveryResolution.skipped(
                    "Already at target rate with no attributable approved reschedule request for this execution");
        }

        final LocalDate notBefore = resolveAttributionFloorDate(execution);
        final List<LoanRescheduleRequest> candidates = new ArrayList<>();
        for (final LoanRescheduleRequest request : approved) {
            if (request == null || request.getId() == null) {
                continue;
            }
            if (!matchesTargetInterestRate(request, targetInterestRate)) {
                continue;
            }
            if (!matchesBulkExecutionMarker(request, execution)) {
                continue;
            }
            if (!isUnclaimedOrOwnedByResult(request.getId(), result)) {
                continue;
            }
            if (notBefore != null && !isOnOrAfterAttributionFloor(request, notBefore)) {
                continue;
            }
            candidates.add(request);
        }

        if (candidates.isEmpty()) {
            return CrashRecoveryResolution.skipped(
                    "Already at target rate with no attributable approved reschedule request for this execution");
        }
        if (candidates.size() > 1) {
            return CrashRecoveryResolution.failed(
                    "Crash recovery failed: multiple approved target-rate reschedule requests could not be attributed to this execution");
        }
        return CrashRecoveryResolution.succeeded(candidates.get(0).getId());
    }

    private LocalDate resolveAttributionFloorDate(final BulkRescheduleExecution execution) {
        if (execution == null) {
            return null;
        }
        final LocalDateTime started = execution.getExecutionStartedAt() != null ? execution.getExecutionStartedAt()
                : execution.getApprovedAt();
        return started == null ? null : started.toLocalDate();
    }

    private boolean isOnOrAfterAttributionFloor(final LoanRescheduleRequest request, final LocalDate notBefore) {
        final LocalDate approvedOn = request.getApprovedOnDate();
        if (approvedOn != null) {
            return !approvedOn.isBefore(notBefore);
        }
        final LocalDate submittedOn = request.getSubmittedOnDate();
        return submittedOn == null || !submittedOn.isBefore(notBefore);
    }

    private boolean isUnclaimedOrOwnedByResult(final Long requestId, final BulkRescheduleResult result) {
        final Optional<BulkRescheduleResult> claimed = resultRepository.findByRescheduleRequestId(requestId);
        if (claimed.isEmpty()) {
            return true;
        }
        final BulkRescheduleResult owner = claimed.get();
        return result != null && result.getId() != null && result.getId().equals(owner.getId());
    }

    static boolean matchesTargetInterestRate(final LoanRescheduleRequest request, final BigDecimal targetInterestRate) {
        if (request == null || targetInterestRate == null) {
            return false;
        }
        final Set<LoanRescheduleRequestToTermVariationMapping> mappings = request.getLoanRescheduleRequestToTermVariationMappings();
        if (mappings == null || mappings.isEmpty()) {
            return false;
        }
        for (final LoanRescheduleRequestToTermVariationMapping mapping : mappings) {
            if (mapping == null) {
                continue;
            }
            final LoanTermVariations variation = mapping.getLoanTermVariations();
            if (variation == null || variation.getTermType() == null || !variation.getTermType().isInterestRateFromInstallment()) {
                continue;
            }
            final BigDecimal value = variation.getTermValue();
            if (value != null && value.compareTo(targetInterestRate) == 0) {
                return true;
            }
        }
        return false;
    }

    static void stampBulkExecutionMarker(final ReschedulingDetailsDto details, final Long executionId) {
        if (details == null || executionId == null) {
            return;
        }
        final String marker = BULK_EXECUTION_MARKER_PREFIX + executionId;
        final String existing = details.getRescheduleReasonComment();
        if (existing == null || existing.isBlank()) {
            details.setRescheduleReasonComment(marker);
            return;
        }
        if (!hasBulkExecutionMarker(existing, executionId, false)) {
            details.setRescheduleReasonComment(existing.trim() + " " + marker);
        }
    }

    static boolean matchesBulkExecutionMarker(final LoanRescheduleRequest request, final BulkRescheduleExecution execution) {
        if (request == null || execution == null || execution.getId() == null) {
            return false;
        }
        return hasBulkExecutionMarker(request.getRescheduleReasonComment(), execution.getId(), false);
    }

    private static boolean hasBulkExecutionMarker(final String comment, final Long executionId, final boolean allowUnmarked) {
        if (comment == null) {
            return allowUnmarked;
        }
        final Matcher markers = BULK_EXECUTION_MARKER.matcher(comment);
        boolean marked = false;
        while (markers.find()) {
            if (!executionId.toString().equals(markers.group(1))) {
                return false;
            }
            marked = true;
        }
        return marked || allowUnmarked;
    }

    private void markSucceeded(final BulkRescheduleResult result, final Loan loan, final Long requestId) {
        final Loan refreshed = loanRepository.findById(loan.getId()).orElse(loan);
        try {
            entityManager.refresh(refreshed);
        } catch (RuntimeException ignored) {
            // Refresh is best-effort when the entity is not managed in this persistence context.
        }
        snapshotService.applyPostSuccessSnapshot(result, refreshed);
        if (requestId != null) {
            result.setRescheduleRequestId(requestId);
            result.setOriginalRescheduleRequestId(requestId);
        }
        result.setStatus(BulkRescheduleResultStatus.SUCCEEDED);
        result.setExcludeReason(null);
        result.setErrorMessage(null);
        resultRepository.save(result);
    }

    private java.time.LocalDate resolveRescheduleFromDate(final Loan loan, final RescheduleFromDateStrategy strategy) {
        final List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        if (installments == null || installments.isEmpty()) {
            return null;
        }
        if (strategy == RescheduleFromDateStrategy.NEXT_UNPAID) {
            return installments.stream().filter(installment -> !installment.isObligationsMet())
                    .map(LoanRepaymentScheduleInstallment::getDueDate).findFirst().orElse(null);
        }
        return installments.get(0).getDueDate();
    }

    /** Restores the archived schedule for the approved reschedule request, then marks the result rolled back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rollbackLoan(final Long executionId, final Long resultId, final String workerToken, final String rollbackReason) {
        final BulkRescheduleResult result = findClaimedRollbackResult(executionId, resultId, workerToken);
        if (result == null) {
            return;
        }
        final Loan loan = loanRepository.findByIdForUpdate(result.getLoanId())
                .orElseThrow(() -> new IllegalArgumentException("Loan no longer exists"));
        final LoanRescheduleRequest request = requireOwnedRollbackRequest(executionId, result);
        validateCurrentReschedule(loan, request, result);
        rescheduleEngine.undoApprovedReschedule(request.getId(), null, result.getOriginalInterestRate());
        noteService.addRollbackNoteToLoan(loan, result.getExecution(), resultId, rollbackReason);
        result.setStatus(BulkRescheduleResultStatus.ROLLED_BACK);
        result.recordRollback(rollbackReason);
        final String reason = rollbackReason == null || rollbackReason.isBlank() ? "-" : rollbackReason.trim();
        result.setErrorMessage(ROLLBACK_REASON_PREFIX + reason);
        resultRepository.save(result);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markRollbackFailed(final Long executionId, final Long resultId, final String workerToken, final String rollbackReason,
            final Exception cause) {
        final BulkRescheduleResult result = findClaimedRollbackResult(executionId, resultId, workerToken);
        if (result != null) {
            result.setStatus(BulkRescheduleResultStatus.ROLLBACK_FAILED);
            result.recordRollback(rollbackReason);
            result.setErrorMessage("Rollback failed: " + cause.getMessage());
            resultRepository.save(result);
        }
    }

    private BulkRescheduleResult findClaimedRollbackResult(final Long executionId, final Long resultId, final String workerToken) {
        final BulkRescheduleResult result = entityManager.find(BulkRescheduleResult.class, resultId, LockModeType.PESSIMISTIC_WRITE);
        if (workerToken == null || result == null || result.getStatus() != BulkRescheduleResultStatus.SUCCEEDED
                || !executionId.equals(result.getExecution().getId())) {
            return null;
        }
        final BulkRescheduleExecution execution = entityManager.find(BulkRescheduleExecution.class, executionId,
                LockModeType.PESSIMISTIC_READ);
        return execution != null && execution.getStatus() == BulkRescheduleExecutionStatus.ROLLING_BACK
                && workerToken.equals(execution.getWorkerToken()) ? result : null;
    }

    private LoanRescheduleRequest requireOwnedRollbackRequest(final Long executionId, final BulkRescheduleResult result) {
        final Long linkedRequestId = result.getRescheduleRequestId();
        final Long originalRequestId = result.getOriginalRescheduleRequestId();
        final Long requestId = linkedRequestId == null ? originalRequestId : linkedRequestId;
        if (requestId == null) {
            throw new IllegalArgumentException("Loan has no reschedule request to reverse");
        }
        if (originalRequestId != null && !requestId.equals(originalRequestId)) {
            throw new IllegalArgumentException("Rollback result has conflicting reschedule request IDs");
        }
        final LoanRescheduleRequest request = loanRescheduleRequestRepository.findRequestForUpdate(requestId)
                .orElseThrow(() -> new IllegalArgumentException("Reschedule request no longer exists"));
        if (!result.getLoanId().equals(request.getLoan().getId()) || !isUnclaimedOrOwnedByResult(requestId, result)
                || !hasBulkExecutionMarker(request.getRescheduleReasonComment(), executionId, linkedRequestId != null)) {
            throw new IllegalArgumentException("Reschedule request is not owned by this bulk result");
        }
        return request;
    }

    private void validateCurrentReschedule(final Loan loan, final LoanRescheduleRequest request, final BulkRescheduleResult result) {
        if (!LoanStatus.APPROVED.getValue().equals(request.getStatusEnum())) {
            throw new IllegalArgumentException("Reschedule request is no longer approved");
        }
        final List<LoanRescheduleRequest> approved = loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(loan.getId(),
                LoanStatus.APPROVED.getValue());
        if (approved.stream().anyMatch(other -> isLaterApproval(other, request))) {
            throw new IllegalArgumentException("Loan has a newer approved reschedule request");
        }
        final BigDecimal newRate = result.getNewInterestRate();
        final BigDecimal currentRate = snapshotService.currentNominalInterestRate(loan);
        if (newRate != null && (currentRate == null || newRate.compareTo(currentRate) != 0)) {
            throw new IllegalArgumentException("Loan interest rate has changed since the bulk reschedule");
        }
    }

    private static boolean isLaterApproval(final LoanRescheduleRequest other, final LoanRescheduleRequest request) {
        final LocalDate otherDate = other.getApprovedOnDate();
        final LocalDate requestDate = request.getApprovedOnDate();
        return other.getId() > request.getId() || (otherDate != null && requestDate != null && otherDate.isAfter(requestDate));
    }

    static final class CrashRecoveryResolution {
        private final BulkRescheduleResultStatus status;
        private final Long requestId;
        private final String reason;

        private CrashRecoveryResolution(final BulkRescheduleResultStatus status, final Long requestId, final String reason) {
            this.status = status;
            this.requestId = requestId;
            this.reason = reason;
        }

        static CrashRecoveryResolution succeeded(final Long requestId) {
            return new CrashRecoveryResolution(BulkRescheduleResultStatus.SUCCEEDED, requestId, null);
        }

        static CrashRecoveryResolution failed(final String reason) {
            return new CrashRecoveryResolution(BulkRescheduleResultStatus.FAILED, null, reason);
        }

        static CrashRecoveryResolution skipped(final String reason) {
            return new CrashRecoveryResolution(BulkRescheduleResultStatus.SKIPPED, null, reason);
        }

        BulkRescheduleResultStatus getStatus() {
            return status;
        }

        Long getRequestId() {
            return requestId;
        }

        String getReason() {
            return reason;
        }
    }
}
