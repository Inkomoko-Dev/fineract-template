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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.BulkRescheduleFilterDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariationType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariations;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/** Pre-reschedule checks so ineligible loans fail with a review reason instead of being auto-processed. */
@Slf4j
@Service
@RequiredArgsConstructor
public class BulkRescheduleValidationService {

    public static final String SKIP_ALREADY_AT_TARGET_RATE = "Loan already at target interest rate";

    public static final String SKIP_CUSTOM_SCHEDULE = "Loan has an active schedule override and requires manual review";
    public static final String SKIP_INTEREST_METHOD_MISMATCH = "Loan interest method does not match the selected interest method";
    public static final String SKIP_CURRENT_RATE_MISMATCH = "Loan current interest rate does not match the selected current interest rate";
    private static final BigDecimal MAX_NEW_INTEREST_RATE = BigDecimal.valueOf(100);

    private final LoanRescheduleRequestRepository loanRescheduleRequestRepository;
    private final OfficeHierarchyService officeHierarchyService;

    public List<Long> resolveOfficeIds(final AppUser user, final Long selectedOfficeId) {
        if (selectedOfficeId == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.bulk.reschedule.office.required",
                    "Select an entity or branch for bulk rescheduling");
        }
        final List<Long> accessibleOfficeIds = officeHierarchyService.getUserAccessibleOffices(user);
        if (!accessibleOfficeIds.contains(selectedOfficeId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.bulk.reschedule.office.access.denied",
                    "User does not have access to office: " + selectedOfficeId);
        }
        final Office userOffice = user.getOffice();
        if (selectedOfficeId.equals(userOffice.getId())) {
            if (userOffice.getParent() == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.bulk.reschedule.head.office.not.allowed",
                        "Select an entity or branch below the head office for bulk rescheduling");
            }
            return accessibleOfficeIds;
        }
        return officeHierarchyService.getOfficeAndChildBranches(selectedOfficeId).stream().filter(accessibleOfficeIds::contains).toList();
    }

    public boolean isLoanInOfficeScope(final Loan loan, final List<Long> officeIds) {
        final Office loanOffice = loan.getOffice();
        return loanOffice != null && officeIds.contains(loanOffice.getId());
    }

    public Optional<String> findCustomScheduleSkipReason(final Loan loan, final ReschedulingDetailsDto details,
            final BulkRescheduleFilterDto filters) {
        final List<Long> reviewedLoanIds = filters == null ? null : filters.getReviewedDueDateOverrideLoanIds();
        final boolean reviewedRateOnly = reviewedLoanIds != null && reviewedLoanIds.contains(loan.getId()) && isRateOnly(details);
        final Set<LoanTermVariations> variations = loan.getActiveLoanTermVariations();
        if (variations != null && variations.stream().map(LoanTermVariations::getTermType)
                .anyMatch(type -> type != LoanTermVariationType.INVALID && type != LoanTermVariationType.INTEREST_RATE_FROM_INSTALLMENT
                        && !(type == LoanTermVariationType.DUE_DATE && reviewedRateOnly))) {
            return Optional.of(SKIP_CUSTOM_SCHEDULE);
        }
        return Optional.empty();
    }

    static boolean shouldPreserveApprovedDueDates(final Loan loan, final ReschedulingDetailsDto details) {
        final Set<LoanTermVariations> variations = loan.getActiveLoanTermVariations();
        return isRateOnly(details) && variations != null
                && variations.stream().anyMatch(variation -> variation.getTermType() == LoanTermVariationType.DUE_DATE);
    }

    private static boolean isRateOnly(final ReschedulingDetailsDto details) {
        return details != null && details.getNewInterestRate() != null && details.getAdjustedDueDate() == null
                && details.getRepaymentEvery() == null && details.getRepaymentFrequencyType() == null
                && details.getEmi() == null && details.getNewPrincipalDueFixedAmount() == null && details.getEndDate() == null
                && details.getCarryForwardChargeId() == null && details.getCarryForwardChargeDueDate() == null
                && isZeroOrAbsent(details.getExtraTerms()) && isZeroOrAbsent(details.getExtraDays())
                && isZeroOrAbsent(details.getExceptionDays()) && isZeroOrAbsent(details.getGraceOnPrincipal())
                && isZeroOrAbsent(details.getGraceOnInterest());
    }

    private static boolean isZeroOrAbsent(final Integer value) {
        return value == null || value == 0;
    }

    public Optional<String> findMatchingMismatchReason(final Loan loan, final BulkRescheduleFilterDto filters) {
        if (filters == null) {
            return Optional.empty();
        }
        final LoanProductRelatedDetail detail = loan.getLoanRepaymentScheduleDetail();
        final InterestMethod expectedMethod = LoanBulkRescheduleSpecification.parseInterestMethod(filters.getInterestMethod());
        final InterestMethod actualMethod = detail == null ? null : detail.getInterestMethod();
        final Optional<String> methodMismatch = findInterestMethodMismatchReason(expectedMethod, actualMethod);
        if (methodMismatch.isPresent()) {
            return methodMismatch;
        }
        final BigDecimal expectedRate = filters.getCurrentInterestRate();
        final BigDecimal actualRate = detail == null ? null : detail.getNominalInterestRatePerPeriod();
        if (expectedRate != null && (actualRate == null || expectedRate.compareTo(actualRate) != 0)) {
            return Optional.of(SKIP_CURRENT_RATE_MISMATCH);
        }
        return Optional.empty();
    }

    static Optional<String> findInterestMethodMismatchReason(final InterestMethod expectedMethod, final InterestMethod actualMethod) {
        return expectedMethod != null && expectedMethod != InterestMethod.INVALID && expectedMethod != actualMethod
                ? Optional.of(SKIP_INTEREST_METHOD_MISMATCH) : Optional.empty();
    }

    public void validateTargetInterestRate(final BigDecimal newInterestRate) {
        if (newInterestRate != null && newInterestRate.compareTo(MAX_NEW_INTEREST_RATE) > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.bulk.reschedule.new.interest.rate.maximum",
                    "New interest rate must be 100% or less");
        }
    }

    public List<String> validateLoanEligibilityForReschedule(final Loan loan) {
        final List<String> errors = new ArrayList<>();
        if (loan == null) {
            errors.add("Loan not found");
            return errors;
        }
        final LoanStatus loanStatus = LoanStatus.fromInt(loan.getLoanStatus());
        if (loanStatus != LoanStatus.ACTIVE) {
            errors.add("Loan must be in ACTIVE status. Current status: " + loanStatus);
        }
        if (loan.getClient() != null && !loan.getClient().isActive()) {
            errors.add("Client must be in ACTIVE status");
        }
        if (loan.isMultiDisburmentLoan()) {
            errors.add(
                    "Multi-tranche loans must be rescheduled individually. The new schedule covers only principal already disbursed, "
                            + "and disbursing another tranche afterwards rebuilds the schedule and can replace the reschedule.");
        }
        final var pending = loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(loan.getId(),
                LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue());
        if (pending != null && !pending.isEmpty()) {
            errors.add("Loan already has a pending reschedule request");
        }
        return errors;
    }

    /**
     * Idempotent skip when the loan's current nominal rate already equals the bulk target rate and the interest method
     * matches the filter (when a method filter is supplied).
     */
    public Optional<String> findAlreadyAtTargetSkipReason(final Loan loan, final BigDecimal newInterestRate,
            final InterestMethod interestMethod) {
        if (loan == null || newInterestRate == null) {
            return Optional.empty();
        }
        final LoanProductRelatedDetail detail = loan.getLoanRepaymentScheduleDetail();
        if (detail == null || detail.getNominalInterestRatePerPeriod() == null) {
            return Optional.empty();
        }
        if (detail.getNominalInterestRatePerPeriod().compareTo(newInterestRate) != 0) {
            return Optional.empty();
        }
        if (findInterestMethodMismatchReason(interestMethod, detail.getInterestMethod()).isPresent()) {
            return Optional.empty();
        }
        return Optional.of(SKIP_ALREADY_AT_TARGET_RATE);
    }

    /**
     * True when the preview snapshot rate differs from the loan's current rate — typically after approve committed but
     * the bulk result row was not persisted (crash/resume).
     */
    public boolean looksLikeCompletedRateChange(final BigDecimal originalInterestRate, final Loan loan) {
        if (originalInterestRate == null || loan == null) {
            return false;
        }
        final BigDecimal current = loan.getLoanRepaymentScheduleDetail() == null ? null
                : loan.getLoanRepaymentScheduleDetail().getNominalInterestRatePerPeriod();
        return current != null && originalInterestRate.compareTo(current) != 0;
    }

    public void validateRescheduleParameters(final ReschedulingDetailsDto details, final Loan loan) {
        if (details == null) {
            throw new IllegalArgumentException("Reschedule details cannot be null");
        }
        validateTargetInterestRate(details.getNewInterestRate());
        final LocalDate today = DateUtils.getLocalDateTimeOfSystem().toLocalDate();
        if (details.getExtraTerms() != null && details.getExtraTerms() < 0) {
            throw new IllegalArgumentException("Extra terms cannot be negative");
        }
        if (details.getExtraDays() != null && details.getExtraDays() < 0) {
            throw new IllegalArgumentException("Extra days cannot be negative");
        }
        if (details.getExceptionDays() != null && details.getExceptionDays() < 0) {
            throw new IllegalArgumentException("Exception days cannot be negative");
        }
        if (details.getAdjustedDueDate() != null && details.getAdjustedDueDate().isBefore(today)) {
            throw new IllegalArgumentException("Adjusted due date cannot be in the past");
        }
    }
}
