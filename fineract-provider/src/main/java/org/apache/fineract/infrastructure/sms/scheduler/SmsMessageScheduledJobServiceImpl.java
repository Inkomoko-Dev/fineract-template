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
package org.apache.fineract.infrastructure.sms.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;

import java.math.BigDecimal;
import java.lang.reflect.Type;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.annotation.PostConstruct;

import com.google.gson.reflect.TypeToken;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.campaigns.helper.SmsConfigUtils;
import org.apache.fineract.infrastructure.campaigns.sms.constants.SmsCampaignConstants;
import org.apache.fineract.infrastructure.campaigns.sms.domain.SmsCampaign;
import org.apache.fineract.infrastructure.campaigns.sms.exception.ConnectionFailureException;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.persistence.AfterCommitExecutor;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.gcm.service.NotificationSenderService;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.sms.data.SmsMessageApiQueueResourceData;
import org.apache.fineract.infrastructure.sms.data.SmsMessageDeliveryReportData;
import org.apache.fineract.infrastructure.sms.data.SmsProviderBatchRequest;
import org.apache.fineract.infrastructure.sms.domain.SmsMessage;
import org.apache.fineract.infrastructure.sms.domain.SmsMessageRepository;
import org.apache.fineract.infrastructure.sms.domain.SmsMessageStatusType;
import org.apache.fineract.infrastructure.sms.service.SmsPhoneWhitelistService;
import org.apache.fineract.infrastructure.sms.service.SmsReadPlatformService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

/**
 * Scheduled job services that send SMS messages and get delivery reports for the sent SMS messages
 **/
@Service
@Slf4j
public class SmsMessageScheduledJobServiceImpl implements SmsMessageScheduledJobService {

    private final SmsMessageRepository smsMessageRepository;
    private final SmsReadPlatformService smsReadPlatformService;
    private final RestTemplate restTemplate = new RestTemplate();
    private final SmsConfigUtils smsConfigUtils;
    private final NotificationSenderService notificationSenderService;
    private final SmsPhoneWhitelistService smsPhoneWhitelistService;
    private ExecutorService genericExecutorService;
    private ExecutorService triggeredExecutorService;

    private final String FINERACT_SERVICE_NAME = "FINERACT";

    /**
     * SmsMessageScheduledJobServiceImpl constructor
     **/
    @Autowired
    public SmsMessageScheduledJobServiceImpl(SmsMessageRepository smsMessageRepository, SmsReadPlatformService smsReadPlatformService,
            final SmsConfigUtils smsConfigUtils, final NotificationSenderService notificationSenderService,
            final SmsPhoneWhitelistService smsPhoneWhitelistService) {
        this.smsMessageRepository = smsMessageRepository;
        this.smsReadPlatformService = smsReadPlatformService;
        this.smsConfigUtils = smsConfigUtils;
        this.notificationSenderService = notificationSenderService;
        this.smsPhoneWhitelistService = smsPhoneWhitelistService;
    }

    @PostConstruct
    public void initializeExecutorService() {
        genericExecutorService = Executors.newSingleThreadExecutor();
        triggeredExecutorService = Executors.newSingleThreadExecutor();
    }

    /**
     * Send batches of SMS messages to the SMS gateway (or intermediate gateway)
     **/
    @Override
    @CronTarget(jobName = JobName.SEND_MESSAGES_TO_SMS_GATEWAY)
    public void sendMessagesToGateway() throws JobExecutionException {
        int pageLimit = 200;
        List<Throwable> batchErrors = new ArrayList<>();
        long afterId = 0L;

        int reclaimedCount = this.smsMessageRepository.reclaimLegacyWaitingMessages(SmsMessageStatusType.PENDING.getValue(),
                SmsMessageStatusType.WAITING_FOR_DELIVERY_REPORT.getValue(), DateUtils.getLocalDateTimeOfTenant());
        if (reclaimedCount > 0) {
            log.info("Reclaimed {} legacy SMS messages stuck in WAITING (no gateway ACK stamp) back to PENDING", reclaimedCount);
        }

        while (true) {
            PageRequest pageRequest = PageRequest.of(0, pageLimit);
            org.springframework.data.domain.Page<SmsMessage> pendingMessages = this.smsMessageRepository
                    .findByStatusTypeAndIdGreaterThanOrderByIdAsc(SmsMessageStatusType.PENDING.getValue(), afterId, pageRequest);

            if (pendingMessages.getContent().isEmpty()) {
                break;
            }

            List<SmsMessage> toSendNotificationMessages = new ArrayList<>();
            Map<Long, List<SmsMessage>> messagesByProvider = new HashMap<>();

            for (SmsMessage smsData : pendingMessages) {
                afterId = smsData.getId();
                if (smsData.isNotification()) {
                    toSendNotificationMessages.add(smsData);
                } else if (smsData.getSmsCampaign() == null || smsData.getSmsCampaign().getProviderId() == null) {
                    batchErrors.add(new ConnectionFailureException(SmsCampaignConstants.SMS,
                            new IllegalStateException("SMS " + smsData.getId() + " has no campaign provider")));
                } else {
                    Long providerId = smsData.getSmsCampaign().getProviderId();
                    messagesByProvider.computeIfAbsent(providerId, k -> new ArrayList<>()).add(smsData);
                }
            }

            for (Map.Entry<Long, List<SmsMessage>> entry : messagesByProvider.entrySet()) {
                Long providerId = entry.getKey();
                Collection<SmsMessageApiQueueResourceData> apiQueue = toApiQueueResourceDatas(entry.getValue());
                try {
                    connectAndSendToIntermediateServer(apiQueue, providerId);
                } catch (Exception e) {
                    batchErrors.add(new ConnectionFailureException(SmsCampaignConstants.SMS, e));
                }
            }

            if (!toSendNotificationMessages.isEmpty()) {
                try {
                    this.notificationSenderService.sendNotification(toSendNotificationMessages);
                    markPendingMessagesAsWaitingForDeliveryReport(
                            toSendNotificationMessages.stream().map(SmsMessage::getId).toList());
                } catch (Exception e) {
                    batchErrors.add(new ConnectionFailureException(SmsCampaignConstants.SMS, e));
                }
            }
        }

        if (!batchErrors.isEmpty()) {
            throw new JobExecutionException(batchErrors);
        }
    }

    private void connectAndSendToIntermediateServer(Collection<SmsMessageApiQueueResourceData> apiQueueResourceData, Long providerId) {
        try {
            Collection<SmsMessageApiQueueResourceData> allowedMessages = this.smsPhoneWhitelistService
                    .filterAllowedOrMarkBlocked(apiQueueResourceData);
            if (allowedMessages == null || allowedMessages.isEmpty()) {
                log.info("No SMS messages remaining after QA whitelist filter for provider {}", providerId);
                return;
            }

            SmsProviderBatchRequest batchRequest = new SmsProviderBatchRequest(providerId, allowedMessages);
            String jsonPayload = new ObjectMapper().writeValueAsString(batchRequest);

            Map<String, Object> hostConfig = this.smsConfigUtils.getMessageGateWayRequestURI("send", jsonPayload);

            URI uri = (URI) hostConfig.get("uri");
            HttpEntity<?> entity = (HttpEntity<?>) hostConfig.get("entity");

            ResponseEntity<String> response = restTemplate.exchange(uri, HttpMethod.POST, entity, String.class);

            if (!response.getStatusCode().is2xxSuccessful()) {
                log.error("Unexpected response status: {}", response.getStatusCode());
                throw new ConnectionFailureException(SmsCampaignConstants.SMS);
            }

            List<Long> acceptedMessageIds = allowedMessages.stream().map(SmsMessageApiQueueResourceData::getInternalId).toList();
            markPendingMessagesAsWaitingForDeliveryReport(acceptedMessageIds);

            if (response.hasBody() && response.getBody() != null && !response.getBody().isBlank()) {
                // Push response to processor thread
                final FineractContext context = ThreadLocalContextUtil.getContext();
                genericExecutorService.execute(() -> {
                    ThreadLocalContextUtil.init(context); // set correct tenant/schema
                    try {
                        log.info("Processing SMS Response: {}", response.getBody());
                        processSmsGatewayResponse(response.getBody());
                    } catch (Exception e) {
                        log.error("Error in async SMS processing", e);
                    }
                });
            } else {
                log.info("SMS gateway accepted batch with status {} and no response body", response.getStatusCode());
            }

        } catch (Exception e) {
            log.error("Error sending SMS batch to intermediate server", e);
            throw new ConnectionFailureException(SmsCampaignConstants.SMS, e);
        }
    }

    @Transactional
    void markPendingMessagesAsWaitingForDeliveryReport(Collection<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return;
        }
        final int pendingStatus = SmsMessageStatusType.PENDING.getValue();
        final int waitingStatus = SmsMessageStatusType.WAITING_FOR_DELIVERY_REPORT.getValue();
        List<SmsMessage> toUpdate = new ArrayList<>();
        for (Long messageId : messageIds) {
            this.smsMessageRepository.findById(messageId).ifPresent(sms -> {
                if (sms.getStatusType() == pendingStatus) {
                    sms.updateStatus(waitingStatus);
                    toUpdate.add(sms);
                }
            });
        }
        if (!toUpdate.isEmpty()) {
            this.smsMessageRepository.saveAllAndFlush(toUpdate);
            log.info("Marked {} SMS messages as WAITING after gateway accept", toUpdate.size());
        }
    }

    @Transactional
    private void processSmsGatewayResponse(String responseBody) {
        try {
            Type listType = new TypeToken<List<Map<String, Object>>>() {
            }.getType();
            List<Map<String, Object>> responseList = new Gson().fromJson(responseBody, listType);

            for (Map<String, Object> item : responseList) {
                Object internalIdValue = item.get("id");
                if (internalIdValue == null) {
                    log.warn("SMS gateway response is missing internal ID: {}", item);
                    continue;
                }
                String status = item.get("status") == null ? null : String.valueOf(item.get("status"));
                if (status == null) {
                    log.warn("SMS gateway response is missing status for internal ID {}", internalIdValue);
                    continue;
                }
                Long internalId = parseInternalId(internalIdValue);
                String error = item.get("error") == null ? null : String.valueOf(item.get("error"));

                Optional<SmsMessage> optionalSms = smsMessageRepository.findById(internalId);
                if (optionalSms.isPresent()) {
                    SmsMessage sms = optionalSms.get();
                    sms.updateStatus(mapDeliveryStatusToEnum(status, sms.getStatusType()));
                    if (error != null || "FAILED".equalsIgnoreCase(status)) {
                        sms.setErrorMessage(error);
                    }
                    smsMessageRepository.saveAndFlush(sms);
                } else {
                    log.warn("SMS with internal ID {} not found", internalId);
                }
            }
            log.info("Processed {} SMS responses", responseList.size());
        } catch (Exception e) {
            log.error("Error processing SMS response", e);
        }
    }

    @Override
    public void sendTriggeredMessages(Map<SmsCampaign, Collection<SmsMessage>> smsDataMap) {
        try {
            if (!smsDataMap.isEmpty()) {
                for (Map.Entry<SmsCampaign, Collection<SmsMessage>> entry : smsDataMap.entrySet()) {
                    List<SmsMessage> toSaveMessages = new ArrayList<>();
                    List<SmsMessage> toSendNotificationMessages = new ArrayList<>();
                    Iterator<SmsMessage> smsMessageIterator = entry.getValue().iterator();
                    while (smsMessageIterator.hasNext()) {
                        SmsMessage smsMessage = smsMessageIterator.next();
                        smsMessage.updateStatus(SmsMessageStatusType.PENDING.getValue());
                        if (smsMessage.isNotification()) {
                            toSendNotificationMessages.add(smsMessage);
                        } else {
                            toSaveMessages.add(smsMessage);
                        }
                    }
                    if (!toSaveMessages.isEmpty()) {
                        List<SmsMessage> persistedMessages = this.smsMessageRepository.saveAllAndFlush(toSaveMessages);
                        Collection<SmsMessageApiQueueResourceData> apiQueueResourceDatas = toApiQueueResourceDatas(persistedMessages);
                        long providerId = entry.getKey().getProviderId();
                        AfterCommitExecutor.execute(() -> this.triggeredExecutorService
                                .execute(new SmsTask(apiQueueResourceDatas, providerId, ThreadLocalContextUtil.getContext())));
                    }
                    if (!toSendNotificationMessages.isEmpty()) {
                        List<SmsMessage> persistedNotifications = this.smsMessageRepository.saveAllAndFlush(toSendNotificationMessages);
                        this.notificationSenderService.sendNotification(persistedNotifications);
                        markPendingMessagesAsWaitingForDeliveryReport(persistedNotifications.stream().map(SmsMessage::getId).toList());
                    }

                }
            }
        } catch (Exception e) {
            log.error("Error occurred.", e);
        }
    }

    @Override
    public void sendTriggeredMessage(Collection<SmsMessage> smsMessages, long providerId) {
        try {
            StringBuilder request = new StringBuilder();
            for (SmsMessage smsMessage : smsMessages) {
                smsMessage.updateStatus(SmsMessageStatusType.PENDING.getValue());
            }
            List<SmsMessage> persistedMessages = this.smsMessageRepository.saveAllAndFlush(new ArrayList<>(smsMessages));
            Collection<SmsMessageApiQueueResourceData> apiQueueResourceDatas = toApiQueueResourceDatas(persistedMessages);
            request.append(SmsMessageApiQueueResourceData.toJsonString(apiQueueResourceDatas));
            log.info("Sending triggered SMS to specific provider with request - {}", request);
            AfterCommitExecutor.execute(() -> this.triggeredExecutorService
                    .execute(new SmsTask(apiQueueResourceDatas, providerId, ThreadLocalContextUtil.getContext())));
        } catch (Exception e) {
            log.error("Error occurred while sending triggered messages.", e);
        }
    }

    /**
     * get SMS message delivery reports from the SMS gateway (or intermediate gateway)
     **/
    @Override
    @Transactional
    @CronTarget(jobName = JobName.GET_DELIVERY_REPORTS_FROM_SMS_GATEWAY)
    public void getDeliveryReports() {
        int pageSize = 200;
        int offset = 0;

        while (true) {
            Page<Long> internalIdsPage = smsReadPlatformService.retrieveAllWaitingForDeliveryReport(pageSize, offset);
            List<Long> internalIds = internalIdsPage.getPageItems();

            if (internalIds.isEmpty()) {
                log.info("No SMS awaiting delivery report");
                break;
            }

            try {
                Map<String, Object> payload = new HashMap<>();
                payload.put("service", FINERACT_SERVICE_NAME);
                payload.put("internal_ids", internalIds);

                String jsonPayload = new Gson().toJson(payload);
                Map<String, Object> config = smsConfigUtils.getMessageGateWayRequestURI("report", jsonPayload);

                URI uri = (URI) config.get("uri");
                HttpEntity<?> entity = (HttpEntity<?>) config.get("entity");

                ResponseEntity<Collection<SmsMessageDeliveryReportData>> response = restTemplate.exchange(
                        uri, HttpMethod.POST, entity,
                        new ParameterizedTypeReference<>() {
                        }
                );

                Collection<SmsMessageDeliveryReportData> reports = response.getBody();
                if (reports == null || reports.isEmpty()) continue;

                for (SmsMessageDeliveryReportData report : reports) {
                    String deliveryStatus = report.getDeliveryStatus();
                    String errorMessage = report.getErrorMessage();

                    if ("PENDING".equalsIgnoreCase(deliveryStatus)) continue;

                    Optional<SmsMessage> smsOpt = smsMessageRepository.findById(report.getId());
                    if (smsOpt.isEmpty()) continue;

                    SmsMessage sms = smsOpt.get();
                    int newStatus = mapDeliveryStatusToEnum(deliveryStatus, sms.getStatusType());

                    if (sms.getStatusType() != newStatus) {
                        sms.updateStatus(newStatus);
                        sms.setExternalId(report.getExternalId());
                        if (report.getHasError()) {
                            sms.setErrorMessage(errorMessage);
                        }
                        smsMessageRepository.saveAndFlush(sms);
                        log.info("SMS ID {} status updated to {}", sms.getId(), newStatus);
                    }
                }

                log.info("{} delivery reports processed from SMS gateway.", reports.size());

            } catch (Exception ex) {
                log.error("Failed to fetch delivery reports", ex);
            }

            offset += pageSize;
            if (offset >= internalIdsPage.getTotalFilteredRecords()) break;

        }
    }

    private int mapDeliveryStatusToEnum(String deliveryStatus, int fallback) {
        return switch (deliveryStatus.toUpperCase()) {
            case "INVALID" -> SmsMessageStatusType.INVALID.getValue();
            case "SENT" -> SmsMessageStatusType.SENT.getValue();
            case "DELIVERED" -> SmsMessageStatusType.DELIVERED.getValue();
            case "FAILED", "EXPIRED" -> SmsMessageStatusType.FAILED.getValue();
            default -> fallback;
        };
    }

    private Long parseInternalId(Object internalIdValue) {
        if (internalIdValue instanceof Number number) {
            return number.longValue();
        }

        return new BigDecimal(String.valueOf(internalIdValue).trim()).longValueExact();
    }

    private Collection<SmsMessageApiQueueResourceData> toApiQueueResourceDatas(Collection<SmsMessage> smsMessages) {
        return smsMessages.stream()
                .map(smsMessage -> SmsMessageApiQueueResourceData.instance(smsMessage.getId(), null, smsMessage.getMobileNo(),
                        smsMessage.getMessage(), FINERACT_SERVICE_NAME))
                .toList();
    }


    class SmsTask implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final FineractContext context;
        private final Collection<SmsMessageApiQueueResourceData> apiQueueResourceDatas;
        private final long providerId;

        SmsTask(final Collection<SmsMessageApiQueueResourceData> apiQueueResourceDatas, final long providerId,
                final FineractContext context) {
            this.context = context;
            this.apiQueueResourceDatas = apiQueueResourceDatas;
            this.providerId = providerId;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            log.info("Using schema {}", ThreadLocalContextUtil.getTenant().getConnection().getSchemaName());
            try {
                connectAndSendToIntermediateServer(apiQueueResourceDatas, providerId);
            } catch (Exception e) {
                log.error("Triggered SMS send failed; messages remain PENDING for retry", e);
            }
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            log.info("Shutting down the ExecutorService");
        }
    }
}
