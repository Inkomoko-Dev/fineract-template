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
package org.apache.fineract.portfolio.creditdecision.api;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionDelegatedAuthority;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionExceptionOverride;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionKillSwitch;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLoanService;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLogExcelExporter;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionLogReader;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionMetrics;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionPolicyWorkflow;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies CGLT-886 at the API: creating and submitting a version needs CREATE_CREDITDECISION, approving or rejecting
 * needs APPROVE_CREDITDECISION (or the checker permission), and a switch to Live needs the approve permission while Off
 * and Shadow need the create permission. The two permissions are independent.
 */
class CreditDecisionApiPermissionTest {

    private static final String CREATE = "CREATE_CREDITDECISION";
    private static final String APPROVE = "APPROVE_CREDITDECISION";

    private AppUser user;
    private CreditDecisionService service;
    private CreditDecisionPolicyWorkflow workflow;
    private CreditDecisionApiResource api;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        user = mock(AppUser.class);
        when(context.authenticatedUser()).thenReturn(user);
        service = mock(CreditDecisionService.class);
        workflow = mock(CreditDecisionPolicyWorkflow.class);
        api = new CreditDecisionApiResource(context, service, workflow, mock(CreditDecisionLogReader.class),
                mock(CreditDecisionLogExcelExporter.class), mock(CreditDecisionLoanService.class),
                mock(CreditDecisionDelegatedAuthority.class), mock(CreditDecisionKillSwitch.class),
                mock(CreditDecisionExceptionOverride.class), mock(CreditDecisionMetrics.class),
                mock(DefaultToApiJsonSerializer.class), new FromJsonHelper());
    }

    @Test
    void aCreateOnlyUserCanDraftAndSubmitButCannotApproveRejectOrAskForLive() {
        // holds CREATE_CREDITDECISION only
        doThrow(new NoAuthorizationException("no approve")).when(user).validateHasPermissionTo(eq(APPROVE), anyList());

        api.command(1L, 1, "submit", "{\"reason\":\"Initial rollout\"}");
        verify(workflow).submit(1L, 1, "Initial rollout");

        assertThrows(NoAuthorizationException.class, () -> api.command(1L, 1, "approve", "{}"));
        assertThrows(NoAuthorizationException.class, () -> api.command(1L, 1, "reject", "{\"reason\":\"no\"}"));
        assertThrows(NoAuthorizationException.class, () -> api.mode(1L, "{\"mode\":\"LIVE\"}"));
        verify(workflow, never()).approve(eq(1L), anyInt());
        verify(workflow, never()).reject(eq(1L), anyInt(), any());
        verify(service, never()).setMode(eq(1L), eq("LIVE"));

        api.mode(1L, "{\"mode\":\"OFF\"}");
        verify(service).setMode(1L, "OFF");
    }

    @Test
    void anApproveOnlyUserCanApproveAndAskForLiveButCannotCreateSubmitOrSwitchOffOrShadow() {
        // holds APPROVE_CREDITDECISION only
        doThrow(new NoAuthorizationException("no create")).when(user).validateHasPermissionTo(CREATE);

        assertThrows(NoAuthorizationException.class, () -> api.createProfile("{\"name\":\"Business loans\"}"));
        assertThrows(NoAuthorizationException.class, () -> api.command(1L, 1, "submit", "{\"reason\":\"x\"}"));
        assertThrows(NoAuthorizationException.class, () -> api.command(1L, 1, "withdraw", "{}"));
        assertThrows(NoAuthorizationException.class, () -> api.mode(1L, "{\"mode\":\"SHADOW\"}"));
        verify(service, never()).createProfile(any());
        verify(workflow, never()).submit(eq(1L), anyInt(), any());
        verify(service, never()).setMode(eq(1L), eq("SHADOW"));

        api.command(1L, 1, "approve", "{}");
        verify(workflow).approve(1L, 1);
        api.mode(1L, "{\"mode\":\"LIVE\"}");
        verify(service).setMode(1L, "LIVE");
    }
}
