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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.loanaccount.domain.IcReviewLevelConfigRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrixLevelRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCollateralManagementRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecision;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionState;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleAssembler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoanDecisionStateUtilServicePrepareAndSignValidationTest {

    private LoanDecisionRepository loanDecisionRepository;
    private LoanDecisionStateUtilService service;

    @BeforeEach
    void setUp() {
        this.loanDecisionRepository = mock(LoanDecisionRepository.class);
        final ConfigurationReadPlatformService configurationReadPlatformService = mock(ConfigurationReadPlatformService.class);
        this.service = new LoanDecisionStateUtilService(configurationReadPlatformService, loanDecisionRepository,
                mock(CalendarInstanceRepository.class), mock(ConfigurationDomainService.class), mock(LoanUtilService.class),
                mock(LoanScheduleAssembler.class), mock(LoanRepositoryWrapper.class), mock(LoanReadPlatformService.class),
                mock(LoanCollateralManagementRepository.class), mock(DynamicIcReviewLevelHelper.class),
                mock(IcReviewLevelConfigRepository.class), mock(LoanApprovalMatrixLevelRepository.class));

        final org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData extendConfig = mock(
                org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData.class);
        when(extendConfig.isEnabled()).thenReturn(true);
        when(configurationReadPlatformService.retrieveGlobalConfiguration("Add-More-Stages-To-A-Loan-Life-Cycle"))
                .thenReturn(extendConfig);
    }

    @Test
    void prepareAndSignUsesDecisionStageWhenLoanCopyIsStillPrepareAndSign() {
        final AtomicInteger loanState = new AtomicInteger(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        final Loan loan = pendingLoan(loanState);
        final LoanDecision decision = contractDecision(LoanDecisionState.IC_REVIEW_LEVEL_THREE.getValue());

        assertDoesNotThrow(() -> service.validatePrepareAndSignContractBusinessRule(contractCommand(), loan, decision));
        assertEquals(LoanDecisionState.IC_REVIEW_LEVEL_THREE.getValue(), loanState.get());
    }

    @Test
    void prepareAndSignStillRejectsWhenNeitherCopyIsPrepareAndSign() {
        final AtomicInteger loanState = new AtomicInteger(LoanDecisionState.IC_REVIEW_LEVEL_ONE.getValue());
        final Loan loan = pendingLoan(loanState);
        final LoanDecision decision = contractDecision(LoanDecisionState.IC_REVIEW_LEVEL_THREE.getValue());

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.validatePrepareAndSignContractBusinessRule(contractCommand(), loan, decision));
        assertEquals("error.msg.loan.decision.state.does.not.reconcile", exception.getGlobalisationMessageCode());
        assertEquals(LoanDecisionState.IC_REVIEW_LEVEL_ONE.getValue(), loanState.get());
    }

    @Test
    void undoApprovalRestoresSignedContractOnBothCopies() {
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(99L);
        when(loan.getLoanDecisionState()).thenReturn(LoanDecisionState.IC_REVIEW_LEVEL_THREE.getValue());

        final LoanDecision decision = mock(LoanDecision.class);
        when(decision.getPrepareAndSignContractSigned()).thenReturn(true);
        when(decision.getLoanDecisionState()).thenReturn(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        when(decision.getNextLoanIcReviewDecisionState()).thenReturn(LoanDecisionState.IC_REVIEW_LEVEL_THREE.getValue());
        when(loanDecisionRepository.findLoanDecisionByLoanId(99L)).thenReturn(decision);

        service.restoreSignedContractStageAfterUndoApproval(loan);

        verify(loan).setLoanDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        verify(decision).setLoanDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        verify(decision).setNextLoanIcReviewDecisionState(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        verify(loanDecisionRepository).save(decision);
    }

    @Test
    void undoApprovalLeavesAnUnsignedContractAlone() {
        final Loan loan = mock(Loan.class);
        when(loan.getId()).thenReturn(99L);
        final LoanDecision decision = mock(LoanDecision.class);
        when(decision.getPrepareAndSignContractSigned()).thenReturn(false);
        when(loanDecisionRepository.findLoanDecisionByLoanId(99L)).thenReturn(decision);

        service.restoreSignedContractStageAfterUndoApproval(loan);

        verify(loan, never()).setLoanDecisionState(any());
        verify(loanDecisionRepository, never()).save(any());
    }

    private Loan pendingLoan(final AtomicInteger loanState) {
        final Loan loan = mock(Loan.class);
        when(loan.getLoanDecisionState()).thenAnswer(invocation -> loanState.get());
        doAnswer(invocation -> {
            loanState.set(invocation.getArgument(0));
            return null;
        }).when(loan).setLoanDecisionState(any());
        when(loan.client()).thenReturn(null);
        when(loan.group()).thenReturn(null);
        when(loan.isSyncDisbursementWithMeeting()).thenReturn(false);
        when(loan.isTopup()).thenReturn(false);
        when(loan.getSubmittedOnDate()).thenReturn(LocalDate.of(2026, 10, 1));
        when(loan.status()).thenReturn(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL);
        return loan;
    }

    private static LoanDecision contractDecision(final Integer decisionState) {
        final LoanDecision decision = mock(LoanDecision.class);
        when(decision.getLoanDecisionState()).thenReturn(decisionState);
        when(decision.getNextLoanIcReviewDecisionState()).thenReturn(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue());
        when(decision.getDueDiligenceOn()).thenReturn(LocalDate.of(2026, 10, 2));
        when(decision.getReviewApplicationOn()).thenReturn(LocalDate.of(2026, 10, 1));
        return decision;
    }

    private static JsonCommand contractCommand() {
        final String json = "{\"icReviewOn\":\"27 November 2026\",\"dateFormat\":\"dd MMMM yyyy\",\"locale\":\"en\"}";
        return JsonCommand.from(json, JsonParser.parseString(json), new FromJsonHelper(), null, null, null, null, null, null, null, null,
                null, null, null, null);
    }
}
