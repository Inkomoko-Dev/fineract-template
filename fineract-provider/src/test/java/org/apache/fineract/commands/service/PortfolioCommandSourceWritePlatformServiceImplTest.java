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
package org.apache.fineract.commands.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.commands.domain.CommandSourceRepository;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.jobs.service.SchedulerJobRunnerReadService;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PortfolioCommandSourceWritePlatformServiceImplTest {

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private CommandSourceRepository commandSourceRepository;
    @Mock
    private FromJsonHelper fromApiJsonHelper;
    @Mock
    private CommandProcessingService processAndLogCommandService;
    @Mock
    private SchedulerJobRunnerReadService schedulerJobRunnerReadService;
    @Mock
    private MakerCheckerNotificationService notificationService;
    @Mock
    private PartialWriteOffMakerCheckerPolicy policy;
    @Mock
    private CommandSource commandSource;
    @Mock
    private AppUser makerAndChecker;
    @InjectMocks
    private PortfolioCommandSourceWritePlatformServiceImpl service;

    @Test
    void sameUserCanStillApproveAnUnrelatedMakerCheckerCommand() {
        givenPendingCommand();
        when(commandSource.getPermissionCode()).thenReturn("WRITEOFF_LOAN");
        when(commandSource.getActionName()).thenReturn("WRITEOFF");
        when(commandSource.getEntityName()).thenReturn("LOAN");
        lenient().when(commandSource.getMaker()).thenReturn(makerAndChecker);
        lenient().when(makerAndChecker.getId()).thenReturn(2L);

        service.approveEntry(1L, null);

        verify(makerAndChecker).validateHasCheckerPermissionTo("WRITEOFF_LOAN");
        verify(processAndLogCommandService).processAndLogCommand(any(), any(), eq(true));
    }

    @Test
    void explicitSeniorPermissionIsSufficientForHighValueApproval() {
        givenHighValuePartialWriteOff();
        when(commandSource.getActionName()).thenReturn("PARTIALWRITEOFF");
        when(commandSource.getEntityName()).thenReturn("LOAN");
        when(makerAndChecker.hasSpecificPermissionTo(PartialWriteOffMakerCheckerPolicy.SENIOR_CHECKER_PERMISSION)).thenReturn(true);

        service.approveEntry(1L, null);

        verify(makerAndChecker, never()).validateHasCheckerPermissionTo(any());
        verify(processAndLogCommandService).processAndLogCommand(any(), any(), eq(true));
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void highValueDecisionRequiresExplicitSeniorPermission(final boolean approve) {
        givenHighValuePartialWriteOff();

        assertThrows(NoAuthorizationException.class, () -> {
            if (approve) {
                service.approveEntry(1L, null);
            } else {
                service.rejectEntry(1L, null);
            }
        });
        verify(makerAndChecker).hasSpecificPermissionTo(PartialWriteOffMakerCheckerPolicy.SENIOR_CHECKER_PERMISSION);
    }

    private void givenHighValuePartialWriteOff() {
        givenPendingCommand();
        when(policy.isPartialWriteOffCommand(commandSource)).thenReturn(true);
        when(policy.requiresSeniorCheckerFor(commandSource)).thenReturn(true);
    }

    private void givenPendingCommand() {
        when(commandSourceRepository.findById(1L)).thenReturn(Optional.of(commandSource));
        when(commandSource.isMarkedAsAwaitingApproval()).thenReturn(true);
        when(context.authenticatedUser()).thenReturn(makerAndChecker);
    }
}
