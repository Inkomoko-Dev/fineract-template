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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import java.math.BigDecimal;
import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.creditbureau.data.CrbRequestType;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.data.TransUnionRwandaConsumerVerificationData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.MetropolCrbIdentityReport;
import org.apache.fineract.portfolio.loanaccount.domain.MetropolCrbIdentityVerificationRepository;
import org.apache.fineract.portfolio.loanaccount.service.TransUnionCrbConsumerVerificationReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.TransUnionCrbConsumerVerificationReadPlatformServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.core.env.Environment;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CrbVerificationServicesGuardTest {

    private static final Long LOAN_ID = 10L;
    private static final Long CLIENT_ID = 5L;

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
    private Environment env;
    @InjectMocks
    private MetropolCrbVerificationWritePlatformServiceImpl metropol;
    @InjectMocks
    private TransUnionCrbVerificationWritePlatformServiceImpl transUnion;

    private final JsonCommand command = new JsonCommand(LOAN_ID, JsonParser.parseString("{}"));

    @BeforeEach
    void setUp() {
        Loan loan = mock(Loan.class);
        when(loan.getCurrencyCode()).thenReturn("KES");
        when(loan.getClientId()).thenReturn(CLIENT_ID);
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
        when(crbDuplicateRequestGuard.newAttempt(any(), any(), any())).thenCallRealMethod();
        when(crbDuplicateRequestGuard.changes(any(), anyBoolean())).thenCallRealMethod();
    }

    @Test
    void aReusedKenyaReportIsFlaggedAndTheBureauIsNotCalled() {
        when(crbDuplicateRequestGuard.acquire(CrbRequestType.METROPOL_IDENTITY, LOAN_ID)).thenReturn(Optional.of(42L));

        CommandProcessingResult result = metropol.loanVerificationToMetropolKenya(LOAN_ID, command);

        assertEquals("42", result.getResourceIdentifier());
        assertEquals(Boolean.TRUE, result.getChanges().get("reused"));
        verify(crbDuplicateRequestGuard, never()).send(any(), any(), any());
    }

    @Test
    void aNewKenyaReportIsRecordedAgainstTheAttemptAndFlaggedAsNew() {
        when(crbDuplicateRequestGuard.send(any(), any(), any())).thenReturn("{\"first_name\":\"Jane\"}");
        MetropolCrbIdentityReport saved = mock(MetropolCrbIdentityReport.class);
        when(saved.getId()).thenReturn(55L);
        when(metropolCrbIdentityVerificationRepository.saveAndFlush(any())).thenReturn(saved);

        CommandProcessingResult result = metropol.loanVerificationToMetropolKenya(LOAN_ID, command);

        assertEquals("55", result.getResourceIdentifier());
        assertEquals(Boolean.FALSE, result.getChanges().get("reused"));
        verify(crbDuplicateRequestGuard).succeeded(any(CrbBureauAttempt.class), eq(55L));
        verify(crbDuplicateRequestGuard, never()).complete(any(), any(), any());
    }

    @Test
    void aKenyaAnswerThatCannotBeReadShowsTheReasonAndTheRightReportName() {
        when(crbDuplicateRequestGuard.send(any(), any(), any())).thenReturn("<html>gateway</html>");

        GeneralPlatformDomainRuleException failure = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.loanVerificationToMetropolKenya(LOAN_ID, command));

        assertEquals("error.msg.crb.metropol.identity.failed", failure.getGlobalisationMessageCode());
        assertTrue(failure.getDefaultUserMessage().startsWith("The Metropol identity verification failed: "));
        assertTrue(failure.getDefaultUserMessage().length() > "The Metropol identity verification failed: ".length());
        assertFalse(failure.getDefaultUserMessage().contains("Credit Info Enhanced"));
        verify(crbDuplicateRequestGuard).failed(any(CrbBureauAttempt.class), any());
        verify(crbDuplicateRequestGuard, never()).succeeded(any(), any());
    }

    @Test
    void aBureauRefusalReachesTheUserUnchanged() {
        GeneralPlatformDomainRuleException refused = new GeneralPlatformDomainRuleException("error.msg.crb.request.rejected",
                "The bureau refused the Metropol credit report (JSON) (HTTP 400): Invalid identity number");
        when(crbDuplicateRequestGuard.send(any(), any(), any())).thenThrow(refused);

        GeneralPlatformDomainRuleException thrown = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.verifyLoanReportJsonOnMetropolKenya(LOAN_ID, command));

        assertSame(refused, thrown);
        verify(crbDuplicateRequestGuard).failed(any(CrbBureauAttempt.class), eq(refused));
    }

    @Test
    void aRetryHeldByTheGuardNeverReachesTheBureau() {
        GeneralPlatformDomainRuleException held = new GeneralPlatformDomainRuleException("error.msg.crb.request.held.previous.unanswered",
                "held");
        when(crbDuplicateRequestGuard.acquire(CrbRequestType.METROPOL_CREDIT_INFO_ENHANCED, LOAN_ID)).thenThrow(held);

        assertSame(held, assertThrows(GeneralPlatformDomainRuleException.class,
                () -> metropol.loanCreditInfoEnhancedToMetropolKenya(LOAN_ID, command)));
        verify(crbDuplicateRequestGuard, never()).send(any(), any(), any());
        verifyNoInteractions(verificationReadPlatformService);
    }

    @Test
    void aReusedRwandaReportIsFlaggedAndTheBureauIsNotCalled() {
        when(crbDuplicateRequestGuard.acquire(CrbRequestType.TRANSUNION_RWANDA, LOAN_ID)).thenReturn(Optional.of(88L));

        CommandProcessingResult result = transUnion.loanVerificationToTransUnionRwanda(LOAN_ID, command);

        assertEquals("88", result.getResourceIdentifier());
        assertEquals(Boolean.TRUE, result.getChanges().get("reused"));
        verify(crbDuplicateRequestGuard, never()).send(any(), any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRwandaLoanWithNoReportReadsAsEmptyInsteadOfAServerError() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenThrow(new EmptyResultDataAccessException(1));

        assertNull(new TransUnionCrbConsumerVerificationReadPlatformServiceImpl(jdbcTemplate).fetchCrbReportForTransUnion(10));
    }
}
