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
package org.apache.fineract.infrastructure.creditbureau.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import javax.ws.rs.core.Response;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.core.serialization.ExcludeNothingWithPrettyPrintingOffJsonSerializerGoogleGson;
import org.apache.fineract.infrastructure.core.serialization.GoogleGsonSerializerHelper;
import org.apache.fineract.infrastructure.creditbureau.service.CrbVerificationAttempts;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.data.CrbKenyaMetropolRequestData;
import org.apache.fineract.portfolio.loanaccount.data.MetropolCrbCreditInfoEnchancedData;
import org.apache.fineract.portfolio.loanaccount.data.TransUnionRwandaCrbReportData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.MetropolCrbReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.TransUnionCrbConsumerVerificationReadPlatformService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CreditBureauSavedReportsTest {

    private final PlatformSecurityContext context = mock(PlatformSecurityContext.class);
    private final AppUser user = mock(AppUser.class);
    private final LoanReadPlatformService loans = mock(LoanReadPlatformService.class);
    private final LoanRepositoryWrapper loanRepository = mock(LoanRepositoryWrapper.class);
    private final Loan loan = mock(Loan.class);
    private final PortfolioCommandSourceWritePlatformService commands = mock(PortfolioCommandSourceWritePlatformService.class);
    private final TransUnionCrbConsumerVerificationReadPlatformService transUnion = mock(
            TransUnionCrbConsumerVerificationReadPlatformService.class);
    private final MetropolCrbReadPlatformService metropol = mock(MetropolCrbReadPlatformService.class);
    private final CrbVerificationAttempts attempts = mock(CrbVerificationAttempts.class);
    private final CreditBureauConfigurationAPI api = new CreditBureauConfigurationAPI(context, null, null, null, null,
            new DefaultToApiJsonSerializer<>(new ExcludeNothingWithPrettyPrintingOffJsonSerializerGoogleGson(), null, null, null),
            null, null, null, commands, null, null, transUnion, metropol, loans, loanRepository, attempts);

    @BeforeEach
    void setUp() {
        when(context.authenticatedUser()).thenReturn(user);
        when(loanRepository.findOneWithNotFoundDetection(1L)).thenReturn(loan);
        when(loan.getId()).thenReturn(1L);
        when(loan.getClientId()).thenReturn(2L);
        when(loan.getOfficeId()).thenReturn(3L);
    }

    @Test
    void rwandaReportWithoutASummaryPreservesZeroScoreAndOriginalMetadata() {
        when(loan.getCurrencyCode()).thenReturn("RWF");
        var gson = new GsonBuilder();
        GoogleGsonSerializerHelper.registerTypeAdapters(gson);
        var report = gson.create().fromJson("""
                {"id":10,"positiveScore":"0","requestNo":"RW-10","createdOnUtc":"2026-02-03T04:05:06Z"}
                """, TransUnionRwandaCrbReportData.class);
        when(transUnion.fetchSavedReport(1L, 2L, 3L)).thenReturn(report);
        when(transUnion.fetchCrbReportAccountTransUnion(10)).thenReturn(List.of());
        Response response = api.savedCrbReports(1L);
        var saved = body(response).getAsJsonObject("transUnion");
        assertEquals("0", saved.get("positiveScore").getAsString());
        assertEquals("RW-10", saved.get("requestNo").getAsString());
        assertEquals("2026-02-03T04:05:06Z", saved.get("createdOnUtc").getAsString());
        assertEquals("no-store", response.getHeaderString("Cache-Control"));
        verifyNoInteractions(commands, metropol);
    }

    @Test
    void enhancedMetropolReportIsAvailableWithoutAnIdentityReport() {
        when(loan.getCurrencyCode()).thenReturn("KES");
        var report = new GsonBuilder().create().fromJson("""
                {"id":11,"applicationRefNo":"KE-11","creditScore":"0"}
                """, MetropolCrbCreditInfoEnchancedData.class);
        when(metropol.fetchIdentityVerificationDetails(1)).thenReturn(new CrbKenyaMetropolRequestData());
        when(metropol.fetchCreditInfoEnhancedDetails(1)).thenReturn(report);
        var saved = body(api.savedCrbReports(1L)).getAsJsonObject("metropol");
        assertFalse(saved.has("id"));
        assertEquals("KE-11", saved.getAsJsonObject("metropolCrbCreditInfoEnchancedData").get("applicationRefNo").getAsString());
        verifyNoInteractions(commands, transUnion);
    }

    @Test
    void missingCrbPermissionStopsBeforeReadingLoanOrReportData() {
        doThrow(new NoAuthorizationException("CRB read denied")).when(user).validateHasReadPermission("CreditBureau");
        assertThrows(NoAuthorizationException.class, () -> api.savedCrbReports(1L));
        verifyNoInteractions(loans, loanRepository, attempts, transUnion, metropol, commands);
    }

    @Test
    void anApplicationOutsideTheUsersOfficeScopeStopsBeforeReadingCrbData() {
        when(loans.retrieveOne(1L)).thenThrow(new LoanNotFoundException(1L));
        assertThrows(LoanNotFoundException.class, () -> api.savedCrbReports(1L));
        verifyNoInteractions(loanRepository, attempts, transUnion, metropol, commands);
    }

    private static JsonObject body(Response response) {
        assertEquals(200, response.getStatus());
        return JsonParser.parseString((String) response.getEntity()).getAsJsonObject();
    }
}
