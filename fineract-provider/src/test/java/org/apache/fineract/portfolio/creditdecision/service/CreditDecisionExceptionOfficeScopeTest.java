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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.OfficeAccessScope;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;

class CreditDecisionExceptionOfficeScopeTest {

    @Test
    @SuppressWarnings("unchecked")
    void exceptionsQueryAppliesOfficeHierarchyPredicateForBranchUsers() {
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        final CreditDecisionService profiles = mock(CreditDecisionService.class);
        final CreditDecisionData.ConnectionData conn = mock(CreditDecisionData.ConnectionData.class);
        when(conn.getTimeoutSeconds()).thenReturn(5);
        when(profiles.connection()).thenReturn(conn);
        when(context.officeAccessScope()).thenReturn(OfficeAccessScope.hierarchical(Set.of(".1.2.")));
        // JdbcTemplate Object... args: match the Object[] varargs array, not individual bind values.
        when(jdbc.query(anyString(), any(RowMapper.class), (Object[]) any())).thenReturn(List.of());

        final CreditDecisionLoanService service = new CreditDecisionLoanService(jdbc, context, profiles,
                mock(CreditDecisionLoanFacts.class), mock(CreditDecisionEngineTransport.class), e -> {},
                CreditDecisionCircuitBreaker.disabled(), CreditDecisionBackoff.none(), mock(CreditDecisionKillSwitch.class),
                mock(PlatformTransactionManager.class));
        service.exceptions();

        final ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), (Object[]) any());
        assertTrue(sql.getValue().contains("co.hierarchy"), "Expected client office hierarchy predicate in exceptions SQL");
        assertTrue(sql.getValue().contains("go.hierarchy"), "Expected group office hierarchy predicate in exceptions SQL");
    }

    @Test
    @SuppressWarnings("unchecked")
    void exceptionOverridePathsEnforceBranchAccessBeforeReadingOrChangingData() {
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
        final CreditDecisionLoanService loans = mock(CreditDecisionLoanService.class);
        doThrow(new NoAuthorizationException("outside branch")).when(loans).assertAccess(42L);

        final CreditDecisionExceptionOverride.OverrideData pending = CreditDecisionExceptionOverride.OverrideData.builder().id(7L)
                .loanId(42L).action(CreditDecisionExceptionOverride.ACTION_MANUAL_IC).status("PENDING").requestedBy("maker").build();
        when(jdbc.query(anyString(), any(RowMapper.class), (Object[]) any())).thenReturn(List.of(pending));

        final CreditDecisionExceptionOverride override = new CreditDecisionExceptionOverride(jdbc, context, loans);

        assertThrows(NoAuthorizationException.class, () -> override.pendingForLoan(42L));

        final CreditDecisionExceptionOverride.RequestBody req = new CreditDecisionExceptionOverride.RequestBody();
        req.setAction(CreditDecisionExceptionOverride.ACTION_MANUAL_IC);
        assertThrows(NoAuthorizationException.class, () -> override.request(42L, req));

        assertThrows(NoAuthorizationException.class,
                () -> override.approve(7L, new CreditDecisionExceptionOverride.DecideBody()));
        assertThrows(NoAuthorizationException.class,
                () -> override.cancel(7L, new CreditDecisionExceptionOverride.DecideBody()));

        verify(jdbc, never()).update(anyString(), (Object[]) any());
        verify(loans, never()).forceManualIc(any(), any());
        verify(loans, never()).send(any());
    }
}
