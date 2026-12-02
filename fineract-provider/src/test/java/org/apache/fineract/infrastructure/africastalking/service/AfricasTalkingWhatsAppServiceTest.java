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
package org.apache.fineract.infrastructure.africastalking.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.infrastructure.core.service.DateUtils;
import java.util.Optional;
import org.apache.fineract.infrastructure.africastalking.domain.RecipientType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.africastalking.domain.CommunicationMessage;
import org.apache.fineract.infrastructure.africastalking.domain.CommunicationMessageRepository;
import org.apache.fineract.infrastructure.africastalking.domain.CommunicationMessageStatus;
import org.apache.fineract.infrastructure.africastalking.data.ResolvedRecipientData;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.notifications.service.NotificationCommandService;
import org.apache.fineract.infrastructure.whatsapp.interactive.constants.WhatsAppConversationType;
import org.apache.fineract.infrastructure.whatsapp.interactive.constants.WhatsAppSessionStatus;
import org.apache.fineract.infrastructure.whatsapp.interactive.domain.WhatsAppConversationSession;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppClientAuthService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppConsentService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppConversationSessionService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppInboundConversationService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppInboundMessageRouter;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppInteractiveMessages;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppInteractiveSettingsProvider;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppKeywordMatcher;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppLoanSelfServiceGate;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppMenuNavigationService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppOptOutService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppReplyService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppStaffInboundConversationService;
import org.apache.fineract.infrastructure.whatsapp.interactive.service.WhatsAppSharedNumberDisambiguationService;
import org.apache.fineract.infrastructure.whatsapp.provider.CommunicationMessageStatusUpdater;
import org.apache.fineract.organisation.staff.domain.StaffRepositoryWrapper;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AfricasTalkingWhatsAppServiceTest {

    @Mock
    private CommunicationMessageRepository communicationMessageRepository;
    @Mock
    private RecipientResolutionService recipientResolutionService;
    @Mock
    private PhoneNumberNormalizer phoneNumberNormalizer;
    @Mock
    private ClientRepositoryWrapper clientRepositoryWrapper;
    @Mock
    private StaffRepositoryWrapper staffRepositoryWrapper;
    @Mock
    private FromJsonHelper fromJsonHelper;
    @Mock
    private NotificationCommandService notificationCommandService;
    @Mock
    private WhatsAppInboundConversationService inboundConversationService;
    @Mock
    private WhatsAppSharedNumberDisambiguationService sharedNumberDisambiguationService;

    private AfricasTalkingWhatsAppService whatsAppService;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        final CommunicationMessageStatusUpdater statusUpdater = new CommunicationMessageStatusUpdater(communicationMessageRepository);
        whatsAppService = new AfricasTalkingWhatsAppService(communicationMessageRepository, recipientResolutionService,
                phoneNumberNormalizer, clientRepositoryWrapper, staffRepositoryWrapper, fromJsonHelper, notificationCommandService,
                inboundConversationService, sharedNumberDisambiguationService, statusUpdater);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void updatesDeliveredStatusFromWebhook() {
        final CommunicationMessage message = new CommunicationMessage();
        message.setExternalId("ATX_99");
        message.setStatus(CommunicationMessageStatus.SENT);
        when(communicationMessageRepository.findByExternalId("ATX_99")).thenReturn(Optional.of(message));

        whatsAppService.processStatusUpdate("{\"messageId\":\"ATX_99\",\"status\":\"DELIVERED\"}");

        assertEquals(CommunicationMessageStatus.DELIVERED, message.getStatus());
        verify(communicationMessageRepository).save(message);
    }

    @Test
    void storesInboundMessage() {
        when(recipientResolutionService.resolve("+254712345678"))
                .thenReturn(ResolvedRecipientData.client("+254712345678", 12L));
        when(clientRepositoryWrapper.findOneWithNotFoundDetection(12L)).thenReturn(mock(Client.class));
        when(communicationMessageRepository.findByExternalId("ATX_IN_1")).thenReturn(Optional.empty());
        when(communicationMessageRepository.save(any(CommunicationMessage.class))).thenAnswer(invocation -> invocation.getArgument(0));

        whatsAppService.processInboundMessage("{\"from\":\"+254712345678\",\"message\":\"Hi\",\"messageId\":\"ATX_IN_1\"}");

        verify(communicationMessageRepository).save(any(CommunicationMessage.class));
    }

    @ParameterizedTest
    @CsvSource({ "1,en,plain", "2,rw,plain", "1,en,nested", "2,rw,nested", "1,en,text-body", "2,rw,text-body" })
    void languageReplyAdvancesConversation(final String choice, final String language, final String format) {
        final String phone = "+254712345678";
        final var conversation = WhatsAppConversationSession.startNew(phone, WhatsAppConversationType.CLIENT_SELF_SERVICE, null, null,
                DateUtils.getLocalDateTimeOfTenant().plusMinutes(30));
        final var sessions = mock(WhatsAppConversationSessionService.class);
        final var replies = mock(WhatsAppReplyService.class);
        when(sessions.startOrResume(phone, WhatsAppConversationType.CLIENT_SELF_SERVICE, null, null)).thenReturn(conversation);
        when(recipientResolutionService.resolve(phone)).thenReturn(ResolvedRecipientData.unknown(phone));
        final var conversationService = new WhatsAppInboundConversationService(mock(WhatsAppKeywordMatcher.class),
                mock(WhatsAppOptOutService.class), mock(WhatsAppConsentService.class), sessions, mock(WhatsAppMenuNavigationService.class),
                mock(WhatsAppInboundMessageRouter.class), mock(WhatsAppClientAuthService.class), mock(WhatsAppLoanSelfServiceGate.class),
                replies, mock(WhatsAppInteractiveSettingsProvider.class), mock(WhatsAppStaffInboundConversationService.class));
        final var webhookService = new AfricasTalkingWhatsAppService(communicationMessageRepository, recipientResolutionService,
                phoneNumberNormalizer, clientRepositoryWrapper, staffRepositoryWrapper, fromJsonHelper, notificationCommandService,
                conversationService, sharedNumberDisambiguationService, new CommunicationMessageStatusUpdater(communicationMessageRepository));

        webhookService.processInboundMessage("{\"from\":\"" + phone + "\",\"message\":\"Hi\"}");
        verify(replies).sendTransactionalReply(phone, RecipientType.UNKNOWN, null, null, WhatsAppInteractiveMessages.welcomeLanguagePrompt());

        final String replyFields = switch (format) {
            case "plain" -> "\"message\":\"" + choice + "\"";
            case "nested" -> "\"body\":{\"message\":\"" + choice + "\"}";
            case "text-body" -> "\"text\":{\"body\":\"" + choice + "\"}";
            default -> throw new IllegalArgumentException(format);
        };
        webhookService.processInboundMessage("{\"from\":\"" + phone + "\"," + replyFields + "}");

        assertEquals(WhatsAppSessionStatus.CONSENT_PENDING, conversation.getSessionStatus());
        assertEquals(language, conversation.getLanguageCode());
        verify(replies).sendTransactionalReply(phone, RecipientType.UNKNOWN, null, null, WhatsAppInteractiveMessages.consentPrompt(language));
    }
}
