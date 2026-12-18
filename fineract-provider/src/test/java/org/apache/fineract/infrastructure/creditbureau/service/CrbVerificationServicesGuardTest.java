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
package org.apache.fineract.infrastructure.creditbureau.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Optional;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.portfolio.creditdecision.service.CreditDecisionAutoStart;
import org.apache.fineract.portfolio.loanaccount.data.TransUnionRwandaConsumerVerificationData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.MetropolCrbIdentityReport;
import org.apache.fineract.portfolio.loanaccount.domain.MetropolCrbIdentityVerificationRepository;
import org.apache.fineract.portfolio.loanaccount.service.TransUnionCrbConsumerVerificationReadPlatformService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.core.env.Environment;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CrbVerificationServicesGuardTest {

    private static final Long LOAN_ID = 10L;
    private static final Long CLIENT_ID = 5L;
    private static final String ATTEMPT_ID = "attempt-1";

    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;
    @Mock
    private ClientRepositoryWrapper clientRepositoryWrapper;
    @Mock
    private TransUnionCrbConsumerVerificationReadPlatformService verificationReadPlatformService;
    @Mock
    private MetropolCrbIdentityVerificationRepository metropolCrbIdentityVerificationRepository;
    @Mock
    private CrbDuplicateRequestGuard crbDuplicateRequestGuard;
    @Mock
    private CrbVerificationAttempts verificationAttempts;
    @Mock
    private CreditDecisionAutoStart creditDecisionAutoStart;
    @Mock
    private Environment env;
    @InjectMocks
    private MetropolCrbVerificationWritePlatformServiceImpl metropol;
    @InjectMocks
    private TransUnionCrbVerificationWritePlatformServiceImpl transUnion;

    private final JsonCommand command = new JsonCommand(LOAN_ID, JsonParser.parseString("{}"));
    private final OkHttpClient bureau = mock(OkHttpClient.class);
    private Loan loan;

    @BeforeEach
    void setUp() {
        loan = mock(Loan.class);
        when(loan.getCurrencyCode()).thenReturn("KES");
        when(loan.getClientId()).thenReturn(CLIENT_ID);
        when(loan.getOfficeId()).thenReturn(3L);
        when(loan.getApprovedPrincipal()).thenReturn(BigDecimal.valueOf(50000));
        when(loanRepositoryWrapper.findOneWithNotFoundDetection(LOAN_ID)).thenReturn(loan);
        Client client = mock(Client.class);
        when(client.getId()).thenReturn(CLIENT_ID);
        when(client.getLegalForm()).thenReturn(1);
        when(clientRepositoryWrapper.findOneWithNotFoundDetection(CLIENT_ID)).thenReturn(client);
        TransUnionRwandaConsumerVerificationData consumer = new TransUnionRwandaConsumerVerificationData();
        consumer.setNationalID("12345678");
        when(verificationReadPlatformService.retrieveConsumer(CLIENT_ID)).thenReturn(consumer);
        when(env.getProperty(anyString())).thenReturn("http://localhost/metropol");
        when(crbDuplicateRequestGuard.acquire(any(), anyLong())).thenReturn(Optional.empty());
        when(crbDuplicateRequestGuard.changes(any(), anyBoolean())).thenCallRealMethod();
        when(verificationAttempts.start(any(), any(), any())).thenReturn(ATTEMPT_ID);
        when(verificationAttempts.providerClient()).thenReturn(bureau);
    }

    @Test
    void aReusedKenyaReportIsFlaggedAndTheBureauIsNotCalled() {
        when(crbDuplicateRequestGuard.acquire(CrbRequestType.METROPOL_IDENTITY, LOAN_ID)).thenReturn(Optional.of(42L));

        CommandProcessingResult result = metropol.loanVerificationToMetropolKenya(LOAN_ID, command);

        assertEquals("42", result.getResourceIdentifier());
        assertEquals(Boolean.TRUE, result.getChanges().get("reused"));
        verify(verificationAttempts, never()).start(any(), any(), any());
        verifyNoInteractions(bureau);
    }

    @Test
    void aNewKenyaReportIsRecordedAgainstTheAttemptAndFlaggedAsNew() throws IOException {
        bureauAnswers(200, "OK", "{\"first_name\":\"Jane\"}");
        MetropolCrbIdentityReport saved = mock(MetropolCrbIdentityReport.class);
        when(saved.getId()).thenReturn(55L);
        when(metropolCrbIdentityVerificationRepository.saveAndFlush(any())).thenReturn(saved);

        CommandProcessingResult result = metropol.loanVerificationToMetropolKenya(LOAN_ID, command);

        assertEquals("55", result.getResourceIdentifier());
        assertEquals(Boolean.FALSE, result.getChanges().get("reused"));
        verify(verificationAttempts).complete(ATTEMPT_ID, 55L);
        verify(crbDuplicateRequestGuard).complete(CrbRequestType.METROPOL_IDENTITY, LOAN_ID, 55L);
    }

    @Test
    void aKenyaRefusalShowsTheHttpStatusUnderTheRightReportNameWithTheReference() throws IOException {
        bureauAnswers(400, "Bad Request", "{}");

        GeneralPlatformDomainRuleException failure = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.verifyLoanReportJsonOnMetropolKenya(LOAN_ID, command));

        assertEquals("error.msg.crb.metropol.verification.failed", failure.getGlobalisationMessageCode());
        assertEquals("The Metropol credit report (JSON) could not be completed (Metropol answered HTTP 400 Bad Request). Reference: "
                + ATTEMPT_ID, failure.getDefaultUserMessage());
        verify(verificationAttempts, never()).complete(any(), anyLong());
    }

    @Test
    void aKenyaProviderErrorShowsMetropolsOwnDescription() throws IOException {
        bureauAnswers(200, "OK", "{\"has_error\":true,\"api_code_description\":\"Invalid identity number\"}");

        GeneralPlatformDomainRuleException failure = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.loanVerificationToMetropolKenya(LOAN_ID, command));

        assertEquals("The Metropol identity verification could not be completed (Metropol reported an error: Invalid identity number)."
                + " Reference: " + ATTEMPT_ID, failure.getDefaultUserMessage());
    }

    @Test
    void anInternalFailureShowsOnlyTheReportNameAndReference() {
        when(verificationReadPlatformService.retrieveConsumer(CLIENT_ID)).thenThrow(new IllegalStateException("internal detail"));

        GeneralPlatformDomainRuleException failure = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.loanVerificationToMetropolKenya(LOAN_ID, command));

        assertEquals("The Metropol identity verification could not be completed. Reference: " + ATTEMPT_ID,
                failure.getDefaultUserMessage());
    }

    @Test
    void aRetryHeldByTheGuardNeverReachesTheBureau() {
        GeneralPlatformDomainRuleException held = new GeneralPlatformDomainRuleException("error.msg.crb.verification.retry.too.soon",
                "held");
        when(crbDuplicateRequestGuard.acquire(CrbRequestType.METROPOL_CREDIT_INFO_ENHANCED, LOAN_ID)).thenThrow(held);

        assertSame(held, assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.loanCreditInfoEnhancedToMetropolKenya(LOAN_ID, command)));
        verify(verificationAttempts, never()).start(any(), any(), any());
        verifyNoInteractions(bureau, verificationReadPlatformService);
    }

    @Test
    void aReusedRwandaReportIsFlaggedAndTheBureauIsNotCalled() {
        when(loan.getCurrencyCode()).thenReturn("RWF");
        when(crbDuplicateRequestGuard.acquire(CrbRequestType.TRANSUNION_RWANDA, LOAN_ID)).thenReturn(Optional.of(88L));

        CommandProcessingResult result = transUnion.loanVerificationToTransUnionRwanda(LOAN_ID, command);

        assertEquals("88", result.getResourceIdentifier());
        assertEquals(Boolean.TRUE, result.getChanges().get("reused"));
        verify(verificationAttempts, never()).start(any(), eq(CrbRequestType.TRANSUNION_RWANDA), any());
        verifyNoInteractions(bureau);
    }

    private void bureauAnswers(int code, String message, String body) throws IOException {
        Request request = new Request.Builder().url("http://localhost/metropol").build();
        Response response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message(message)
                .body(ResponseBody.create(body, MediaType.parse("application/json"))).build();
        Call call = mock(Call.class);
        when(call.execute()).thenReturn(response);
        when(bureau.newCall(any())).thenReturn(call);
    }
}
