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
package org.apache.fineract.portfolio.loanaccount.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Collections;
import java.util.Optional;
import javax.ws.rs.core.Response;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.data.ThirdPartyDisbursementLoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.data.ThirdPartyDisbursementLoanByClientData;
import org.apache.fineract.portfolio.loanaccount.data.ThirdPartyDisbursementLoanData;
import org.apache.fineract.portfolio.loanaccount.service.ThirdPartyDisbursementLoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.ThirdPartyDisbursementRepaymentEventService;
import org.apache.fineract.portfolio.loanproduct.service.DisbursementPartnerAccessService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ThirdPartyDisbursementLoansApiResourceTest {

    @Mock
    private PlatformSecurityContext context;

    @Mock
    private ThirdPartyDisbursementLoanReadPlatformService readPlatformService;

    @Mock
    private DisbursementPartnerAccessService disbursementPartnerAccessService;

    @Mock
    private DefaultToApiJsonSerializer<ThirdPartyDisbursementLoanData> toApiJsonSerializer;

    @Mock
    private AppUser appUser;

    @Mock
    private ThirdPartyDisbursementRepaymentEventService repaymentEventService;

    @InjectMocks
    private ThirdPartyDisbursementLoansApiResource underTest;

    @BeforeEach
    void setUp() {
        given(this.context.authenticatedUser()).willReturn(this.appUser);
        given(this.disbursementPartnerAccessService.resolveProviderCodeForUser(this.appUser)).willReturn(Optional.of("KIFIYA"));
    }

    @Test
    void queuesOnlyTheRequestedCancellationForTheBoundPartner() {
        try (var response = this.underTest.queueInterestCancellation(438395L, 3554241L)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.ACCEPTED.getStatusCode());
        }
        verify(this.appUser).validateHasPermissionTo(ThirdPartyDisbursementLoanApiConstants.PERMISSION_CODE);
        verify(this.repaymentEventService).queueExistingInterestCancellation("KIFIYA", 438395L, 3554241L);
    }

    @Test
    void rejectsCancellationRequestsWithoutPartnerBinding() {
        given(this.disbursementPartnerAccessService.resolveProviderCodeForUser(this.appUser)).willReturn(Optional.empty());
        assertThatThrownBy(() -> this.underTest.queueInterestCancellation(438395L, 3554241L))
                .isInstanceOf(PlatformApiDataValidationException.class);
        verifyNoInteractions(this.repaymentEventService);
    }

    @Test
    void listsFlaggedLoansUsingBoundProvider() {
        final Page<ThirdPartyDisbursementLoanData> page = new Page<>(Collections.emptyList(), 0);
        given(this.readPlatformService.retrieveAll("KIFIYA", null, true, null, null, 0, 15)).willReturn(page);
        given(this.toApiJsonSerializer.serialize(page)).willReturn("{\"totalFilteredRecords\":0,\"pageItems\":[]}");

        final String response = this.underTest.retrieveAll(null, null, true, null, null, 0, 15);

        assertThat(response).contains("totalFilteredRecords");
        verify(this.appUser).validateHasPermissionTo(ThirdPartyDisbursementLoanApiConstants.PERMISSION_CODE);
        verify(this.readPlatformService).retrieveAll("KIFIYA", null, true, null, null, 0, 15);
    }

    @Test
    void retrievesCustomerLoansUsingBoundProvider() {
        final ThirdPartyDisbursementLoanByClientData result = new ThirdPartyDisbursementLoanByClientData(Collections.emptyList(),
                Collections.emptyList());
        given(this.readPlatformService.retrieveByClient("KIFIYA", null, 878103L, null, null, null, 0, 15)).willReturn(result);
        given(this.toApiJsonSerializer.serialize(result)).willReturn("{\"loans\":[],\"totals\":[]}");

        final String response = this.underTest.retrieveByClient(null, 878103L, null, null, null, 0, 15);

        assertThat(response).contains("loans");
        verify(this.readPlatformService).retrieveByClient("KIFIYA", null, 878103L, null, null, null, 0, 15);
    }

    @Test
    void rejectsWhenPartnerBindingMissing() {
        given(this.disbursementPartnerAccessService.resolveProviderCodeForUser(this.appUser)).willReturn(Optional.empty());

        assertThatThrownBy(() -> this.underTest.retrieveAll("KIFIYA", null, null, null, null, null, null))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void rejectsWhenProviderQueryMismatchesBinding() {
        assertThatThrownBy(() -> this.underTest.retrieveAll("OTHER", null, null, null, null, null, null))
                .isInstanceOf(PlatformApiDataValidationException.class);
    }

    @Test
    void rejectsWhenMissingPermission() {
        doThrow(new NoAuthorizationException("denied")).when(this.appUser)
                .validateHasPermissionTo(ThirdPartyDisbursementLoanApiConstants.PERMISSION_CODE);

        assertThatThrownBy(() -> this.underTest.retrieveAll("KIFIYA", null, null, null, null, null, null))
                .isInstanceOf(NoAuthorizationException.class);
    }
}
