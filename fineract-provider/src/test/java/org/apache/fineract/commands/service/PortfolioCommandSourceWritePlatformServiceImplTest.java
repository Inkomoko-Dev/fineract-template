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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.fineract.commands.domain.CommandSourceRepository;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenantConnection;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.jobs.service.SchedulerJobRunnerReadService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.portfolio.group.domain.GroupRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class PortfolioCommandSourceWritePlatformServiceImplTest {

    @BeforeEach
    void setUp() {
        final FineractPlatformTenantConnection connection = new FineractPlatformTenantConnection(1L, "fineract_default", "localhost",
                "3306", "", "root", "", false, 1, 1L, false, 1, false, 1, 1, 1, 1, 1, 1, 1, 0, 1, false, null, null, null, null, null,
                null);
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", connection));
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.clear();
    }

    @Test
    void concurrentUndoDisbursalReturnsAClearDomainError() {
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        final AppUser user = mock(AppUser.class);
        when(user.getId()).thenReturn(2L);
        when(context.authenticatedUser(any(CommandWrapper.class))).thenReturn(user);

        final ConfigurationDomainService configurationDomainService = mock(ConfigurationDomainService.class);
        when(configurationDomainService.isMakerCheckerEnabledForTask(any())).thenReturn(false);
        final SchedulerJobRunnerReadService schedulerJobRunnerReadService = mock(SchedulerJobRunnerReadService.class);
        when(schedulerJobRunnerReadService.isUpdatesAllowed()).thenReturn(true);

        final CommandProcessingService processAndLogCommandService = mock(CommandProcessingService.class);
        when(processAndLogCommandService.processAndLogCommand(any(), any(), anyBoolean()))
                .thenThrow(new ObjectOptimisticLockingFailureException(Loan.class, 1L));

        final PortfolioCommandSourceWritePlatformServiceImpl service = new PortfolioCommandSourceWritePlatformServiceImpl(context,
                mock(CommandSourceRepository.class), new FromJsonHelper(), processAndLogCommandService, schedulerJobRunnerReadService,
                configurationDomainService, mock(MakerCheckerNotificationService.class), mock(NoteRepository.class),
                mock(LoanRepositoryWrapper.class), mock(ClientRepositoryWrapper.class), mock(GroupRepositoryWrapper.class),
                mock(SavingsAccountRepositoryWrapper.class));

        final CommandWrapper wrapper = new CommandWrapperBuilder().undoLoanApplicationDisbursal(1L).withJson("{}").build();

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.logCommandSource(wrapper));
        assertTrue(exception.getDefaultUserMessage().contains("another undo is already in progress"));
    }
}
