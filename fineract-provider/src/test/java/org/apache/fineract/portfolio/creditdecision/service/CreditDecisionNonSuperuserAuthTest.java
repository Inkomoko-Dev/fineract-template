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
package org.apache.fineract.portfolio.creditdecision.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.commands.domain.CommandSourceRepository;
import org.apache.fineract.commands.service.CommandProcessingService;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies CGLT-886: non-superuser approvers with APPROVE_CREDITDECISION can approve/reject policy versions
 * without requiring superuser or ACTIVATE_CREDITDECISION_CHECKER, while keeping Checker Inbox tasks synchronized.
 */
class CreditDecisionNonSuperuserAuthTest {

    @BeforeEach
    void setTenant() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
    }

    @AfterEach
    void clearTenant() {
        ThreadLocalContextUtil.setTenant(null);
    }

    @Test
    void nonSuperuserWithApprovePermissionMarksTaskCheckedAndDelegatesActivationToService() {
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        final CommandProcessingService processing = mock(CommandProcessingService.class);
        final PortfolioCommandSourceWritePlatformService commandSourceService = mock(PortfolioCommandSourceWritePlatformService.class);
        final CommandSourceRepository repo = mock(CommandSourceRepository.class);
        final AppUser approver = mock(AppUser.class);
        final CommandSource task = mock(CommandSource.class);

        when(context.authenticatedUser()).thenReturn(approver);
        when(approver.hasAnyPermission("ALL_FUNCTIONS", "CHECKER_SUPER_USER", "ACTIVATE_CREDITDECISION_CHECKER")).thenReturn(false);
        when(repo.findById(55L)).thenReturn(Optional.of(task));
        when(task.isMarkedAsAwaitingApproval()).thenReturn(true);

        final CreditDecisionMakerChecker makerChecker = new CreditDecisionMakerChecker(context, processing, commandSourceService, repo,
                new FromJsonHelper());

        final boolean executedByCommandHandler = makerChecker.approve(55L);

        assertFalse(executedByCommandHandler);
        verify(approver).validateHasPermissionTo("APPROVE_CREDITDECISION");
        verify(task).markAsChecked(eq(approver), any());
        verify(repo).save(task);
        verify(commandSourceService, never()).approveEntry(any(), any());
    }

    @Test
    void checkerWithCheckerPermissionUsesStandardCommandSourceService() {
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        final CommandProcessingService processing = mock(CommandProcessingService.class);
        final PortfolioCommandSourceWritePlatformService commandSourceService = mock(PortfolioCommandSourceWritePlatformService.class);
        final CommandSourceRepository repo = mock(CommandSourceRepository.class);
        final AppUser checker = mock(AppUser.class);

        when(context.authenticatedUser()).thenReturn(checker);
        when(checker.hasAnyPermission("ALL_FUNCTIONS", "CHECKER_SUPER_USER", "ACTIVATE_CREDITDECISION_CHECKER")).thenReturn(true);

        final CreditDecisionMakerChecker makerChecker = new CreditDecisionMakerChecker(context, processing, commandSourceService, repo,
                new FromJsonHelper());

        final boolean executedByCommandHandler = makerChecker.approve(55L);

        assertTrue(executedByCommandHandler);
        verify(commandSourceService).approveEntry(55L, null);
    }
}
