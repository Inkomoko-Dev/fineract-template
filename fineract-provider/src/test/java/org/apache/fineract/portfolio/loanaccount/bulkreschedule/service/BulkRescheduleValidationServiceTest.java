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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.BulkRescheduleFilterDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.ReschedulingDetailsDto;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariationType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariations;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BulkRescheduleValidationServiceTest {

    @Mock
    private LoanRescheduleRequestRepository loanRescheduleRequestRepository;

    @Mock
    private OfficeHierarchyService officeHierarchyService;

    @Mock
    private Loan loan;

    @Mock
    private Client client;

    @Mock
    private LoanProductRelatedDetail repaymentDetail;

    @InjectMocks
    private BulkRescheduleValidationService validationService;

    @Test
    void skipsWhenLoanAlreadyAtTargetRate() {
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(repaymentDetail);
        when(repaymentDetail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("10.000000"));
        when(repaymentDetail.getInterestMethod()).thenReturn(InterestMethod.FLAT);

        final Optional<String> skip = validationService.findAlreadyAtTargetSkipReason(loan, new BigDecimal("10"), InterestMethod.FLAT);

        assertThat(skip).contains(BulkRescheduleValidationService.SKIP_ALREADY_AT_TARGET_RATE);
    }

    @Test
    void doesNotSkipWhenRateDiffersFromTarget() {
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(repaymentDetail);
        when(repaymentDetail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("15"));

        final Optional<String> skip = validationService.findAlreadyAtTargetSkipReason(loan, new BigDecimal("10"), InterestMethod.FLAT);

        assertThat(skip).isEmpty();
    }

    @Test
    void doesNotSkipWhenInterestMethodDoesNotMatchFilter() {
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(repaymentDetail);
        when(repaymentDetail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("10"));
        when(repaymentDetail.getInterestMethod()).thenReturn(InterestMethod.DECLINING_BALANCE);

        final Optional<String> skip = validationService.findAlreadyAtTargetSkipReason(loan, new BigDecimal("10"), InterestMethod.FLAT);

        assertThat(skip).isEmpty();
    }

    @Test
    void allowsLoanEvenIfPriorBulkSucceeded() {
        when(loan.getLoanStatus()).thenReturn(LoanStatus.ACTIVE.getValue());
        when(loan.getClient()).thenReturn(client);
        when(client.isActive()).thenReturn(true);
        when(loan.getId()).thenReturn(42L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt())).thenReturn(Collections.emptyList());

        final List<String> errors = validationService.validateLoanEligibilityForReschedule(loan);

        assertThat(errors).isEmpty();
    }

    @Test
    void rejectsNonActiveLoan() {
        when(loan.getLoanStatus()).thenReturn(LoanStatus.CLOSED_WRITTEN_OFF.getValue());

        final List<String> errors = validationService.validateLoanEligibilityForReschedule(loan);

        assertThat(errors).anyMatch(message -> message.contains("ACTIVE"));
    }

    @Test
    void rejectsMultiTrancheLoan() {
        when(loan.getLoanStatus()).thenReturn(LoanStatus.ACTIVE.getValue());
        when(loan.getClient()).thenReturn(client);
        when(client.isActive()).thenReturn(true);
        when(loan.isMultiDisburmentLoan()).thenReturn(true);
        when(loan.getId()).thenReturn(7L);
        when(loanRescheduleRequestRepository.findByLoanIdAndStatusEnum(anyLong(), anyInt())).thenReturn(Collections.emptyList());

        final List<String> errors = validationService.validateLoanEligibilityForReschedule(loan);

        assertThat(errors).anyMatch(message -> message.contains("Multi-tranche"));
    }

    @Test
    void detectsCompletedRateChangeWhenOriginalDiffersFromCurrent() {
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(repaymentDetail);
        when(repaymentDetail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("10"));

        assertThat(validationService.looksLikeCompletedRateChange(new BigDecimal("15"), loan)).isTrue();
        assertThat(validationService.looksLikeCompletedRateChange(new BigDecimal("10"), loan)).isFalse();
    }

    @Test
    void rejectsMissingOffice() {
        assertThatThrownBy(() -> validationService.resolveOfficeIds(null, null))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("Select an entity or branch");
    }

    @Test
    void rejectsHeadOffice() {
        final AppUser user = mock(AppUser.class);
        final Office headOffice = mock(Office.class);
        when(user.getOffice()).thenReturn(headOffice);
        when(headOffice.getId()).thenReturn(1L);
        when(officeHierarchyService.getUserAccessibleOffices(user)).thenReturn(List.of(1L, 2L, 3L));

        assertThatThrownBy(() -> validationService.resolveOfficeIds(user, 1L))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("below the head office");
    }

    @Test
    void rejectsInaccessibleOffice() {
        final AppUser user = mock(AppUser.class);
        when(officeHierarchyService.getUserAccessibleOffices(user)).thenReturn(List.of(2L, 3L));

        assertThatThrownBy(() -> validationService.resolveOfficeIds(user, 4L))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("does not have access");
    }

    @Test
    void scopesLoansToTheSelectedOfficeAndItsDescendants() {
        final AppUser user = mock(AppUser.class);
        final Office headOffice = mock(Office.class);
        final Office loanOffice = mock(Office.class);
        when(user.getOffice()).thenReturn(headOffice);
        when(headOffice.getId()).thenReturn(1L);
        when(officeHierarchyService.getUserAccessibleOffices(user)).thenReturn(List.of(1L, 2L, 3L, 4L));
        when(officeHierarchyService.getOfficeAndChildBranches(2L)).thenReturn(List.of(2L, 3L));
        when(loan.getOffice()).thenReturn(loanOffice);
        when(loanOffice.getId()).thenReturn(3L, 4L);

        final List<Long> officeIds = validationService.resolveOfficeIds(user, 2L);

        assertThat(officeIds).containsExactly(2L, 3L);
        assertThat(validationService.isLoanInOfficeScope(loan, officeIds)).isTrue();
        assertThat(validationService.isLoanInOfficeScope(loan, officeIds)).isFalse();
    }

    @Test
    void allowsNonRootHomeOffice() {
        final AppUser user = mock(AppUser.class);
        final Office office = mock(Office.class);
        when(user.getOffice()).thenReturn(office);
        when(office.getId()).thenReturn(2L);
        when(office.getParent()).thenReturn(mock(Office.class));
        when(officeHierarchyService.getUserAccessibleOffices(user)).thenReturn(List.of(2L, 3L));

        assertThat(validationService.resolveOfficeIds(user, 2L)).containsExactly(2L, 3L);
    }

    @Test
    void rejectsTargetRateAboveOneHundred() {
        assertThatThrownBy(() -> validationService.validateTargetInterestRate(new BigDecimal("100.0001")))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("100%");
        validationService.validateTargetInterestRate(new BigDecimal("100.0000"));
    }

    @Test
    void reportsAnActiveDueDateOverrideForManualReview() {
        final LoanTermVariations dueDateOverride = mock(LoanTermVariations.class);
        when(dueDateOverride.getTermType()).thenReturn(LoanTermVariationType.DUE_DATE);
        when(loan.getActiveLoanTermVariations()).thenReturn(Set.of(dueDateOverride));

        assertThat(validationService.findCustomScheduleSkipReason(loan, new ReschedulingDetailsDto(), null)).contains(BulkRescheduleValidationService.SKIP_CUSTOM_SCHEDULE);
    }

    @Test
    void preservesDueDatesOnlyForRateChangesWithoutScheduleChanges() {
        final LoanTermVariations dueDateOverride = mock(LoanTermVariations.class);
        when(dueDateOverride.getTermType()).thenReturn(LoanTermVariationType.DUE_DATE);
        when(loan.getActiveLoanTermVariations()).thenReturn(Set.of(dueDateOverride));
        final ReschedulingDetailsDto details = new ReschedulingDetailsDto();
        details.setNewInterestRate(BigDecimal.TEN);

        when(loan.getId()).thenReturn(415781L);
        final BulkRescheduleFilterDto filters = new BulkRescheduleFilterDto();
        assertThat(validationService.findCustomScheduleSkipReason(loan, details, filters))
                .contains(BulkRescheduleValidationService.SKIP_CUSTOM_SCHEDULE);

        filters.setReviewedDueDateOverrideLoanIds(List.of(416866L));
        assertThat(validationService.findCustomScheduleSkipReason(loan, details, filters))
                .contains(BulkRescheduleValidationService.SKIP_CUSTOM_SCHEDULE);

        filters.setReviewedDueDateOverrideLoanIds(List.of(415781L));
        assertThat(validationService.findCustomScheduleSkipReason(loan, details, filters)).isEmpty();
        assertThat(BulkRescheduleValidationService.shouldPreserveApprovedDueDates(loan, details)).isTrue();

        details.setExtraTerms(1);
        assertThat(validationService.findCustomScheduleSkipReason(loan, details, filters))
                .contains(BulkRescheduleValidationService.SKIP_CUSTOM_SCHEDULE);
        assertThat(BulkRescheduleValidationService.shouldPreserveApprovedDueDates(loan, details)).isFalse();
    }

    @Test
    void keepsAnInstallmentCountOverrideInManualReviewEvenWhenTheLoanWasListed() {
        final LoanTermVariations addedInstallment = mock(LoanTermVariations.class);
        when(addedInstallment.getTermType()).thenReturn(LoanTermVariationType.INSERT_INSTALLMENT);
        when(loan.getActiveLoanTermVariations()).thenReturn(Set.of(addedInstallment));
        when(loan.getId()).thenReturn(415781L);
        final ReschedulingDetailsDto details = new ReschedulingDetailsDto();
        details.setNewInterestRate(BigDecimal.TEN);
        final BulkRescheduleFilterDto filters = new BulkRescheduleFilterDto();
        filters.setReviewedDueDateOverrideLoanIds(List.of(415781L));

        assertThat(validationService.findCustomScheduleSkipReason(loan, details, filters))
                .contains(BulkRescheduleValidationService.SKIP_CUSTOM_SCHEDULE);
    }

    @Test
    void treatsAnOrdinaryPreviousRateChangeAsEligible() {
        final LoanTermVariations priorRateChange = mock(LoanTermVariations.class);
        when(priorRateChange.getTermType()).thenReturn(LoanTermVariationType.INTEREST_RATE_FROM_INSTALLMENT);
        when(loan.getActiveLoanTermVariations()).thenReturn(Set.of(priorRateChange));

        assertThat(validationService.findCustomScheduleSkipReason(loan, new ReschedulingDetailsDto(), null)).isEmpty();
    }

    @Test
    void detectsInterestMethodAndRateChangesAfterMatching() {
        final BulkRescheduleFilterDto filters = new BulkRescheduleFilterDto();
        filters.setInterestMethod("FLAT");
        filters.setCurrentInterestRate(new BigDecimal("15"));
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(repaymentDetail);
        when(repaymentDetail.getInterestMethod()).thenReturn(InterestMethod.DECLINING_BALANCE, InterestMethod.FLAT);
        when(repaymentDetail.getNominalInterestRatePerPeriod()).thenReturn(new BigDecimal("15.000"), new BigDecimal("12"));

        assertThat(validationService.findMatchingMismatchReason(loan, filters))
                .contains(BulkRescheduleValidationService.SKIP_INTEREST_METHOD_MISMATCH);
        assertThat(validationService.findMatchingMismatchReason(loan, filters)).isEmpty();
        assertThat(validationService.findMatchingMismatchReason(loan, filters))
                .contains(BulkRescheduleValidationService.SKIP_CURRENT_RATE_MISMATCH);
    }
}
