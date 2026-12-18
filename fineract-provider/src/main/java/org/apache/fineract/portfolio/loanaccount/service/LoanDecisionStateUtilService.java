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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections.CollectionUtils;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.portfolio.accountdetails.domain.AccountType;
import org.apache.fineract.portfolio.calendar.domain.Calendar;
import org.apache.fineract.portfolio.calendar.domain.CalendarEntityType;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstance;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.exception.ClientNotActiveException;
import org.apache.fineract.portfolio.group.domain.Group;
import org.apache.fineract.portfolio.group.exception.GroupNotActiveException;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.api.LoanApprovalMatrixConstants;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowProjectionData;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowReport;
import org.apache.fineract.portfolio.loanaccount.data.LoanNetCashFlowData;
import org.apache.fineract.portfolio.loanaccount.domain.IcReviewLevelConfig;
import org.apache.fineract.portfolio.loanaccount.domain.IcReviewLevelConfigRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrix;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrixLevel;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrixLevelRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagement;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagementRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecision;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionState;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleAssembler;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.jetbrains.annotations.NotNull;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class LoanDecisionStateUtilService {

    private final ConfigurationReadPlatformService configurationReadPlatformService;
    private final LoanDecisionRepository loanDecisionRepository;
    private final CalendarInstanceRepository calendarInstanceRepository;
    private final ConfigurationDomainService configurationDomainService;
    private final LoanUtilService loanUtilService;
    private final LoanScheduleAssembler loanScheduleAssembler;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanReadPlatformService loanReadPlatformService;
    private final LoanCollateralManagementRepository loanCollateralManagementRepository;
    private final DynamicIcReviewLevelHelper dynamicIcReviewLevelHelper;
    private final IcReviewLevelConfigRepository icReviewLevelConfigRepository;
    private final LoanApprovalMatrixLevelRepository loanApprovalMatrixLevelRepository;

    public void validateLoanAccountWithExtraLoanDecisionStagesConfiguredGlobally(Loan loan, final JsonCommand command) {
        final Boolean isExtendLoanLifeCycleConfig = isExtendLoanLifeCycleConfig();

        LocalDate approveOnDate = command.localDateValueOfParameterNamed(LoanApiConstants.approvedOnDateParameterName);
        final LoanDecision loanDecision = this.loanDecisionRepository.findLoanDecisionByLoanId(loan.getId());
        if (isExtendLoanLifeCycleConfig) {
            if (loanDecision == null) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.account.should.extend.decision.engine.to.review.Loan.application",
                        "Loan Account is not permitted for Approval since new workflow [Add-More-Stages-To-A-Loan-Life-Cycle] is activated and next status is [Review Application]");
            }
            if (Boolean.TRUE.equals(loanDecision.getPrepareAndSignContractSigned())) {
                restoreSignedContractStageAfterUndoApproval(loan);
            }
            if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isPrepareAndSignContract()) {
                if (loan.getLoanType().equals(AccountType.GLIM.getValue())) {
                    throw new GeneralPlatformDomainRuleException("error.msg.glim.loan.approval.state.invalid",
                            "Loan Account cannot be approved because it's Decision state is invalid. Expected "
                                    + LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue() + " but found " + loan.getLoanDecisionState(),
                            loan.getAccountNumber());
                } else {
                    throw new GeneralPlatformDomainRuleException(
                            "error.msg.loan.approval.is.terminated.expected.state.is.prepare.and.sign.contract.but.found.different",
                            "Loan Account can't be approved because it's Decision state is invalid. Expected "
                                    + LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue() + " but found " + loan.getLoanDecisionState());
                }
            }

            if (!Boolean.TRUE.equals(loanDecision.getReviewApplicationSigned())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.account.should.extend.decision.engine.required.state.is.review.application",
                        "Loan Account is not permitted for Approval . [Review Application ] to proceed ");
            }

            if (loanDecision.getPrepareAndSignContractOn() != null && approveOnDate.isBefore(loanDecision.getPrepareAndSignContractOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Approval.date.should.be.after.loan.prepare.and.sign.contract.date",
                        "Approval on  date" + approveOnDate + " should be after Prepare And Sign Contract date "
                                + loanDecision.getPrepareAndSignContractOn());
            }

            if (loanDecision.getIcReviewDecisionLevelFiveOn() != null
                    && approveOnDate.isBefore(loanDecision.getIcReviewDecisionLevelFiveOn())) {
                throw new GeneralPlatformDomainRuleException("error.msg.Approval.date.should.be.after.Ic.Review.decision.level.Five.date",
                        "Approval on  date" + approveOnDate + " should be after IC ReviewDecision Level Five date "
                                + loanDecision.getIcReviewDecisionLevelFiveOn());
            }

            if (loanDecision.getIcReviewDecisionLevelFourOn() != null
                    && approveOnDate.isBefore(loanDecision.getIcReviewDecisionLevelFourOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Approval.date.should.be.after.Ic.Review.decision.level.Four.date",
                        "Approval on  date" + approveOnDate + " should be after IC ReviewDecision Level Four date "
                                + loanDecision.getIcReviewDecisionLevelFourOn());
            }
            if (loanDecision.getIcReviewDecisionLevelThreeOn() != null
                    && approveOnDate.isBefore(loanDecision.getIcReviewDecisionLevelThreeOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Approval.date.should.be.after.Ic.Review.decision.level.Three.date",
                        "Approval on  date" + approveOnDate + " should be after IC ReviewDecision Level Three date "
                                + loanDecision.getIcReviewDecisionLevelThreeOn());
            }

            if (loanDecision.getIcReviewDecisionLevelTwoOn() != null
                    && approveOnDate.isBefore(loanDecision.getIcReviewDecisionLevelTwoOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Approval.date.should.be.after.Ic.Review.decision.level.Two.date",
                        "Approval on  date" + approveOnDate + " should be after IC ReviewDecision Level two date "
                                + loanDecision.getIcReviewDecisionLevelTwoOn());
            }
            if (loanDecision.getIcReviewDecisionLevelOneOn() != null
                    && approveOnDate.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.approval.date.should.be.after.Ic.Review.decision.level.one.date",
                        "Approval on  date" + approveOnDate + " should be after IC ReviewDecision Level One date "
                                + loanDecision.getIcReviewDecisionLevelOneOn());
            }
            if (loanDecision.getDueDiligenceOn() != null && approveOnDate.isBefore(loanDecision.getDueDiligenceOn())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.approval.date.should.be.after.Due.Diligence.date",
                        "Approval on date" + approveOnDate + " should be after Loan Due Diligence Approved date "
                                + loanDecision.getDueDiligenceOn());
            }
            if (loanDecision.getReviewApplicationOn() != null && approveOnDate.isBefore(loanDecision.getReviewApplicationOn())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.approval.date.should.be.after.review.application.date",
                        "Approval on date" + approveOnDate + " should be after Loan Review Application Approved date "
                                + loanDecision.getReviewApplicationOn());
            }
            if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                        "Loan Account Decision state Does not reconcile . Operation is terminated");
            }
            if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isPrepareAndSignContract()) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.approval.is.terminated.expected.state.is.prepare.and.sign.contract.but.found.different",
                        "Loan Account can't be approved because it's Decision state is invalid. Expected "
                                + LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue() + " but found " + loan.getLoanDecisionState());
            }
        }
    }

    public void validateLoanReviewApplicationStateIsFiredBeforeDisbursal(Loan loan, final JsonCommand command) {
        final Boolean isExtendLoanLifeCycleConfig = isExtendLoanLifeCycleConfig();

        final LoanDecision loanDecision = this.loanDecisionRepository.findLoanDecisionByLoanId(loan.getId());

        LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");

        if (isExtendLoanLifeCycleConfig) {

            if (loanDecision == null) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.account.should.extend.decision.engine.to.review.Loan.application.to.be.disbursed",
                        "Loan Account is not permitted for Disbursement since new workflow [Add-More-Stages-To-A-Loan-Life-Cycle] is activated and next stage is [Review Application]");
            }
            if (loanDecision != null && !Boolean.TRUE.equals(loanDecision.getReviewApplicationSigned())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.account.should.extend.decision.engine.required.state.is.review.application",
                        "Loan Account is not permitted for Disbursement . [Review Application ] to proceed ");
            }

            if (loanDecision.getPrepareAndSignContractOn() != null
                    && actualDisbursementDate.isBefore(loanDecision.getPrepareAndSignContractOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Disbursement.date.should.be.after.loan.prepare.and.sign.contract.date",
                        "Disbursement on  date" + actualDisbursementDate + " should be after Prepare And Sign Contract date "
                                + loanDecision.getPrepareAndSignContractOn());
            }

            if (loanDecision.getIcReviewDecisionLevelFiveOn() != null
                    && actualDisbursementDate.isBefore(loanDecision.getIcReviewDecisionLevelFiveOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.Disbursement.date.should.be.after.Ic.Review.decision.level.Five.date",
                        "Disbursement on  date" + actualDisbursementDate + " should be after IC ReviewDecision Level Five date "
                                + loanDecision.getIcReviewDecisionLevelFiveOn());
            }

            if (loanDecision.getIcReviewDecisionLevelFourOn() != null
                    && actualDisbursementDate.isBefore(loanDecision.getIcReviewDecisionLevelFourOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Disbursement.date.should.be.after.Ic.Review.decision.level.Four.date",
                        "Disbursement on  date" + actualDisbursementDate + " should be after IC ReviewDecision Level Four date "
                                + loanDecision.getIcReviewDecisionLevelFourOn());
            }
            if (loanDecision.getIcReviewDecisionLevelThreeOn() != null
                    && actualDisbursementDate.isBefore(loanDecision.getIcReviewDecisionLevelThreeOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Disbursement.date.should.be.after.Ic.Review.decision.level.Three.date",
                        "Disbursement on  date" + actualDisbursementDate + " should be after IC ReviewDecision Level Three date "
                                + loanDecision.getIcReviewDecisionLevelThreeOn());
            }

            if (loanDecision.getIcReviewDecisionLevelTwoOn() != null
                    && actualDisbursementDate.isBefore(loanDecision.getIcReviewDecisionLevelTwoOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Disbursement.date.should.be.after.Ic.Review.decision.level.Two.date",
                        "Disbursement on  date" + actualDisbursementDate + " should be after IC ReviewDecision Level two date "
                                + loanDecision.getIcReviewDecisionLevelTwoOn());
            }
            if (loanDecision.getIcReviewDecisionLevelOneOn() != null
                    && actualDisbursementDate.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Disbursement.date.should.be.after.Ic.Review.decision.level.one.date",
                        "Disbursement on  date" + actualDisbursementDate + " should be after IC ReviewDecision Level One date "
                                + loanDecision.getIcReviewDecisionLevelOneOn());
            }
            if (loanDecision.getDueDiligenceOn() != null && actualDisbursementDate.isBefore(loanDecision.getDueDiligenceOn())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.Disbursement.date.should.be.after.Due.Diligence.date",
                        "Disbursement on date" + actualDisbursementDate + " should be after Loan Due Diligence Approved date "
                                + loanDecision.getDueDiligenceOn());
            }
            if (loanDecision.getReviewApplicationOn() != null && actualDisbursementDate.isBefore(loanDecision.getReviewApplicationOn())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.Disbursement.date.should.be.after.review.application.date",
                        "Disbursement on date" + actualDisbursementDate + " should be after Loan Review Application Approved date "
                                + loanDecision.getReviewApplicationOn());
            }
            if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                        "Loan Account Decision state Does not reconcile . Operation is terminated");
            }
            if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isPrepareAndSignContract()) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.Disbursement.is.terminated.expected.state.is.prepare.and.sign.contract.but.found.different",
                        "Loan Account can't be Disbursement because it's Decision state is invalid. Expected "
                                + LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue() + " but found " + loan.getLoanDecisionState());
            }
        }
    }

    @NotNull
    public Boolean isExtendLoanLifeCycleConfig() {
        final GlobalConfigurationPropertyData extendLoanLifeCycleConfig = this.configurationReadPlatformService
                .retrieveGlobalConfiguration("Add-More-Stages-To-A-Loan-Life-Cycle");
        final Boolean isExtendLoanLifeCycleConfig = extendLoanLifeCycleConfig.isEnabled();
        return isExtendLoanLifeCycleConfig;
    }

    @NotNull
    public Boolean isLoanAccountInICReview(LoanDecisionState loanDecisionState) {
        // Use dynamic helper to check if this is an IC review level
        // This now supports unlimited IC review levels beyond the hardcoded 5
        if (loanDecisionState.isAnyIcReviewLevel()) {
            Integer levelNumber = loanDecisionState.getIcReviewLevelNumber();
            // Check if it's not the last level (last level goes to PREPARE_AND_SIGN_CONTRACT)
            return levelNumber != null && !isLastIcReviewLevel(levelNumber);
        }
        // DUE_DILIGENCE is also considered "in IC review" as its next stage is IC Review Level One
        return loanDecisionState.isDueDiligence();
    }

    /**
     * Check if the given level number is the last configured IC review level.
     */
    private boolean isLastIcReviewLevel(Integer levelNumber) {
        Integer maxLevel = dynamicIcReviewLevelHelper.getMaxIcReviewLevel();
        return maxLevel != null && levelNumber.equals(maxLevel);
    }

    private void validateLoanAccountToComplyToApprovalMatrixLevelTwo(Loan loan, LoanApprovalMatrix approvalMatrix, Boolean isLoanFirstCycle,
            Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Two.unsecured.first.cycle";
            String state = "Level Two Unsecured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelTwoUnsecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelTwoUnsecuredFirstCycleMinTerm(), approvalMatrix.getLevelTwoUnsecuredFirstCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelOneUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Two.unsecured.second.cycle plus";
            String state = "Level Two Unsecured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelTwoUnsecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelTwoUnsecuredSecondCycleMinTerm(), approvalMatrix.getLevelTwoUnsecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelOneUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Two.secured.first.cycle";
            String state = "Level Two secured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelTwoSecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelTwoSecuredFirstCycleMinTerm(), approvalMatrix.getLevelTwoSecuredFirstCycleMaxTerm(), errormsg,
                    state, approvalMatrix.getLevelOneSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Two.secured.second.cycle plus";
            String state = "Level Two Secured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelTwoSecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelTwoSecuredSecondCycleMinTerm(), approvalMatrix.getLevelTwoSecuredSecondCycleMaxTerm(), errormsg,
                    state, approvalMatrix.getLevelOneSecuredSecondCycleMaxAmount());
        } else {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.invalid.loan.principal.not.matching.approval.matrix.in.IC.review.Level.Two",
                    String.format("This Loan Account Principal [ %s ] , does not match  IC Review Level Two Operations .",
                            loan.getProposedPrincipal()));
        }
    }

    private void validateLoanAccountToComplyToApprovalMatrixLevelThree(Loan loan, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Three.unsecured.first.cycle";
            String state = "Level Three Unsecured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelThreeUnsecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelThreeUnsecuredFirstCycleMinTerm(), approvalMatrix.getLevelThreeUnsecuredFirstCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelTwoUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Three.unsecured.second.cycle plus";
            String state = "Level Three Unsecured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelThreeUnsecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelThreeUnsecuredSecondCycleMinTerm(), approvalMatrix.getLevelThreeUnsecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelTwoUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Three.secured.first.cycle";
            String state = "Level Three secured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelThreeSecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelThreeSecuredFirstCycleMinTerm(), approvalMatrix.getLevelThreeSecuredFirstCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelTwoSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Three.secured.second.cycle plus";
            String state = "Level Three Secured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelThreeSecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelThreeSecuredSecondCycleMinTerm(), approvalMatrix.getLevelThreeSecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelTwoSecuredSecondCycleMaxAmount());
        } else {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.invalid.loan.principal.not.matching.approval.matrix.in.IC.review.Level.Three",
                    String.format("This Loan Account Principal [ %s ] , does not match  IC Review Level Three Operations .",
                            loan.getProposedPrincipal()));
        }
    }

    private void validateLoanAccountToComplyToApprovalMatrixLevelFour(Loan loan, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Four.unsecured.first.cycle";
            String state = "Level Four Unsecured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFourUnsecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFourUnsecuredFirstCycleMinTerm(), approvalMatrix.getLevelFourUnsecuredFirstCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelThreeUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Four.unsecured.second.cycle plus";
            String state = "Level Four Unsecured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFourUnsecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFourUnsecuredSecondCycleMinTerm(), approvalMatrix.getLevelFourUnsecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelThreeUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Four.secured.first.cycle";
            String state = "Level Four secured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFourSecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFourSecuredFirstCycleMinTerm(), approvalMatrix.getLevelFourSecuredFirstCycleMaxTerm(), errormsg,
                    state, approvalMatrix.getLevelThreeSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Four.secured.second.cycle plus";
            String state = "Level Four Secured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFourSecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFourSecuredSecondCycleMinTerm(), approvalMatrix.getLevelFourSecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelThreeSecuredSecondCycleMaxAmount());
        } else {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.invalid.loan.principal.not.matching.approval.matrix.in.IC.review.Level.Four",
                    String.format("This Loan Account Principal [ %s ] , does not match  IC Review Level Four Operations .",
                            loan.getProposedPrincipal()));
        }
    }

    private void validateLoanAccountToComplyToApprovalMatrixLevelFive(Loan loan, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Five.unsecured.first.cycle";
            String state = "Level Five Unsecured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelFive(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFiveUnsecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFiveUnsecuredFirstCycleMinTerm(), approvalMatrix.getLevelFiveUnsecuredFirstCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelFourUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Five.unsecured.second.cycle plus";
            String state = "Level Five Unsecured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelFive(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFiveUnsecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFiveUnsecuredSecondCycleMinTerm(), approvalMatrix.getLevelFiveUnsecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelFourUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Five.secured.first.cycle";
            String state = "Level Five secured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelFive(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFiveSecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFiveSecuredFirstCycleMinTerm(), approvalMatrix.getLevelFiveSecuredFirstCycleMaxTerm(), errormsg,
                    state, approvalMatrix.getLevelFourSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.Five.secured.second.cycle plus";
            String state = "Level Five Secured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelFive(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelFiveSecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelFiveSecuredSecondCycleMinTerm(), approvalMatrix.getLevelFiveSecuredSecondCycleMaxTerm(),
                    errormsg, state, approvalMatrix.getLevelFourSecuredSecondCycleMaxAmount());
        } else {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.invalid.loan.principal.not.matching.approval.matrix.in.IC.review.Level.Five",
                    String.format("This Loan Account Principal [ %s ] , does not match  IC Review Level Five Operations .",
                            loan.getProposedPrincipal()));
        }
    }

    private void validateLoanAccountToComplyToApprovalMatrixLevelOne(Loan loan, LoanApprovalMatrix approvalMatrix, Boolean isLoanFirstCycle,
            Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.one.unsecured.first.cycle";
            String state = "Level One Unsecured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelOne(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelOneUnsecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelOneUnsecuredFirstCycleMinTerm(), approvalMatrix.getLevelOneUnsecuredFirstCycleMaxTerm(),
                    errormsg, state);

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.one.unsecured.second.cycle plus";
            String state = "Level One Unsecured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelOne(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelOneUnsecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelOneUnsecuredSecondCycleMinTerm(), approvalMatrix.getLevelOneUnsecuredSecondCycleMaxTerm(),
                    errormsg, state);

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.one.secured.first.cycle";
            String state = "Level One secured first cycle ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelOne(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelOneSecuredFirstCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelOneSecuredFirstCycleMinTerm(), approvalMatrix.getLevelOneSecuredFirstCycleMaxTerm(), errormsg,
                    state);

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            String errormsg = "error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.one.secured.second.cycle plus";
            String state = "Level One Secured second cycle plus ";
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelOne(dueDiligenceRecommendedAmount,
                    approvalMatrix.getLevelOneSecuredSecondCycleMaxAmount(), loan.getNumberOfRepayments(),
                    approvalMatrix.getLevelOneSecuredSecondCycleMinTerm(), approvalMatrix.getLevelOneSecuredSecondCycleMaxTerm(), errormsg,
                    state);
        } else {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.invalid.loan.principal.not.matching.approval.matrix.in.IC.review.Level.one",
                    String.format("This Loan Account Principal [ %s ] , does not match  IC Review Level One Operations .",
                            loan.getProposedPrincipal()));
        }
    }

    private void validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelOne(BigDecimal dueDiligenceRecommendedAmount,
            BigDecimal currentStageMatrixMaxAmount, Integer numberOfRepayment, Integer currentStageMatrixMinTerm,
            Integer currentStageMatrixMaxTerm, String errorMsg, String stateMsg) {
        if ((numberOfRepayment < currentStageMatrixMinTerm || numberOfRepayment > currentStageMatrixMaxTerm)) {
            throw new GeneralPlatformDomainRuleException(errorMsg, String.format(
                    "This Loan Account Principal [ %s ] vs Approval Matrix Max Amount [%s] , does not qualify for IC-Review  [%s] with Terms Min [%s] Max [%s] Vs Loan Term [%s]",
                    dueDiligenceRecommendedAmount, currentStageMatrixMaxAmount, stateMsg, currentStageMatrixMinTerm,
                    currentStageMatrixMaxTerm, numberOfRepayment));
        }
    }

    private void validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(BigDecimal dueDiligenceRecommendedAmount,
            BigDecimal currentStageMatrixMaxAmount, Integer numberOfRepayment, Integer currentStageMatrixMinTerm,
            Integer currentStageMatrixMaxTerm, String errorMsg, String stateMsg, BigDecimal previousStageMatrixMaxAmount) {
        BigDecimal minAmount = previousStageMatrixMaxAmount.add(BigDecimal.ONE);
        if ((dueDiligenceRecommendedAmount.compareTo(minAmount) < 0)
                && (numberOfRepayment < currentStageMatrixMinTerm || numberOfRepayment > currentStageMatrixMaxTerm)) {
            throw new GeneralPlatformDomainRuleException(errorMsg, String.format(
                    "This Loan Account Principal [ %s ] vs Approval Matrix Min [%s] and Max Amount [%s] , does not qualify for IC-Review  [%s] with Terms Min [%s] Max [%s] Vs Loan Term [%s]",
                    dueDiligenceRecommendedAmount, minAmount, currentStageMatrixMaxAmount, stateMsg, currentStageMatrixMinTerm,
                    currentStageMatrixMaxTerm, numberOfRepayment));
        }
    }

    private void validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelFive(BigDecimal dueDiligenceRecommendedAmount,
            BigDecimal currentStageMatrixMaxAmount, Integer numberOfRepayment, Integer currentStageMatrixMinTerm,
            Integer currentStageMatrixMaxTerm, String errorMsg, String stateMsg, BigDecimal previousStageMatrixMaxAmount) {
        BigDecimal minAmount = previousStageMatrixMaxAmount.add(BigDecimal.ONE);
        if ((dueDiligenceRecommendedAmount.compareTo(minAmount) > 0
                || dueDiligenceRecommendedAmount.compareTo(currentStageMatrixMaxAmount) <= 0)
                && (numberOfRepayment < currentStageMatrixMinTerm || numberOfRepayment > currentStageMatrixMaxTerm)) {
            throw new GeneralPlatformDomainRuleException(errorMsg, String.format(
                    "This Loan Account Principal [ %s ] vs Approval Matrix Min [%s] and Max Amount [%s] , does not qualify for IC-Review  [%s] with Terms Min [%s] Max [%s] Vs Loan Term [%s]",
                    dueDiligenceRecommendedAmount, minAmount, currentStageMatrixMaxAmount, stateMsg, currentStageMatrixMinTerm,
                    currentStageMatrixMaxTerm, numberOfRepayment));
        }
    }

    public void validateLoanAccountToComplyToApprovalMatrixStage(Loan loan, LoanApprovalMatrix approvalMatrix, Boolean isLoanFirstCycle,
            Boolean isLoanUnsecure, LoanDecisionState currentStage, BigDecimal dueDiligenceRecommendedAmount) {

        // Try dynamic validation first for any IC review level
        Integer levelNumber = currentStage.getIcReviewLevelNumber();
        if (levelNumber != null) {
            validateLoanAccountToComplyToApprovalMatrixStageDynamic(loan, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                    levelNumber, dueDiligenceRecommendedAmount);
            return;
        }

        // Fallback to legacy switch for backward compatibility (should not reach here for IC review levels)
        switch (currentStage) {
            case IC_REVIEW_LEVEL_ONE:
                validateLoanAccountToComplyToApprovalMatrixLevelOne(loan, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_TWO:
                validateLoanAccountToComplyToApprovalMatrixLevelTwo(loan, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_THREE:
                validateLoanAccountToComplyToApprovalMatrixLevelThree(loan, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_FOUR:
                validateLoanAccountToComplyToApprovalMatrixLevelFour(loan, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_FIVE:
                validateLoanAccountToComplyToApprovalMatrixLevelFive(loan, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            default:
                throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.decision.stage",
                        String.format("Invalid Loan Stage detected to be validated . Provided Stage [%s]", currentStage));
        }

    }

    /**
     * Dynamic validation method that works for any IC review level (1, 2, 3, 4, 5, 6, 7, ...).
     * This method queries the m_loan_approval_matrix_level table to get criteria for the current level.
     */
    private void validateLoanAccountToComplyToApprovalMatrixStageDynamic(Loan loan, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, Integer levelNumber, BigDecimal dueDiligenceRecommendedAmount) {

        // Get the approval matrix level configuration for this level
        LoanApprovalMatrixLevel matrixLevel = loanApprovalMatrixLevelRepository.findByApprovalMatrixIdAndLevelNumber(
                approvalMatrix.getId(), levelNumber);

        if (matrixLevel == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.approval.matrix.level.not.configured",
                    String.format("Approval matrix level %d is not configured for this approval matrix", levelNumber));
        }

        // Determine which criteria to use based on loan type
        BigDecimal currentStageMaxAmount;
        Integer currentStageMinTerm;
        Integer currentStageMaxTerm;
        BigDecimal previousStageMaxAmount = null;
        String errorMsg;
        String stateMsg;

        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            currentStageMaxAmount = matrixLevel.getUnsecuredFirstCycleMaxAmount();
            currentStageMinTerm = matrixLevel.getUnsecuredFirstCycleMinTerm();
            currentStageMaxTerm = matrixLevel.getUnsecuredFirstCycleMaxTerm();
            errorMsg = String.format("error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.%s.unsecured.first.cycle",
                    getLevelName(levelNumber));
            stateMsg = String.format("Level %s Unsecured first cycle", getLevelName(levelNumber));

            // Get previous level max amount if not level 1
            if (levelNumber > 1) {
                previousStageMaxAmount = getPreviousLevelMaxAmount(approvalMatrix.getId(), levelNumber - 1, isLoanFirstCycle, isLoanUnsecure);
            }

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            currentStageMaxAmount = matrixLevel.getUnsecuredSecondCycleMaxAmount();
            currentStageMinTerm = matrixLevel.getUnsecuredSecondCycleMinTerm();
            currentStageMaxTerm = matrixLevel.getUnsecuredSecondCycleMaxTerm();
            errorMsg = String.format("error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.%s.unsecured.second.cycle.plus",
                    getLevelName(levelNumber));
            stateMsg = String.format("Level %s Unsecured second cycle plus", getLevelName(levelNumber));

            if (levelNumber > 1) {
                previousStageMaxAmount = getPreviousLevelMaxAmount(approvalMatrix.getId(), levelNumber - 1, isLoanFirstCycle, isLoanUnsecure);
            }

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            currentStageMaxAmount = matrixLevel.getSecuredFirstCycleMaxAmount();
            currentStageMinTerm = matrixLevel.getSecuredFirstCycleMinTerm();
            currentStageMaxTerm = matrixLevel.getSecuredFirstCycleMaxTerm();
            errorMsg = String.format("error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.%s.secured.first.cycle",
                    getLevelName(levelNumber));
            stateMsg = String.format("Level %s secured first cycle", getLevelName(levelNumber));

            if (levelNumber > 1) {
                previousStageMaxAmount = getPreviousLevelMaxAmount(approvalMatrix.getId(), levelNumber - 1, isLoanFirstCycle, isLoanUnsecure);
            }

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            currentStageMaxAmount = matrixLevel.getSecuredSecondCycleMaxAmount();
            currentStageMinTerm = matrixLevel.getSecuredSecondCycleMinTerm();
            currentStageMaxTerm = matrixLevel.getSecuredSecondCycleMaxTerm();
            errorMsg = String.format("error.msg.invalid.loan.principal.does.not.qualify.for.IC-review.level.%s.secured.second.cycle.plus",
                    getLevelName(levelNumber));
            stateMsg = String.format("Level %s Secured second cycle plus", getLevelName(levelNumber));

            if (levelNumber > 1) {
                previousStageMaxAmount = getPreviousLevelMaxAmount(approvalMatrix.getId(), levelNumber - 1, isLoanFirstCycle, isLoanUnsecure);
            }

        } else {
            throw new GeneralPlatformDomainRuleException(
                    String.format("error.msg.invalid.loan.principal.not.matching.approval.matrix.in.IC.review.Level.%s", getLevelName(levelNumber)),
                    String.format("This Loan Account Principal [ %s ] , does not match IC Review Level %s Operations.",
                            loan.getProposedPrincipal(), getLevelName(levelNumber)));
        }

        // Validate based on level
        if (levelNumber == 1) {
            validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelOne(dueDiligenceRecommendedAmount,
                    currentStageMaxAmount, loan.getNumberOfRepayments(), currentStageMinTerm, currentStageMaxTerm,
                    errorMsg, stateMsg);
        } else {
            // Check if this is the last level
            Integer maxLevel = dynamicIcReviewLevelHelper.getMaxIcReviewLevel();
            if (maxLevel != null && levelNumber.equals(maxLevel)) {
                // Last level uses different validation logic
                validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelFive(dueDiligenceRecommendedAmount,
                        currentStageMaxAmount, loan.getNumberOfRepayments(), currentStageMinTerm, currentStageMaxTerm,
                        errorMsg, stateMsg, previousStageMaxAmount);
            } else {
                // Middle levels (2, 3, 4, 6, 7, etc.)
                validateLoanAccountCompliancePolicyBasedOnApprovalMatrixLevelTwoAndAbove(dueDiligenceRecommendedAmount,
                        currentStageMaxAmount, loan.getNumberOfRepayments(), currentStageMinTerm, currentStageMaxTerm,
                        errorMsg, stateMsg, previousStageMaxAmount);
            }
        }

        log.debug("Validated loan {} against approval matrix level {}: amount={}, terms={}",
                loan.getId(), levelNumber, dueDiligenceRecommendedAmount, loan.getNumberOfRepayments());
    }

    /**
     * Helper method to get the maximum amount from the previous level.
     */
    private BigDecimal getPreviousLevelMaxAmount(Long approvalMatrixId, Integer previousLevelNumber,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure) {
        LoanApprovalMatrixLevel previousLevel = loanApprovalMatrixLevelRepository.findByApprovalMatrixIdAndLevelNumber(
                approvalMatrixId, previousLevelNumber);

        if (previousLevel == null) {
            return BigDecimal.ZERO;
        }

        return maxAmountForBucket(previousLevel, isLoanFirstCycle, isLoanUnsecure);
    }

    /**
     * CGLT-876: lowest active IC level whose currency-matrix max covers {@code recommendedAmount} for this loan's
     * cycle/security bucket. That level is the last applicable IC for a GO outcome; earlier levels may be bypassed. When
     * the matrix is missing or no level covers the amount, falls back to the global last active level.
     */
    public IcReviewLevelConfig resolveLastApplicableIcLevel(final LoanApprovalMatrix approvalMatrix, final Boolean isLoanFirstCycle,
            final Boolean isLoanUnsecure, final BigDecimal recommendedAmount) {
        final List<IcReviewLevelConfig> levels = icReviewLevelConfigRepository.findAllActiveOrderByDisplayOrder();
        if (levels.isEmpty()) {
            return null;
        }
        if (approvalMatrix == null || recommendedAmount == null) {
            return levels.get(levels.size() - 1);
        }
        for (final IcReviewLevelConfig level : levels) {
            final LoanApprovalMatrixLevel matrixLevel = loanApprovalMatrixLevelRepository
                    .findByApprovalMatrixIdAndLevelNumber(approvalMatrix.getId(), level.getLevelNumber());
            if (matrixLevel == null) {
                continue;
            }
            final BigDecimal max = maxAmountForBucket(matrixLevel, isLoanFirstCycle, isLoanUnsecure);
            if (max != null && recommendedAmount.compareTo(max) <= 0) {
                return level;
            }
        }
        return levels.get(levels.size() - 1);
    }

    private static BigDecimal maxAmountForBucket(final LoanApprovalMatrixLevel level, final Boolean isLoanFirstCycle,
            final Boolean isLoanUnsecure) {
        if (Boolean.TRUE.equals(isLoanFirstCycle) && Boolean.TRUE.equals(isLoanUnsecure)) {
            return level.getUnsecuredFirstCycleMaxAmount();
        }
        if (!Boolean.TRUE.equals(isLoanFirstCycle) && Boolean.TRUE.equals(isLoanUnsecure)) {
            return level.getUnsecuredSecondCycleMaxAmount();
        }
        if (Boolean.TRUE.equals(isLoanFirstCycle) && !Boolean.TRUE.equals(isLoanUnsecure)) {
            return level.getSecuredFirstCycleMaxAmount();
        }
        return level.getSecuredSecondCycleMaxAmount();
    }

    /**
     * Helper method to convert level number to level name (1 -> "One", 2 -> "Two", etc.)
     */
    private String getLevelName(Integer levelNumber) {
        String[] names = {"", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten"};
        if (levelNumber > 0 && levelNumber < names.length) {
            return names[levelNumber];
        }
        return levelNumber.toString();
    }

    public void validateCollateralReviewBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.should.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [Collateral Review] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        LocalDate collateralReviewOn = command.localDateValueOfParameterNamed(LoanApiConstants.collateralReviewOnDateParameterName);
        // Collateral Review should not be before other stages below it like Due Diligence and Review Application
        if (collateralReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.collateral.review.date.should.be.after.Due.Diligence.date",
                    "Approve Collateral Review date" + collateralReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (collateralReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.collateral.review.date.should.be.after.review.application.date",
                    "Approve Collateral Review date" + collateralReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (collateralReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.collateral.Review.date.should.be.after.submission.date",
                    "Approve Collateral Review date " + collateralReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected" + loan.status().getCode() + " but found " + loan.status().getCode());
        }
        if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isDueDiligence()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.is.invalid",
                    "Loan Account Decision state is invalid. Expected" + LoanDecisionState.DUE_DILIGENCE.getValue() + " but found "
                            + loan.getLoanDecisionState());
        }
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state Does not reconcile . Operation is terminated");
        }
    }

    public void validateIcReviewDecisionLevelOneBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision,
            LocalDate icReviewOn) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.should.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [IC Review Decision Level One] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        // Ic Review Decision Level One should not be before other stages below it like Due Diligence
        // and Review Application
        if (icReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.one.date.should.be.after.Due.Diligence.date",
                    "Approve IC ReviewDecision Level One on date" + icReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (icReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.one.date.should.be.after.review.application.date",
                    "Approve IC ReviewDecision Level One on date" + icReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (icReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.ic.review.decision.level.one.date.should.be.after.submission.date",
                    "Approve IC Review Decision Level One on date " + icReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected " + loan.status().getCode() + " but found "
                            + loan.status().getCode());
        }
        if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isDueDiligence()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.is.invalid",
                    "Loan Account Decision state is invalid. Expected " + LoanDecisionState.DUE_DILIGENCE.getValue() + " but found "
                            + loan.getLoanDecisionState());
        }
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state Does not reconcile . Operation is terminated");
        }
    }

    public void validateIcReviewDecisionLevelTwoBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision,
            LocalDate icReviewOn) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.should.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [IC Review Decision Level Two] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        // Ic Review Decision Level One should not be before other stages below it like IC Review Decision Level
        // One, Due Diligence and Review Application
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Two.date.should.be.after.Ic.Review.decision.level.one.date",
                    "Approve IC ReviewDecision Level Two on  date" + icReviewOn + " should be after IC ReviewDecision Level One date "
                            + loanDecision.getIcReviewDecisionLevelOneOn());
        }
        if (icReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Two.date.should.be.after.Due.Diligence.date",
                    "Approve IC ReviewDecision Level Two on date" + icReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (icReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Two.date.should.be.after.review.application.date",
                    "Approve IC ReviewDecision Level Two on date" + icReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (icReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.ic.review.decision.level.Two.date.should.be.after.submission.date",
                    "Approve IC ReviewDecision Level Two on date " + icReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected" + loan.status().getCode() + " but found " + loan.status().getCode());
        }
        if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isIcReviewLevelOne()) {
            // Use dynamicIcReviewLevelHelper to get proper display name for dynamic levels (6+)
            String currentStateName = dynamicIcReviewLevelHelper.getLevelDisplayName(loan.getLoanDecisionState());
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.is.invalid.for.ic.level.two",
                    "Loan cannot be processed at IC Review Level Two because it is currently at stage '"
                            + currentStateName + "' (state " + loan.getLoanDecisionState()
                            + "). Expected stage: IC_REVIEW_LEVEL_ONE (state 1400). "
                            + "Please ensure IC Review Level One is completed before proceeding with Level Two, "
                            + "or contact system administrator if the loan state needs correction.");
        }
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state is out of sync between loan and decision tables. "
                            + "Loan state: " + loan.getLoanDecisionState() + ", Decision state: " + loanDecision.getLoanDecisionState()
                            + ". Please contact system administrator to resolve this inconsistency.");
        }
    }

    public void validateIcReviewDecisionLevelThreeBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision,
            LocalDate icReviewOn) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.should.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [IC Review Decision Level Three] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        // Ic Review Decision Level One should not be before other stages below it like IC Review Decision Level
        // One, Due Diligence and Review Application
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelTwoOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Three.date.should.be.after.Ic.Review.decision.level.Two.date",
                    "Approve IC ReviewDecision Level Three on  date" + icReviewOn + " should be after IC ReviewDecision Level two date "
                            + loanDecision.getIcReviewDecisionLevelTwoOn());
        }
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Three.date.should.be.after.Ic.Review.decision.level.one.date",
                    "Approve IC ReviewDecision Level Three on  date" + icReviewOn + " should be after IC ReviewDecision Level One date "
                            + loanDecision.getIcReviewDecisionLevelOneOn());
        }
        if (icReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Three.date.should.be.after.Due.Diligence.date",
                    "Approve IC ReviewDecision Level Three on date" + icReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (icReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Three.date.should.be.after.review.application.date",
                    "Approve IC ReviewDecision Level Three on date" + icReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (icReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Three.date.should.be.after.submission.date",
                    "Approve IC ReviewDecision Level Three on date " + icReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected" + loan.status().getCode() + " but found " + loan.status().getCode());
        }
        if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isIcReviewLevelTwo()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.is.invalid",
                    "Loan Account Decision state is invalid. Expected " + LoanDecisionState.IC_REVIEW_LEVEL_TWO.getValue() + " but found "
                            + loan.getLoanDecisionState());
        }
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state Does not reconcile . Operation is terminated");
        }
    }

    public void validateIcReviewDecisionLevelFourBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision,
            LocalDate icReviewOn) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [IC Review Decision Level Four] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        // Ic Review Decision Level One should not be before other stages below it like IC Review Decision Level
        // One, Due Diligence and Review Application
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelThreeOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Four.date.should.be.after.Ic.Review.decision.level.Three.date",
                    "Approve IC ReviewDecision Level Four on  date" + icReviewOn + " should be after IC ReviewDecision Level Three date "
                            + loanDecision.getIcReviewDecisionLevelThreeOn());
        }

        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelTwoOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Four.date.should.be.after.Ic.Review.decision.level.Two.date",
                    "Approve IC ReviewDecision Level Four on  date" + icReviewOn + " should be after IC ReviewDecision Level two date "
                            + loanDecision.getIcReviewDecisionLevelTwoOn());
        }
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Four.date.should.be.after.Ic.Review.decision.level.one.date",
                    "Approve IC ReviewDecision Level Four on  date" + icReviewOn + " should be after IC ReviewDecision Level One date "
                            + loanDecision.getIcReviewDecisionLevelOneOn());
        }
        if (icReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Four.date.should.be.after.Due.Diligence.date",
                    "Approve IC ReviewDecision Level Four on date" + icReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (icReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Four.date.should.be.after.review.application.date",
                    "Approve IC ReviewDecision Level Four on date" + icReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (icReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Four.date.should.be.after.submission.date",
                    "Approve IC ReviewDecision Level Four on date " + icReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected" + loan.status().getCode() + " but found " + loan.status().getCode());
        }
        if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isIcReviewLevelThree()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.is.invalid",
                    "Loan Account Decision state is invalid. Expected " + LoanDecisionState.IC_REVIEW_LEVEL_THREE.getValue() + " but found "
                            + loan.getLoanDecisionState());
        }
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state Does not reconcile . Operation is terminated");
        }
    }

    public void validateIcReviewDecisionLevelFiveBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision,
            LocalDate icReviewOn) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [IC Review Decision Level Five] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        // Ic Review Decision Level One should not be before other stages below it like IC Review Decision Level
        // One, Due Diligence and Review Application
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelFourOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.Ic.Review.decision.level.Four.date",
                    "Approve IC ReviewDecision Level Five on  date" + icReviewOn + " should be after IC ReviewDecision Level Four date "
                            + loanDecision.getIcReviewDecisionLevelFourOn());
        }
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelThreeOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.Ic.Review.decision.level.Three.date",
                    "Approve IC ReviewDecision Level Five on  date" + icReviewOn + " should be after IC ReviewDecision Level Three date "
                            + loanDecision.getIcReviewDecisionLevelThreeOn());
        }

        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelTwoOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.Ic.Review.decision.level.Two.date",
                    "Approve IC ReviewDecision Level Five on  date" + icReviewOn + " should be after IC ReviewDecision Level two date "
                            + loanDecision.getIcReviewDecisionLevelTwoOn());
        }
        if (icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.Ic.Review.decision.level.one.date",
                    "Approve IC ReviewDecision Level Five on  date" + icReviewOn + " should be after IC ReviewDecision Level One date "
                            + loanDecision.getIcReviewDecisionLevelOneOn());
        }
        if (icReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.Due.Diligence.date",
                    "Approve IC ReviewDecision Level Five on date" + icReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (icReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.review.application.date",
                    "Approve IC ReviewDecision Level Five on date" + icReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (icReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.ic.review.decision.level.Five.date.should.be.after.submission.date",
                    "Approve IC ReviewDecision Level Five on date " + icReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected" + loan.status().getCode() + " but found " + loan.status().getCode());
        }
        if (!LoanDecisionState.fromInt(loan.getLoanDecisionState()).isIcReviewLevelFour()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.is.invalid",
                    "Loan Account Decision state is invalid. Expected " + LoanDecisionState.IC_REVIEW_LEVEL_FOUR.getValue() + " but found "
                            + loan.getLoanDecisionState());
        }
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state Does not reconcile . Operation is terminated");
        }
    }

    public void validatePrepareAndSignContractBusinessRule(JsonCommand command, Loan loan, LoanDecision loanDecision) {
        Boolean isExtendLoanLifeCycleConfig = getExtendLoanLifeCycleConfig().isEnabled();

        if (!isExtendLoanLifeCycleConfig) {
            throw new GeneralPlatformDomainRuleException("error.msg.Add-More-Stages-To-A-Loan-Life-Cycle.is.not.set",
                    "Add-More-Stages-To-A-Loan-Life-Cycle settings is not set. So this operation is not permitted");
        }

        if (loanDecision == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.account.not.found.in.decision.engine",
                    "Loan Account not found in decision engine. Operation [Prepare And Sign Contract] is not allowed");
        }
        checkClientOrGroupActive(loan);

        validateLoanDisbursementDataWithMeetingDate(loan);
        validateLoanTopUp(loan);
        LocalDate icReviewOn = command.localDateValueOfParameterNamed(LoanApiConstants.icReviewOnDateParameterName);

        if (loanDecision.getIcReviewDecisionLevelFiveOn() != null && icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelFiveOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.prepare.and.sign.contract.date.should.be.after.Ic.Review.decision.level.Five.date",
                    "Approve Prepare And Sign Contract on  date" + icReviewOn + " should be after IC ReviewDecision Level Five date "
                            + loanDecision.getIcReviewDecisionLevelFiveOn());
        }

        if (loanDecision.getIcReviewDecisionLevelFourOn() != null && icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelFourOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.prepare.and.sign.contract.date.should.be.after.Ic.Review.decision.level.Four.date",
                    "Approve Prepare And Sign Contract on  date" + icReviewOn + " should be after IC ReviewDecision Level Four date "
                            + loanDecision.getIcReviewDecisionLevelFourOn());
        }
        if (loanDecision.getIcReviewDecisionLevelThreeOn() != null && icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelThreeOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.prepare.and.sign.contract.date.should.be.after.Ic.Review.decision.level.Three.date",
                    "Approve Prepare And Sign Contract on  date" + icReviewOn + " should be after IC ReviewDecision Level Three date "
                            + loanDecision.getIcReviewDecisionLevelThreeOn());
        }

        if (loanDecision.getIcReviewDecisionLevelTwoOn() != null && icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelTwoOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.prepare.and.sign.contract.date.should.be.after.Ic.Review.decision.level.Two.date",
                    "Approve Prepare And Sign Contract on  date" + icReviewOn + " should be after IC ReviewDecision Level two date "
                            + loanDecision.getIcReviewDecisionLevelTwoOn());
        }
        if (loanDecision.getIcReviewDecisionLevelOneOn() != null && icReviewOn.isBefore(loanDecision.getIcReviewDecisionLevelOneOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.prepare.and.sign.contract.date.should.be.after.Ic.Review.decision.level.one.date",
                    "Approve Prepare And Sign Contract on  date" + icReviewOn + " should be after IC ReviewDecision Level One date "
                            + loanDecision.getIcReviewDecisionLevelOneOn());
        }
        if (icReviewOn.isBefore(loanDecision.getDueDiligenceOn())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.prepare.and.sign.contract.date.should.be.after.Due.Diligence.date",
                    "Approve Prepare And Sign Contract on date" + icReviewOn + " should be after Loan Due Diligence Approved date "
                            + loanDecision.getDueDiligenceOn());
        }
        if (icReviewOn.isBefore(loanDecision.getReviewApplicationOn())) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.prepare.and.sign.contract.date.should.be.after.review.application.date",
                    "Approve Prepare And Sign Contract on date" + icReviewOn + " should be after Loan Review Application Approved date "
                            + loanDecision.getReviewApplicationOn());
        }
        // Collateral Review date should not be before loan submission date
        if (icReviewOn.isBefore(loan.getSubmittedOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.prepare.and.sign.contract.date.should.be.after.submission.date",
                    "Approve Prepare And Sign Contract on date " + icReviewOn + " should be after Loan submission date "
                            + loan.getSubmittedOnDate());
        }

        if (!loan.status().isSubmittedAndPendingApproval()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.current.status.is.invalid",
                    "Loan Account current status is invalid. Expected" + loan.status().getCode() + " but found " + loan.status().getCode());
        }

        reconcilePrepareAndSignLoanState(loan, loanDecision);
        if (!loan.getLoanDecisionState().equals(loanDecision.getLoanDecisionState())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.decision.state.does.not.reconcile",
                    "Loan Account Decision state Does not reconcile . Operation is terminated");
        }
    }

    /**
     * Writes the completed stage onto both copies, and the pending stage onto the decision record.
     * The two copies stay equal until Prepare and Sign moves both of them to 1900.
     */
    public void placeCompletedDecisionStage(final Loan loan, final LoanDecision loanDecision, final Integer completedStage,
            final Integer nextStage) {
        if (loanDecision != null) {
            loanDecision.setLoanDecisionState(completedStage);
            if (nextStage != null) {
                loanDecision.setNextLoanIcReviewDecisionState(nextStage);
            }
        }
        if (loan != null) {
            loan.setLoanDecisionState(completedStage);
        }
    }

    /**
     * Prepare and Sign can run only while both copies are still on the completed IC stage. A signed contract is already
     * at Prepare and Sign, so both copies are restored to 1900. An unsigned contract that has one copy at 1900 is put
     * back on the completed IC stage, which is the stage the loan copy uses for approval.
     */
    private void reconcilePrepareAndSignLoanState(Loan loan, LoanDecision loanDecision) {
        if (Boolean.TRUE.equals(loanDecision.getPrepareAndSignContractSigned())) {
            restoreSignedContractStageAfterUndoApproval(loan);
            return;
        }
        final Integer loanState = loan.getLoanDecisionState();
        final Integer decisionState = loanDecision.getLoanDecisionState();
        if (loanState == null || decisionState == null || loanState.equals(decisionState)) {
            return;
        }
        final Integer prepareAndSign = LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue();
        if (!prepareAndSign.equals(loanDecision.getNextLoanIcReviewDecisionState())) {
            return;
        }
        final Integer completedStage = completedStageBeforeContract(loanState, decisionState);
        if (completedStage == null) {
            return;
        }
        placeCompletedDecisionStage(loan, loanDecision, completedStage, prepareAndSign);
        this.loanDecisionRepository.save(loanDecision);
    }

    private Integer completedStageBeforeContract(final Integer loanState, final Integer decisionState) {
        if (isCompletedStageBeforeContract(loanState)) {
            return loanState;
        }
        if (isCompletedStageBeforeContract(decisionState)) {
            return decisionState;
        }
        return null;
    }

    private boolean isCompletedStageBeforeContract(final Integer stage) {
        if (stage == null) {
            return false;
        }
        if (stage.equals(LoanDecisionState.REVIEW_APPLICATION.getValue()) || stage.equals(LoanDecisionState.DUE_DILIGENCE.getValue())
                || stage.equals(LoanDecisionState.COLLATERAL_REVIEW.getValue())) {
            return true;
        }
        return stage >= LoanDecisionState.IC_REVIEW_LEVEL_ONE.getValue()
                && stage < LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue();
    }

    /**
     * Undo approval returns a signed contract to Submitted and pending approval. Both stage copies have to stay on
     * Prepare and Sign, otherwise the loan is offered for contract signing again and that submit is rejected.
     */
    public void restoreSignedContractStageAfterUndoApproval(Loan loan) {
        if (loan == null || loan.getId() == null || !isExtendLoanLifeCycleConfig()) {
            return;
        }
        final LoanDecision loanDecision = this.loanDecisionRepository.findLoanDecisionByLoanId(loan.getId());
        if (loanDecision == null || !Boolean.TRUE.equals(loanDecision.getPrepareAndSignContractSigned())) {
            return;
        }
        final Integer prepareAndSign = LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue();
        if (prepareAndSign.equals(loan.getLoanDecisionState()) && prepareAndSign.equals(loanDecision.getLoanDecisionState())
                && prepareAndSign.equals(loanDecision.getNextLoanIcReviewDecisionState())) {
            return;
        }
        loan.setLoanDecisionState(prepareAndSign);
        loanDecision.setLoanDecisionState(prepareAndSign);
        loanDecision.setNextLoanIcReviewDecisionState(prepareAndSign);
        this.loanDecisionRepository.save(loanDecision);
    }

    private void generateTheNextIcReviewStageFive(BigDecimal dueDiligenceRecommendedAmount, BigDecimal nextStageMatrixMaxAmount,
            Integer numberOfRepayment, Integer nextStageMatrixMinTerm, Integer nextStageMatrixMaxTerm, LoanDecision loanDecision,
            LoanDecisionState nextStageIcReview, BigDecimal currentStageMaximumLoanAmount) {

        if ((dueDiligenceRecommendedAmount.compareTo(currentStageMaximumLoanAmount) > 0
                && (dueDiligenceRecommendedAmount.compareTo(nextStageMatrixMaxAmount) <= 0))
                && (numberOfRepayment > nextStageMatrixMinTerm && numberOfRepayment <= nextStageMatrixMaxTerm)) {
            loanDecision.setNextLoanIcReviewDecisionState(nextStageIcReview.getValue());
        } else {
            loanDecision.setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        }
    }

    private void generateTheNextIcReviewStage(BigDecimal dueDiligenceRecommendedAmount, BigDecimal nextStageMatrixMaxAmount,
            Integer numberOfRepayment, Integer nextStageMatrixMinTerm, Integer nextStageMatrixMaxTerm, LoanDecision loanDecision,
            LoanDecisionState nextStageIcReview, BigDecimal currentStageMaximumLoanAmount) {

        if ((dueDiligenceRecommendedAmount.compareTo(currentStageMaximumLoanAmount.add(BigDecimal.ONE)) >= 0
                && (dueDiligenceRecommendedAmount.compareTo(nextStageMatrixMaxAmount) <= 0
                        || dueDiligenceRecommendedAmount.compareTo(nextStageMatrixMaxAmount) > 0))
                && (numberOfRepayment > nextStageMatrixMinTerm && numberOfRepayment <= nextStageMatrixMaxTerm)) {
            loanDecision.setNextLoanIcReviewDecisionState(nextStageIcReview.getValue());
        } else {
            loanDecision.setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        }
    }

    /**
     * Dynamic version of generateTheNextIcReviewStageFive that accepts the actual decision state value
     * instead of LoanDecisionState enum. This is needed for dynamic IC review levels (6+) where
     * the enum's getValue() would incorrectly return 1800 instead of the actual value like 1801.
     */
    private void generateTheNextIcReviewStageFiveDynamic(BigDecimal dueDiligenceRecommendedAmount, BigDecimal nextStageMatrixMaxAmount,
            Integer numberOfRepayment, Integer nextStageMatrixMinTerm, Integer nextStageMatrixMaxTerm, LoanDecision loanDecision,
            Integer nextStageDecisionStateValue, BigDecimal currentStageMaximumLoanAmount) {

        if ((dueDiligenceRecommendedAmount.compareTo(currentStageMaximumLoanAmount) > 0
                && (dueDiligenceRecommendedAmount.compareTo(nextStageMatrixMaxAmount) <= 0))
                && (numberOfRepayment > nextStageMatrixMinTerm && numberOfRepayment <= nextStageMatrixMaxTerm)) {
            loanDecision.setNextLoanIcReviewDecisionState(nextStageDecisionStateValue);
        } else {
            loanDecision.setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        }
    }

    /**
     * Dynamic version of generateTheNextIcReviewStage that accepts the actual decision state value
     * instead of LoanDecisionState enum. This is needed for dynamic IC review levels (6+) where
     * the enum's getValue() would incorrectly return 1800 instead of the actual value like 1801.
     */
    private void generateTheNextIcReviewStageDynamic(BigDecimal dueDiligenceRecommendedAmount, BigDecimal nextStageMatrixMaxAmount,
            Integer numberOfRepayment, Integer nextStageMatrixMinTerm, Integer nextStageMatrixMaxTerm, LoanDecision loanDecision,
            Integer nextStageDecisionStateValue, BigDecimal currentStageMaximumLoanAmount) {

        if ((dueDiligenceRecommendedAmount.compareTo(currentStageMaximumLoanAmount.add(BigDecimal.ONE)) >= 0
                && (dueDiligenceRecommendedAmount.compareTo(nextStageMatrixMaxAmount) <= 0
                        || dueDiligenceRecommendedAmount.compareTo(nextStageMatrixMaxAmount) > 0))
                && (numberOfRepayment > nextStageMatrixMinTerm && numberOfRepayment <= nextStageMatrixMaxTerm)) {
            loanDecision.setNextLoanIcReviewDecisionState(nextStageDecisionStateValue);
        } else {
            loanDecision.setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        }
    }

    /**
     * Overloaded method that accepts the level number directly.
     * This should be used for dynamic IC review levels (6+) to avoid the lossy conversion
     * through LoanDecisionState.fromInt() which maps 1801-1899 back to IC_REVIEW_LEVEL_FIVE (1800).
     */
    public void determineTheNextDecisionStage(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, Integer currentLevelNumber, BigDecimal dueDiligenceRecommendedAmount) {

        if (currentLevelNumber != null) {
            determineTheNextDecisionStageDynamic(loan, loanDecision, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                    currentLevelNumber, dueDiligenceRecommendedAmount);
        }
    }

    public void determineTheNextDecisionStage(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, LoanDecisionState currentStage, BigDecimal dueDiligenceRecommendedAmount) {

        // Try dynamic determination first for any IC review level
        Integer levelNumber = currentStage.getIcReviewLevelNumber();
        if (levelNumber != null) {
            determineTheNextDecisionStageDynamic(loan, loanDecision, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                    levelNumber, dueDiligenceRecommendedAmount);
            return;
        }

        // Fallback to legacy switch for backward compatibility (should not reach here for IC review levels)
        switch (currentStage) {
            case IC_REVIEW_LEVEL_ONE:
                determineTheNextDecisionStateAfterLevelOne(loan, loanDecision, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_TWO:
                determineTheNextDecisionStateAfterLevelTwo(loan, loanDecision, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_THREE:
                determineTheNextDecisionStateAfterLevelThree(loan, loanDecision, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            case IC_REVIEW_LEVEL_FOUR:
                determineTheNextDecisionStateAfterLevelFour(loan, loanDecision, approvalMatrix, isLoanFirstCycle, isLoanUnsecure,
                        dueDiligenceRecommendedAmount);
            break;
            default:
                throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.decision.stage",
                        String.format("Invalid Loan Stage detected [%s]", currentStage));
        }

    }

    /**
     * Dynamic method to determine the next decision stage for any IC review level (1, 2, 3, 4, 5, 6, 7, ...).
     * This method queries the m_ic_review_level_config and m_loan_approval_matrix_level tables to determine
     * if the loan qualifies for the next level or should proceed to contract signing.
     */
    private void determineTheNextDecisionStageDynamic(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, Integer currentLevelNumber, BigDecimal dueDiligenceRecommendedAmount) {

        // Get all active IC review levels ordered by display order
        List<IcReviewLevelConfig> allLevels = icReviewLevelConfigRepository.findAllActiveOrderByDisplayOrder();

        // Find the next level
        IcReviewLevelConfig nextLevel = null;
        for (int i = 0; i < allLevels.size(); i++) {
            if (allLevels.get(i).getLevelNumber().equals(currentLevelNumber) && i + 1 < allLevels.size()) {
                nextLevel = allLevels.get(i + 1);
                break;
            }
        }

        // If no next level exists, go to PREPARE_AND_SIGN_CONTRACT
        if (nextLevel == null) {
            loanDecision.setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
            log.debug("Loan {} at level {} - no next level found, proceeding to PREPARE_AND_SIGN_CONTRACT",
                    loan.getId(), currentLevelNumber);
            return;
        }

        // Get the current level's max amount
        LoanApprovalMatrixLevel currentMatrixLevel = loanApprovalMatrixLevelRepository.findByApprovalMatrixIdAndLevelNumber(
                approvalMatrix.getId(), currentLevelNumber);

        // Get the next level's criteria
        LoanApprovalMatrixLevel nextMatrixLevel = loanApprovalMatrixLevelRepository.findByApprovalMatrixIdAndLevelNumber(
                approvalMatrix.getId(), nextLevel.getLevelNumber());

        if (currentMatrixLevel == null || nextMatrixLevel == null) {
            // If matrix levels are not configured, default to PREPARE_AND_SIGN_CONTRACT
            loanDecision.setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
            log.warn("Loan {} - approval matrix levels not configured for current level {} or next level {}, proceeding to PREPARE_AND_SIGN_CONTRACT",
                    loan.getId(), currentLevelNumber, nextLevel.getLevelNumber());
            return;
        }

        // Determine which criteria to use based on loan type
        BigDecimal currentStageMaxAmount;
        BigDecimal nextStageMaxAmount;
        Integer nextStageMinTerm;
        Integer nextStageMaxTerm;

        if (isLoanFirstCycle && isLoanUnsecure) {
            currentStageMaxAmount = currentMatrixLevel.getUnsecuredFirstCycleMaxAmount();
            nextStageMaxAmount = nextMatrixLevel.getUnsecuredFirstCycleMaxAmount();
            nextStageMinTerm = nextMatrixLevel.getUnsecuredFirstCycleMinTerm();
            nextStageMaxTerm = nextMatrixLevel.getUnsecuredFirstCycleMaxTerm();
        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            currentStageMaxAmount = currentMatrixLevel.getUnsecuredSecondCycleMaxAmount();
            nextStageMaxAmount = nextMatrixLevel.getUnsecuredSecondCycleMaxAmount();
            nextStageMinTerm = nextMatrixLevel.getUnsecuredSecondCycleMinTerm();
            nextStageMaxTerm = nextMatrixLevel.getUnsecuredSecondCycleMaxTerm();
        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            currentStageMaxAmount = currentMatrixLevel.getSecuredFirstCycleMaxAmount();
            nextStageMaxAmount = nextMatrixLevel.getSecuredFirstCycleMaxAmount();
            nextStageMinTerm = nextMatrixLevel.getSecuredFirstCycleMinTerm();
            nextStageMaxTerm = nextMatrixLevel.getSecuredFirstCycleMaxTerm();
        } else {
            currentStageMaxAmount = currentMatrixLevel.getSecuredSecondCycleMaxAmount();
            nextStageMaxAmount = nextMatrixLevel.getSecuredSecondCycleMaxAmount();
            nextStageMinTerm = nextMatrixLevel.getSecuredSecondCycleMinTerm();
            nextStageMaxTerm = nextMatrixLevel.getSecuredSecondCycleMaxTerm();
        }

        // Check if this is the last level
        Integer maxLevel = dynamicIcReviewLevelHelper.getMaxIcReviewLevel();
        boolean isLastLevel = maxLevel != null && nextLevel.getLevelNumber().equals(maxLevel);

        // Determine next stage based on loan amount and terms
        // IMPORTANT: Use the actual decision state value from the database (e.g., 1801 for Level 6)
        // rather than LoanDecisionState enum which maps dynamic levels (1801-1899) back to IC_REVIEW_LEVEL_FIVE (1800)
        Integer nextDecisionStateValue = nextLevel.getDecisionStateValue();

        if (isLastLevel) {
            // Last level uses different logic (similar to level 5)
            generateTheNextIcReviewStageFiveDynamic(dueDiligenceRecommendedAmount, nextStageMaxAmount,
                    loan.getNumberOfRepayments(), nextStageMinTerm, nextStageMaxTerm, loanDecision,
                    nextDecisionStateValue, currentStageMaxAmount);
        } else {
            // Middle levels use standard logic
            generateTheNextIcReviewStageDynamic(dueDiligenceRecommendedAmount, nextStageMaxAmount,
                    loan.getNumberOfRepayments(), nextStageMinTerm, nextStageMaxTerm, loanDecision,
                    nextDecisionStateValue, currentStageMaxAmount);
        }

        log.debug("Loan {} at level {} - determined next stage: {}", loan.getId(), currentLevelNumber,
                loanDecision.getNextLoanIcReviewDecisionState());
    }

    private void determineTheNextDecisionStateAfterLevelOne(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        LoanDecisionState expectedNextIcReviewStage = LoanDecisionState.IC_REVIEW_LEVEL_TWO;
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelTwoUnsecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelTwoUnsecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelTwoUnsecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelOneUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelTwoUnsecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelTwoUnsecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelTwoUnsecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelOneUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelTwoSecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelTwoSecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelTwoSecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelOneSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelTwoSecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelTwoSecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelTwoSecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelOneSecuredSecondCycleMaxAmount());

        } else {
            throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.decision.engine.can.not.determine.the.next.decision.state",
                    "The Loan Decision Engine can not determine the next Decision State .");
        }
    }

    private void determineTheNextDecisionStateAfterLevelTwo(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        LoanDecisionState expectedNextIcReviewStage = LoanDecisionState.IC_REVIEW_LEVEL_THREE;
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelThreeUnsecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelThreeUnsecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelThreeUnsecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelTwoUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelThreeUnsecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelThreeUnsecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelThreeUnsecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelTwoUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelThreeSecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelThreeSecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelThreeSecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelTwoSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelThreeSecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelThreeSecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelThreeSecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelTwoSecuredSecondCycleMaxAmount());

        } else {
            throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.decision.engine.can.not.determine.the.next.decision.state",
                    "The Loan Decision Engine can not determine the next Decision State .");
        }
    }

    private void determineTheNextDecisionStateAfterLevelThree(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        LoanDecisionState expectedNextIcReviewStage = LoanDecisionState.IC_REVIEW_LEVEL_FOUR;
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFourUnsecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFourUnsecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelFourUnsecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelThreeUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFourUnsecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFourUnsecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelFourUnsecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelThreeUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFourSecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFourSecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelFourSecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelThreeSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            generateTheNextIcReviewStage(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFourSecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFourSecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelFourSecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelThreeSecuredSecondCycleMaxAmount());

        } else {
            throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.decision.engine.can.not.determine.the.next.decision.state",
                    "The Loan Decision Engine can not determine the next Decision State .");
        }
    }

    private void determineTheNextDecisionStateAfterLevelFour(Loan loan, LoanDecision loanDecision, LoanApprovalMatrix approvalMatrix,
            Boolean isLoanFirstCycle, Boolean isLoanUnsecure, BigDecimal dueDiligenceRecommendedAmount) {
        LoanDecisionState expectedNextIcReviewStage = LoanDecisionState.IC_REVIEW_LEVEL_FIVE;
        if (isLoanFirstCycle && isLoanUnsecure) {
            // Loan is FirstCycle and Unsecure
            generateTheNextIcReviewStageFive(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFiveUnsecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFiveUnsecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelFiveUnsecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelFourUnsecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && isLoanUnsecure) {
            // Loan is (Second cycle or plus) and Unsecure
            generateTheNextIcReviewStageFive(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFiveUnsecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFiveUnsecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelFiveUnsecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelFourUnsecuredSecondCycleMaxAmount());

        } else if (isLoanFirstCycle && !isLoanUnsecure) {
            // First Cycle and secured Loan
            generateTheNextIcReviewStageFive(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFiveSecuredFirstCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFiveSecuredFirstCycleMinTerm(),
                    approvalMatrix.getLevelFiveSecuredFirstCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelFourSecuredFirstCycleMaxAmount());

        } else if (!isLoanFirstCycle && !isLoanUnsecure) {
            // Second Cycle or plus and secured
            generateTheNextIcReviewStageFive(dueDiligenceRecommendedAmount, approvalMatrix.getLevelFiveSecuredSecondCycleMaxAmount(),
                    loan.getNumberOfRepayments(), approvalMatrix.getLevelFiveSecuredSecondCycleMinTerm(),
                    approvalMatrix.getLevelFiveSecuredSecondCycleMaxTerm(), loanDecision, expectedNextIcReviewStage,
                    approvalMatrix.getLevelFourSecuredSecondCycleMaxAmount());

        } else {
            throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.decision.engine.can.not.determine.the.next.decision.state",
                    "The Loan Decision Engine can not determine the next Decision State .");
        }
    }

    public GlobalConfigurationPropertyData getExtendLoanLifeCycleConfig() {
        final GlobalConfigurationPropertyData extendLoanLifeCycleConfig = this.configurationReadPlatformService
                .retrieveGlobalConfiguration(LoanApprovalMatrixConstants.ADD_MORE_STAGES_TO_A_LOAN_LIFE_CYCLE);
        return extendLoanLifeCycleConfig;
    }

    public void checkClientOrGroupActive(final Loan loan) {
        final Client client = loan.client();
        if (client != null) {
            if (client.isNotActive()) {
                throw new ClientNotActiveException(client.getId());
            }
        }
        final Group group = loan.group();
        if (group != null) {
            if (group.isNotActive()) {
                throw new GroupNotActiveException(group.getId());
            }
        }
    }

    public void validateLoanDisbursementDataWithMeetingDate(Loan loan) {
        Boolean isSkipRepaymentOnFirstMonth = false;
        Integer numberOfDays = 0;
        // validate expected disbursement date against meeting date
        if (loan.isSyncDisbursementWithMeeting() && (loan.isGroupLoan() || loan.isJLGLoan())) {
            final CalendarInstance calendarInstance = this.calendarInstanceRepository.findCalendarInstaneByEntityId(loan.getId(),
                    CalendarEntityType.LOANS.getValue());
            Calendar calendar = null;
            if (calendarInstance != null) {
                calendar = calendarInstance.getCalendar();
            }

            boolean isSkipRepaymentOnFirstMonthEnabled = this.configurationDomainService.isSkippingMeetingOnFirstDayOfMonthEnabled();
            if (isSkipRepaymentOnFirstMonthEnabled) {
                isSkipRepaymentOnFirstMonth = this.loanUtilService.isLoanRepaymentsSyncWithMeeting(loan.group(), calendar);
                if (isSkipRepaymentOnFirstMonth) {
                    numberOfDays = configurationDomainService.retreivePeroidInNumberOfDaysForSkipMeetingDate().intValue();
                }
            }
            this.loanScheduleAssembler.validateDisbursementDateWithMeetingDates(loan.getDisbursementDate(), calendar,
                    isSkipRepaymentOnFirstMonth, numberOfDays);
        }
    }

    public void validateLoanTopUp(Loan loan) {
        if (loan.isTopup() && loan.getClientId() != null) {
            final Long loanIdToClose = loan.getTopupLoanDetails().getLoanIdToClose();
            final Loan loanToClose = this.loanRepositoryWrapper.findNonClosedLoanThatBelongsToClient(loanIdToClose, loan.getClientId());
            if (loanToClose == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.to.be.closed.with.top-up.is.not.active",
                        "Loan to be closed with this top-up is not active.");
            }

            final LocalDate lastUserTransactionOnLoanToClose = loanToClose.getLastUserTransactionDate();
            if (loan.getDisbursementDate().isBefore(lastUserTransactionOnLoanToClose)) {
                throw new GeneralPlatformDomainRuleException(
                        "error.msg.loan.disbursal.date.should.be.after.last.transaction.date.of.loan.to.be.closed",
                        "Disbursal date of this loan application " + loan.getDisbursementDate()
                                + " should be after last transaction date of loan to be closed " + lastUserTransactionOnLoanToClose);
            }
            BigDecimal loanOutstanding = this.loanReadPlatformService
                    .retrieveLoanPrePaymentTemplate(LoanTransactionType.REPAYMENT, loanIdToClose, loan.getDisbursementDate())
                    .getAmount();
            if (loanOutstanding.compareTo(loan.getPrincpal().getAmount()) > 0) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.amount.less.than.outstanding.of.loan.to.be.closed",
                        "Topup loan amount should be greater than outstanding amount of loan to be closed.");
            }
            BigDecimal netDisbursalAmount = loan.getApprovedPrincipal().subtract(loanOutstanding);
            loan.adjustNetDisbursalAmount(netDisbursalAmount);
        }
    }

    public Boolean isLoanFirstCycle(List<Loan> loanIndividualCounter) {
        return CollectionUtils.isEmpty(loanIndividualCounter);
    }

    public Boolean isLoanUnSecure(Loan loan) {
        List<LoanCollateralManagement> collateralManagementList = loanCollateralManagementRepository.findByLoan(loan);
        return CollectionUtils.isEmpty(collateralManagementList);
    }

    public List<Loan> getLoanCounter(Loan loan) {
        List<Loan> loanIndividualCounter;
        if (loan.isIndividualLoan() || loan.isJLGLoan() || loan.isGLIMLoan()) {
            // Validate Individual Loan Cycle . . .
            loanIndividualCounter = this.loanRepositoryWrapper.findLoanCounterByClientId(loan.getClientId());
        } else if (loan.isGroupLoan()) {
            loanIndividualCounter = this.loanRepositoryWrapper.findLoanCounterByGroupId(loan.getGroupId());
        } else {
            // Throw Not Support Loan Type
            throw new GeneralPlatformDomainRuleException("error.msg.invalid.loan.type.not.supported.for.Ic.Review",
                    String.format("This Loan Type [ %s ] , is not supported for IC Review Operations .", loan.getLoanType()));
        }
        return loanIndividualCounter;
    }

    public BigDecimal getMaxLoanAmountFromCashFlow(Loan loan) {
        final LoanCashFlowReport loanCashFlowReport = this.loanReadPlatformService.retrieveCashFlowReport(loan.getId());
        if (loanCashFlowReport == null || loanCashFlowReport.getNetCashFlowData() == null) {
            return BigDecimal.ZERO;
        }
        final LoanNetCashFlowData loanNetCashFlowData = loanCashFlowReport.getNetCashFlowData();
        final List<LoanCashFlowProjectionData> loanCashFlowProjectionData = loanCashFlowReport.getCashFlowProjectionDataList();
        final int projectionSize = loanCashFlowProjectionData == null ? 0 : loanCashFlowProjectionData.size();
        final BigDecimal month0 = loanNetCashFlowData.getMonth0();
        if (month0 == null || projectionSize <= 0) {
            return BigDecimal.ZERO;
        }
        final LoanProduct loanProduct = loan.getLoanProduct();
        final BigDecimal allowableDSCR = loanProduct == null || loanProduct.getAllowableDSCR() == null ? BigDecimal.ZERO
                : loanProduct.getAllowableDSCR();
        // Use half the projection horizon (decimal division — integer /2 made size 1 always return 0).
        return allowableDSCR.multiply(month0).multiply(BigDecimal.valueOf(projectionSize).divide(BigDecimal.valueOf(2), 8, java.math.RoundingMode.HALF_UP));
    }
}
