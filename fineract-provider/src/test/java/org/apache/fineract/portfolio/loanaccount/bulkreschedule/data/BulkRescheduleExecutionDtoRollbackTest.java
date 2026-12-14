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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import javax.persistence.EntityManager;
import javax.persistence.LockModeType;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution.BulkRescheduleExecutionStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleExecutionRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.BulkRescheduleExecutionService;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.OfficeHierarchyService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class BulkRescheduleExecutionDtoRollbackTest {

    @Mock
    private BulkRescheduleExecutionRepository executionRepository;
    @Mock
    private BulkRescheduleResultRepository resultRepository;
    @Mock
    private EntityManager entityManager;
    @Mock
    private OfficeHierarchyService officeHierarchyService;
    @Mock
    private PlatformSecurityContext securityContext;
    @Mock
    private AppUser approver;
    @InjectMocks
    private BulkRescheduleExecutionService executionService;

    @BeforeEach
    void injectEntityManager() {
        ReflectionTestUtils.setField(executionService, "entityManager", entityManager);
    }

    @ParameterizedTest
    @CsvSource({ "COMPLETED, 5, 0, true", "COMPLETED, 0, 0, false", "COMPLETED, 5, 1, false", "PARTIAL_SUCCESS, 3, 0, true",
            "PARTIAL_SUCCESS, 0, 0, false", "PARTIAL_SUCCESS, 3, 1, false", "EXECUTING, 3, 0, false", "ROLLING_BACK, 3, 0, false",
            "ROLLED_BACK, 0, 0, false" })
    void availabilityUsesLiveResults(final BulkRescheduleExecutionStatus status, final long succeeded, final long remaining,
            final boolean expected) {
        final BulkRescheduleExecution execution = execution(status);
        if (status == BulkRescheduleExecutionStatus.COMPLETED || status == BulkRescheduleExecutionStatus.PARTIAL_SUCCESS) {
            when(resultRepository.countByExecutionIdAndStatus(7L, BulkRescheduleResultStatus.SUCCEEDED)).thenReturn(succeeded);
            when(resultRepository.countByExecutionIdAndStatus(7L, BulkRescheduleResultStatus.PREVIEW_MATCHED)).thenReturn(remaining);
        }

        final BulkRescheduleExecutionDto dto = BulkRescheduleExecutionDto.toExecutionDto(execution, "Kenya",
                executionService.isRollbackAvailable(execution));

        assertThat(dto.getRollbackAvailable()).isEqualTo(expected);
    }

    @Test
    void rollbackCommandRefusesCompletedExecutionWithZeroSuccessfulResults() {
        final BulkRescheduleExecution execution = execution(BulkRescheduleExecutionStatus.COMPLETED);
        when(entityManager.find(BulkRescheduleExecution.class, 7L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(execution);
        when(securityContext.authenticatedUser()).thenReturn(approver);
        when(officeHierarchyService.validateUserAccessToOffice(approver, 2L)).thenReturn(true);

        assertThatThrownBy(() -> executionService.startRollback(7L, "Restore original schedule"))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("at least one successful update");
        assertThat(execution.getStatus()).isEqualTo(BulkRescheduleExecutionStatus.COMPLETED);
        verifyNoInteractions(executionRepository);
    }

    private static BulkRescheduleExecution execution(final BulkRescheduleExecutionStatus status) {
        final BulkRescheduleExecution execution = new BulkRescheduleExecution();
        ReflectionTestUtils.setField(execution, "id", 7L);
        execution.setOfficeId(2L);
        execution.setStatus(status);
        execution.setTotalLoansFound(10);
        execution.setTotalSucceeded(5);
        return execution;
    }
}
