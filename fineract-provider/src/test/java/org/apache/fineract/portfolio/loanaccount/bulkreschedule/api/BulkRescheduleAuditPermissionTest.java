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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.ws.rs.core.StreamingOutput;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.api.ApiRequestParameterHelper;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.BulkRescheduleExecutionDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution.BulkRescheduleExecutionStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.handler.RecoverBulkRescheduleCommandHandler;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleAuditRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleExecutionRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.BulkRescheduleAsyncExecutionService;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.BulkRescheduleExecutionService;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.BulkRescheduleResultExportService;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.BulkRescheduleService;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.OfficeHierarchyService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.domain.AppUserRepository;
import org.apache.fineract.useradministration.domain.Permission;
import org.apache.fineract.useradministration.domain.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.util.ReflectionTestUtils;

class BulkRescheduleAuditPermissionTest {

    private static final Long EXECUTION_ID = 5L;
    private static final Long OFFICE_ID = 1L;

    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final BulkRescheduleExecutionRepository executionRepository = mock(BulkRescheduleExecutionRepository.class);
    private final BulkRescheduleAuditRepository auditRepository = mock(BulkRescheduleAuditRepository.class);
    private final OfficeRepository officeRepository = mock(OfficeRepository.class);
    private final OfficeHierarchyService officeHierarchyService = mock(OfficeHierarchyService.class);
    private AppUser requester;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        this.requester = userWith(11L, permission("CREATE", "RESCHEDULELOAN"));
        final BulkRescheduleExecution execution = new BulkRescheduleExecution();
        ReflectionTestUtils.setField(execution, "id", EXECUTION_ID);
        execution.setUser(this.requester);
        execution.setOfficeId(OFFICE_ID);
        when(this.executionRepository.findById(EXECUTION_ID)).thenReturn(Optional.of(execution));
        when(this.officeHierarchyService.validateUserAccessToOffice(any(), anyLong())).thenReturn(true);
        when(this.auditRepository.findByExecutionIdOrdered(EXECUTION_ID)).thenReturn(Collections.emptyList());
    }

    @AfterEach
    void clearTenant() {
        ThreadLocalContextUtil.clear();
    }

    @Test
    @DisplayName("An approver without the audit permission can see the history of a request they can open")
    void approverWithoutAuditPermissionSeesHistory() {
        assertDoesNotThrow(() -> resourceFor(userWith(22L, permission("APPROVE", "RESCHEDULELOAN"))).getAuditHistory(EXECUTION_ID));
        verify(this.auditRepository).findByExecutionIdOrdered(EXECUTION_ID);
    }

    @Test
    @DisplayName("A reschedule reader without the audit permission can see the history")
    void rescheduleReaderSeesHistory() {
        assertDoesNotThrow(() -> resourceFor(userWith(22L, permission("READ", "RESCHEDULELOAN"))).getAuditHistory(EXECUTION_ID));
    }

    @Test
    @DisplayName("A user with read access to everything can open the request and see its history")
    void allFunctionsReadUserSeesRequestAndHistory() {
        final BulkRescheduleApiResource resource = resourceFor(userWith(22L, permission("ALL", "FUNCTIONS_READ")));

        assertDoesNotThrow(() -> resource.getAuditHistory(EXECUTION_ID));
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(resource, "validateCanViewExecution",
                this.context.authenticatedUser(), this.executionRepository.findById(EXECUTION_ID).orElseThrow()));
    }

    @Test
    @DisplayName("The requester can see the history of their own request")
    void requesterSeesHistory() {
        assertDoesNotThrow(() -> resourceFor(this.requester).getAuditHistory(EXECUTION_ID));
    }

    @Test
    @DisplayName("An auditor with only the audit permission can still see the history")
    void auditReaderSeesHistory() {
        assertDoesNotThrow(() -> resourceFor(userWith(22L, permission("READ", "AUDIT"))).getAuditHistory(EXECUTION_ID));
    }

    @Test
    @DisplayName("A user who can neither open the request nor read audits is refused")
    void unrelatedUserIsRefused() {
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> resourceFor(userWith(22L, permission("READ", "LOAN"))).getAuditHistory(EXECUTION_ID));
        verify(this.auditRepository, never()).findByExecutionIdOrdered(any());
    }

    @Test
    @DisplayName("A viewer outside the request's office is refused")
    void viewerOutsideOfficeIsRefused() {
        when(this.officeHierarchyService.validateUserAccessToOffice(any(), anyLong())).thenReturn(false);

        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> resourceFor(userWith(22L, permission("APPROVE", "RESCHEDULELOAN"))).getAuditHistory(EXECUTION_ID));
    }

    @Test
    void csvIncludesEntityBranchInterestMethodAndRowActorAndTimestamp() throws Exception {
        final var results = mock(BulkRescheduleResultRepository.class);
        final var first = new BulkRescheduleResult();
        first.setLoanId(21L);
        first.setOfficeName("Nairobi, East");
        first.setInterestRateMethod("DECLINING_BALANCE");
        first.setStatus(BulkRescheduleResultStatus.ROLLED_BACK);
        first.setActorUsername("rollback-operator");
        first.setActionTimestamp(LocalDateTime.of(2026, 12, 7, 9, 20));
        first.setExecutionActorUsername("operator-1");
        first.setExecutionTimestamp(LocalDateTime.of(2026, 12, 7, 9, 15));
        first.setRollbackActorUsername("rollback-operator");
        first.setRollbackTimestamp(LocalDateTime.of(2026, 12, 7, 9, 20));
        first.setRollbackReason("Verify loan restoration");
        final var second = new BulkRescheduleResult();
        second.setLoanId(22L);
        second.setOfficeName("Historical Mombasa Branch");
        second.setInterestRateMethod("FLAT");
        second.setStatus(BulkRescheduleResultStatus.FAILED);
        second.setActorUsername("=operator-2");
        second.setActionTimestamp(LocalDateTime.of(2026, 12, 7, 9, 16));
        final var historical = new BulkRescheduleResult();
        historical.setLoanId(23L);
        historical.setStatus(BulkRescheduleResultStatus.SUCCEEDED);
        historical.setOfficeName("Archived Branch");
        historical.setCreatedAt(LocalDateTime.of(2026, 12, 6, 9, 10));
        final var execution = this.executionRepository.findById(EXECUTION_ID).orElseThrow();
        execution.setStatus(BulkRescheduleExecutionStatus.COMPLETED);
        execution.setExecutionStartedAt(LocalDateTime.of(2026, 12, 7, 9, 0));
        stubEntityHierarchy();
        when(results.findPageByExecutionId(anyLong(), any())).thenReturn(new PageImpl<>(List.of(first, second, historical)));

        final var lines = downloadCsv(results);

        assertThat(lines).hasSize(4);
        assertThat(lines.get(0)).endsWith("\"Entity\",\"Branch\",\"Interest Method\",\"Actor\",\"Timestamp\",\"Execution Actor\","
                + "\"Execution Timestamp\",\"Rollback Actor\",\"Rollback Timestamp\",\"Rollback Reason\"");
        assertThat(lines.get(1)).endsWith("\"Kenya Capital\",\"Nairobi, East\",\"DECLINING_BALANCE\",\"rollback-operator\","
                + "\"2026-12-07T09:20\",\"operator-1\",\"2026-12-07T09:15\",\"rollback-operator\",\"2026-12-07T09:20\","
                + "\"Verify loan restoration\"");
        assertThat(lines.get(2)).endsWith("\"Kenya Capital\",\"Historical Mombasa Branch\",\"FLAT\",\"'=operator-2\",\"2026-12-07T09:16\""
                + ",\"\"".repeat(5));
        assertThat(lines.get(3)).endsWith("\"Kenya Capital\",\"Archived Branch\"" + ",\"\"".repeat(8));
    }

    @Test
    void csvUsesCreationTimeForHistoricalPreviewRows() throws Exception {
        final var results = mock(BulkRescheduleResultRepository.class);
        final var execution = this.executionRepository.findById(EXECUTION_ID).orElseThrow();
        execution.setStatus(BulkRescheduleExecutionStatus.PREVIEW);
        final var historical = new BulkRescheduleResult();
        historical.setLoanId(24L);
        historical.setOfficeName("Historical Branch");
        historical.setStatus(BulkRescheduleResultStatus.PREVIEW_MATCHED);
        historical.setCreatedAt(LocalDateTime.of(2026, 12, 6, 9, 10));
        stubEntityHierarchy();
        when(results.findPageByExecutionId(anyLong(), any())).thenReturn(new PageImpl<>(List.of(historical)));

        assertThat(downloadCsv(results).get(1)).endsWith("\"Kenya Capital\",\"Historical Branch\",\"\",\"\",\"2026-12-06T09:10\""
                + ",\"\"".repeat(5));
    }

    private List<String> downloadCsv(final BulkRescheduleResultRepository results) throws Exception {
        final var resource = resourceFor(this.requester, results);
        final var csv = (StreamingOutput) resource.downloadResultsCsv(EXECUTION_ID).getEntity();
        final var output = new ByteArrayOutputStream();
        csv.write(output);
        return output.toString(StandardCharsets.UTF_8).lines().toList();
    }

    private void stubEntityHierarchy() {
        final var sharedRoot = mock(Office.class);
        final var entity = mock(Office.class);
        final var region = mock(Office.class);
        final var selectedOffice = mock(Office.class);
        when(entity.getName()).thenReturn("Kenya Capital");
        when(entity.getParent()).thenReturn(sharedRoot);
        when(region.getParent()).thenReturn(entity);
        when(selectedOffice.getParent()).thenReturn(region);
        when(this.officeRepository.findById(OFFICE_ID)).thenReturn(Optional.of(selectedOffice));
    }

    @Test
    void rowWriteCapturesActingUserAndBackgroundEnrichmentPreservesAttribution() {
        final var row = new BulkRescheduleResult();
        final var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(this.requester, null, List.of()));
        final var previous = SecurityContextHolder.getContext();
        try {
            SecurityContextHolder.setContext(context);
            ReflectionTestUtils.invokeMethod(row, "recordResultWrite");
            final LocalDateTime timestamp = row.getActionTimestamp();
            assertThat(timestamp).isNotNull();
            assertThat(row.getActorUsername()).isEqualTo(this.requester.getUsername());

            SecurityContextHolder.clearContext();
            ReflectionTestUtils.invokeMethod(row, "recordResultWrite");
            assertThat(row.getActorUsername()).isEqualTo(this.requester.getUsername());
            assertThat(row.getActionTimestamp()).isEqualTo(timestamp);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void executionAttributionSurvivesRollbackByAnotherUser() {
        final var row = new BulkRescheduleResult();
        final var rollbackActor = userWith(22L, permission("APPROVE", "RESCHEDULELOAN"));
        final var previous = SecurityContextHolder.getContext();
        final var security = SecurityContextHolder.createEmptyContext();
        try {
            SecurityContextHolder.setContext(security);
            security.setAuthentication(new UsernamePasswordAuthenticationToken(this.requester, null, List.of()));
            row.recordExecution();
            final LocalDateTime executionTime = row.getExecutionTimestamp();

            security.setAuthentication(new UsernamePasswordAuthenticationToken(rollbackActor, null, List.of()));
            row.recordRollback("Restore the original schedule");
            ReflectionTestUtils.invokeMethod(row, "recordResultWrite");

            assertThat(row.getExecutionActorUsername()).isEqualTo(this.requester.getUsername());
            assertThat(row.getExecutionTimestamp()).isEqualTo(executionTime).isNotNull();
            assertThat(row.getRollbackActorUsername()).isEqualTo(rollbackActor.getUsername());
            assertThat(row.getRollbackTimestamp()).isAfterOrEqualTo(executionTime);
            assertThat(row.getRollbackReason()).isEqualTo("Restore the original schedule");
            assertThat(row.getActorUsername()).isEqualTo(rollbackActor.getUsername());
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void resumeAndRunDetailUseTheSameRecoverableRowsEvenWhenNoneArePending() {
        final var execution = this.executionRepository.findById(EXECUTION_ID).orElseThrow();
        execution.setStatus(BulkRescheduleExecutionStatus.PARTIAL_SUCCESS);
        when(this.executionRepository.findByIdForUpdate(EXECUTION_ID)).thenReturn(Optional.of(execution));
        final var results = mock(BulkRescheduleResultRepository.class);
        final var asyncExecution = mock(BulkRescheduleAsyncExecutionService.class);
        final var api = resourceFor(this.requester, results);
        final var handler = new RecoverBulkRescheduleCommandHandler(this.context, this.executionRepository, results,
                this.officeHierarchyService, asyncExecution);
        final var command = JsonCommand.from("{}", null, null, "RESCHEDULELOAN", EXECUTION_ID, null, null, null, null, null, null,
                null, null, null, null);

        final var noRetryableRows = BulkRescheduleExecutionDto.toExecutionDto(execution, "Test office", false);
        ReflectionTestUtils.invokeMethod(api, "applyLiveResultCounts", noRetryableRows, execution);
        assertThat(noRetryableRows.getRecoveryAvailable()).isFalse();
        assertThrows(GeneralPlatformDomainRuleException.class, () -> handler.processCommand(command));
        verify(results, never()).resetRetryableFailures(anyLong(), any(), any());

        when(results.countRecoverableExecutionRows(EXECUTION_ID)).thenReturn(1L);
        final var retryableRow = BulkRescheduleExecutionDto.toExecutionDto(execution, "Test office", false);
        ReflectionTestUtils.invokeMethod(api, "applyLiveResultCounts", retryableRow, execution);
        assertThat(retryableRow.getTotalRemaining()).isZero();
        assertThat(retryableRow.getRecoveryAvailable()).isTrue();

        ThreadLocalContextUtil.setBusinessDates(new HashMap<>());
        handler.processCommand(command);
        verify(results).resetRetryableFailures(EXECUTION_ID, BulkRescheduleResultStatus.FAILED, BulkRescheduleResultStatus.PREVIEW_MATCHED);
        verify(asyncExecution).submit(eq(EXECUTION_ID), any());
        assertThat(execution.getStatus()).isEqualTo(BulkRescheduleExecutionStatus.EXECUTING);
    }

    private BulkRescheduleApiResource resourceFor(final AppUser user) {
        return resourceFor(user, mock(BulkRescheduleResultRepository.class));
    }

    @SuppressWarnings("unchecked")
    private BulkRescheduleApiResource resourceFor(final AppUser user, final BulkRescheduleResultRepository results) {
        when(this.context.authenticatedUser()).thenReturn(user);
        return new BulkRescheduleApiResource((DefaultToApiJsonSerializer<Object>) mock(DefaultToApiJsonSerializer.class),
                mock(DefaultToApiJsonSerializer.class), this.context, new ApiRequestParameterHelper(),
                mock(PortfolioCommandSourceWritePlatformService.class), mock(BulkRescheduleService.class),
                mock(BulkRescheduleExecutionService.class), this.executionRepository, results,
                this.officeRepository, this.officeHierarchyService, mock(AppUserRepository.class), this.auditRepository,
                new BulkRescheduleResultExportService(results, this.officeRepository));
    }

    private static Permission permission(final String action, final String entity) {
        return new Permission("special", entity, action);
    }

    private static AppUser userWith(final Long id, final Permission... permissions) {
        final Role role = new Role("role-" + id, "role");
        Arrays.stream(permissions).forEach(permission -> role.updatePermission(permission, true));
        final User springUser = new User("user" + id, "password", true, true, true, true,
                List.of(new SimpleGrantedAuthority("DUMMY_ROLE_NOT_USED_OR_PERSISTED_TO_AVOID_EXCEPTION")));
        final Office office = Office.headOffice("Inkomoko - Rwanda", LocalDate.of(2020, 1, 1), null);
        final AppUser user = new AppUser(office, springUser, Set.of(role), "user" + id + "@example.com", "Bulk", "Viewer", null, false,
                false, Collections.emptyList(), false);
        ReflectionTestUtils.setField(user, "lastTimePasswordUpdated", LocalDate.now(ZoneOffset.UTC));
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
