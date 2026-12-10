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
package org.apache.fineract.infrastructure.campaigns.whatsapp.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.africastalking.service.PhoneNumberNormalizer;
import org.apache.fineract.infrastructure.notifications.constants.NotificationPurpose;
import org.apache.fineract.infrastructure.notifications.data.NotificationCommand;
import org.apache.fineract.infrastructure.notifications.data.NotificationResult;
import org.apache.fineract.infrastructure.notifications.service.NotificationCommandService;
import org.apache.fineract.infrastructure.campaigns.whatsapp.constants.WhatsAppCampaignConstants;
import org.apache.fineract.infrastructure.campaigns.whatsapp.constants.WhatsAppCampaignStatus;
import org.apache.fineract.infrastructure.campaigns.whatsapp.constants.WhatsAppCampaignTriggerType;
import org.apache.fineract.infrastructure.campaigns.whatsapp.constants.WhatsAppMessageType;
import org.apache.fineract.infrastructure.campaigns.whatsapp.data.WhatsAppPreviewData;
import org.apache.fineract.infrastructure.campaigns.whatsapp.domain.WhatsAppCampaign;
import org.apache.fineract.infrastructure.campaigns.whatsapp.domain.WhatsAppCampaignRepository;
import org.apache.fineract.infrastructure.campaigns.whatsapp.exception.WhatsAppCampaignNotFoundException;
import org.apache.fineract.infrastructure.campaigns.whatsapp.serialization.WhatsAppCampaignValidator;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.dataqueries.data.GenericResultsetData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetColumnHeaderData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetRowData;
import org.apache.fineract.infrastructure.dataqueries.domain.Report;
import org.apache.fineract.infrastructure.dataqueries.domain.ReportRepository;
import org.apache.fineract.infrastructure.dataqueries.exception.ReportNotFoundException;
import org.apache.fineract.infrastructure.dataqueries.service.ReadReportingService;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.staff.domain.Staff;
import org.apache.fineract.organisation.staff.domain.StaffRepositoryWrapper;
import org.apache.fineract.portfolio.calendar.service.CalendarUtils;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WhatsAppCampaignWritePlatformServiceImpl implements WhatsAppCampaignWritePlatformService {

    private static final Logger LOG = LoggerFactory.getLogger(WhatsAppCampaignWritePlatformServiceImpl.class);

    private final PlatformSecurityContext context;
    private final WhatsAppCampaignRepository whatsAppCampaignRepository;
    private final WhatsAppCampaignValidator whatsAppCampaignValidator;
    private final ReportRepository reportRepository;
    private final FromJsonHelper fromJsonHelper;
    private final ReadReportingService readReportingService;
    private final NotificationCommandService notificationCommandService;
    private final ClientRepositoryWrapper clientRepositoryWrapper;
    private final StaffRepositoryWrapper staffRepositoryWrapper;
    private final PhoneNumberNormalizer phoneNumberNormalizer;
    private final WhatsAppCampaignSendRateLimiter sendRateLimiter;

    @Autowired
    public WhatsAppCampaignWritePlatformServiceImpl(final PlatformSecurityContext context,
            final WhatsAppCampaignRepository whatsAppCampaignRepository, final WhatsAppCampaignValidator whatsAppCampaignValidator,
            final ReportRepository reportRepository, final FromJsonHelper fromJsonHelper, final ReadReportingService readReportingService,
            final NotificationCommandService notificationCommandService, final ClientRepositoryWrapper clientRepositoryWrapper,
            final StaffRepositoryWrapper staffRepositoryWrapper, final PhoneNumberNormalizer phoneNumberNormalizer,
            final WhatsAppCampaignSendRateLimiter sendRateLimiter) {
        this.context = context;
        this.whatsAppCampaignRepository = whatsAppCampaignRepository;
        this.whatsAppCampaignValidator = whatsAppCampaignValidator;
        this.reportRepository = reportRepository;
        this.fromJsonHelper = fromJsonHelper;
        this.readReportingService = readReportingService;
        this.notificationCommandService = notificationCommandService;
        this.clientRepositoryWrapper = clientRepositoryWrapper;
        this.staffRepositoryWrapper = staffRepositoryWrapper;
        this.phoneNumberNormalizer = phoneNumberNormalizer;
        this.sendRateLimiter = sendRateLimiter;
    }

    @Transactional
    @Override
    public CommandProcessingResult create(final JsonCommand command) {
        return create(command.json());
    }

    @Transactional
    @Override
    public CommandProcessingResult create(final String json) {
        final String normalizedJson = ensureMessageDefault(json);
        this.context.authenticatedUser();
        this.whatsAppCampaignValidator.validateCreate(normalizedJson);
        final JsonCommand command = parseCommand(normalizedJson, null);
        try {
            final AppUser currentUser = this.context.authenticatedUser();
            final Long runReportId = command.longValueOfParameterNamed(WhatsAppCampaignValidator.runReportId);
            final Report report = this.reportRepository.findById(runReportId).orElseThrow(() -> new ReportNotFoundException(runReportId));
            final WhatsAppCampaign campaign = WhatsAppCampaign.createNew(currentUser, report, command);
            if (campaign.getRecurrenceStartDate() != null
                    && campaign.getRecurrenceStartDate().isBefore(DateUtils.getLocalDateTimeOfTenant())) {
                throw new GeneralPlatformDomainRuleException("error.msg.campaign.recurrenceStartDate.in.the.past",
                        "Recurrence start date cannot be the past date.", campaign.getRecurrenceStartDate());
            }
            this.whatsAppCampaignRepository.saveAndFlush(campaign);
            return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(campaign.getId()).build();
        } catch (final JpaSystemException | DataIntegrityViolationException dve) {
            handleDataIntegrityIssues(command, dve.getMostSpecificCause(), dve);
            return CommandProcessingResult.empty();
        }
    }

    @Transactional
    @Override
    public CommandProcessingResult update(final Long resourceId, final String json) {
        try {
            this.context.authenticatedUser();
            final String normalizedJson = ensureMessageDefault(json);
            final WhatsAppCampaign campaign = this.whatsAppCampaignRepository.findById(resourceId)
                    .orElseThrow(() -> new WhatsAppCampaignNotFoundException(resourceId));
            this.whatsAppCampaignValidator.validateForUpdate(normalizedJson, campaign.getMessageType());
            if (campaign.isActive()) {
                throw new GeneralPlatformDomainRuleException("error.msg.whatsapp.campaign.cannot.be.updated",
                        "Campaign with identifier " + resourceId + " cannot be updated as it is not in `Closed` state.", resourceId);
            }
            final JsonCommand command = parseCommand(normalizedJson, resourceId);
            final Map<String, Object> changes = campaign.update(command);
            if (changes.containsKey(WhatsAppCampaignValidator.runReportId)) {
                final Long newValue = command.longValueOfParameterNamed(WhatsAppCampaignValidator.runReportId);
                final Report report = this.reportRepository.findById(newValue).orElseThrow(() -> new ReportNotFoundException(newValue));
                campaign.updateBusinessRuleId(report);
            }
            if (!changes.isEmpty()) {
                this.whatsAppCampaignRepository.saveAndFlush(campaign);
            }
            return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(resourceId).with(changes).build();
        } catch (final JpaSystemException | DataIntegrityViolationException dve) {
            final JsonCommand command = parseCommand(ensureMessageDefault(json), resourceId);
            handleDataIntegrityIssues(command, dve.getMostSpecificCause(), dve);
            return CommandProcessingResult.empty();
        }
    }

    @Transactional
    @Override
    public CommandProcessingResult delete(final Long resourceId) {
        this.context.authenticatedUser();
        final WhatsAppCampaign campaign = this.whatsAppCampaignRepository.findById(resourceId)
                .orElseThrow(() -> new WhatsAppCampaignNotFoundException(resourceId));
        campaign.delete();
        this.whatsAppCampaignRepository.saveAndFlush(campaign);
        return new CommandProcessingResultBuilder().withEntityId(campaign.getId()).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult activate(final Long campaignId, final String json) {
        final AppUser currentUser = this.context.authenticatedUser();
        this.whatsAppCampaignValidator.validateActivation(json);
        final WhatsAppCampaign campaign = this.whatsAppCampaignRepository.findById(campaignId)
                .orElseThrow(() -> new WhatsAppCampaignNotFoundException(campaignId));
        final JsonCommand command = parseCommand(json, campaignId);
        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        final LocalDate activationDate = command.localDateValueOfParameterNamed(WhatsAppCampaignValidator.activationDateParamName);
        campaign.activate(currentUser, fmt, activationDate);
        this.whatsAppCampaignRepository.saveAndFlush(campaign);

        if (campaign.isSchedule()) {
            LocalDateTime nextTriggerDate;
            if (campaign.getRecurrenceStartDateTime().isBefore(DateUtils.getLocalDateTimeOfTenant())) {
                nextTriggerDate = CalendarUtils.getNextRecurringDate(campaign.getRecurrence(), campaign.getRecurrenceStartDate(),
                        DateUtils.getLocalDateTimeOfTenant());
            } else {
                nextTriggerDate = campaign.getRecurrenceStartDate();
            }
            campaign.setNextTriggerDate(nextTriggerDate);
            this.whatsAppCampaignRepository.saveAndFlush(campaign);
        }

        if (campaign.isDirect()) {
            insertDirectCampaignIntoOutboundTable(campaign);
        }

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(campaign.getId()).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult close(final Long campaignId, final String json) {
        final AppUser currentUser = this.context.authenticatedUser();
        this.whatsAppCampaignValidator.validateClosedDate(json);
        final WhatsAppCampaign campaign = this.whatsAppCampaignRepository.findById(campaignId)
                .orElseThrow(() -> new WhatsAppCampaignNotFoundException(campaignId));
        final JsonCommand command = parseCommand(json, campaignId);
        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        final LocalDate closureDate = command.localDateValueOfParameterNamed(WhatsAppCampaignValidator.closureDateParamName);
        campaign.close(currentUser, fmt, closureDate);
        this.whatsAppCampaignRepository.saveAndFlush(campaign);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(campaign.getId()).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult reactivate(final Long campaignId, final String json) {
        this.whatsAppCampaignValidator.validateActivation(json);
        final AppUser currentUser = this.context.authenticatedUser();
        final WhatsAppCampaign campaign = this.whatsAppCampaignRepository.findById(campaignId)
                .orElseThrow(() -> new WhatsAppCampaignNotFoundException(campaignId));
        final JsonCommand command = parseCommand(json, campaignId);
        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        final LocalDate reactivationDate = command.localDateValueOfParameterNamed(WhatsAppCampaignValidator.activationDateParamName);
        campaign.reactivate(currentUser, fmt, reactivationDate);
        if (campaign.isDirect()) {
            insertDirectCampaignIntoOutboundTable(campaign);
        } else if (campaign.isSchedule()) {
            LocalDateTime nextTriggerDate;
            if (campaign.getRecurrenceStartDateTime().isBefore(DateUtils.getLocalDateTimeOfTenant())) {
                nextTriggerDate = CalendarUtils.getNextRecurringDate(campaign.getRecurrence(), campaign.getRecurrenceStartDate(),
                        DateUtils.getLocalDateTimeOfTenant());
            } else {
                nextTriggerDate = campaign.getRecurrenceStartDate();
            }
            campaign.setNextTriggerDate(nextTriggerDate);
        }
        this.whatsAppCampaignRepository.saveAndFlush(campaign);

        return new CommandProcessingResultBuilder().withEntityId(campaign.getId()).build();
    }

    @Override
    public WhatsAppPreviewData preview(final String json) {
        this.context.authenticatedUser();
        this.whatsAppCampaignValidator.validatePreview(json);
        final JsonElement element = this.fromJsonHelper.parse(json);
        final JsonElement paramValueElement = this.fromJsonHelper.extractJsonObjectNamed(WhatsAppCampaignValidator.paramValue, element);
        final String paramValueJson = paramValueElement.toString();
        final JsonArray mappingArray = this.fromJsonHelper.extractJsonArrayNamed(WhatsAppCampaignValidator.bodyVariableMapping, element);
        final String bodyVariableMappingJson = mappingArray != null ? mappingArray.toString() : "[]";
        final String atTemplateNameValue = this.fromJsonHelper.extractStringNamed(WhatsAppCampaignValidator.atTemplateName, element);
        final String languageCodeValue = this.fromJsonHelper.extractStringNamed(WhatsAppCampaignValidator.languageCode, element);
        final String messageTypeValue = this.fromJsonHelper.parameterExists(WhatsAppCampaignValidator.messageType, element)
                ? this.fromJsonHelper.extractStringNamed(WhatsAppCampaignValidator.messageType, element)
                : WhatsAppMessageType.TEMPLATE.name();
        final boolean isFreeform = WhatsAppMessageType.FREEFORM.name().equalsIgnoreCase(messageTypeValue);
        final String freeformMessage = this.fromJsonHelper.extractStringNamed(WhatsAppCampaignValidator.message, element);

        try {
            final HashMap<String, String> campaignParams = new ObjectMapper().readValue(paramValueJson,
                    new TypeReference<HashMap<String, String>>() {});
            final HashMap<String, String> queryParamForRunReport = new ObjectMapper().readValue(paramValueJson,
                    new TypeReference<HashMap<String, String>>() {});
            final String reportName = campaignParams.get("reportName");
            final List<HashMap<String, Object>> runReportObject = getRunReportByServiceImpl(reportName, queryParamForRunReport);

            int enqueueable = 0;
            int skipped = 0;
            if (runReportObject != null) {
                for (final HashMap<String, Object> row : runReportObject) {
                    if (isEnqueueablePreviewRow(row, bodyVariableMappingJson, isFreeform, freeformMessage)) {
                        enqueueable++;
                    } else {
                        skipped++;
                    }
                }
            }

            if (runReportObject != null && !runReportObject.isEmpty()) {
                final HashMap<String, Object> entry = runReportObject.get(0);
                final List<String> bodyValues = WhatsAppTemplateVariableMapper.toBodyValues(bodyVariableMappingJson, entry);
                final String previewMessage = isFreeform ? previewFreeformMessage(freeformMessage, entry)
                        : buildPreviewMessage(atTemplateNameValue, languageCodeValue, bodyValues);
                return new WhatsAppPreviewData(bodyValues, previewMessage, enqueueable, skipped);
            }
            final List<String> emptyValues = WhatsAppTemplateVariableMapper.toBodyValues(bodyVariableMappingJson, Map.of());
            final String fallback = isFreeform ? previewFreeformMessage(StringUtils.defaultString(freeformMessage), Map.of())
                    : "Report preview requires valid parameters. Template: " + atTemplateNameValue + " (" + languageCodeValue + ")";
            return new WhatsAppPreviewData(emptyValues, fallback, enqueueable, skipped);
        } catch (final IOException e) {
            LOG.error("Error generating WhatsApp campaign preview.", e);
            final List<String> emptyValues = WhatsAppTemplateVariableMapper.toBodyValues(bodyVariableMappingJson, Map.of());
            return new WhatsAppPreviewData(emptyValues, "Report preview requires valid parameters.", 0, 0);
        }
    }

    private boolean isEnqueueablePreviewRow(final HashMap<String, Object> entry, final String bodyVariableMappingJson,
            final boolean isFreeform, final String freeformMessage) {
        final Object mobileNo = entry.get("mobileNo");
        final String phoneNumber = mobileNo == null ? null : this.phoneNumberNormalizer.normalize(mobileNo.toString());
        if (StringUtils.isBlank(phoneNumber)) {
            return false;
        }
        if (isFreeform) {
            return WhatsAppFreeformMessageResolver.resolveStrict(freeformMessage, entry).isComplete();
        }
        return WhatsAppTemplateVariableMapper.toBodyValuesStrict(bodyVariableMappingJson, entry).isComplete();
    }

    static String previewFreeformMessage(final String message, final Map<String, Object> entry) {
        final WhatsAppFreeformMessageResolver.ResolveResult result = WhatsAppFreeformMessageResolver.resolveStrict(message, entry);
        return result.isComplete() ? result.getResolvedMessage()
                : "Freeform preview unavailable: unresolved values: " + String.join(", ", result.getUnresolvedKeys());
    }

    private String buildPreviewMessage(final String atTemplateName, final String languageCode, final List<String> bodyValues) {
        return "Template: " + atTemplateName + " (" + languageCode + ") body=" + bodyValues;
    }

    @Override
    @CronTarget(jobName = JobName.UPDATE_WHATSAPP_OUTBOUND_WITH_CAMPAIGN_MESSAGE)
    public void storeTemplateMessageIntoWhatsAppOutboundTable() throws JobExecutionException {
        final Collection<WhatsAppCampaign> campaigns = this.whatsAppCampaignRepository
                .findByTriggerTypeAndStatus(WhatsAppCampaignTriggerType.SCHEDULE.getValue(), WhatsAppCampaignStatus.ACTIVE.getValue());
        if (campaigns == null) {
            return;
        }
        final List<Throwable> errors = new ArrayList<>();
        for (final WhatsAppCampaign campaign : campaigns) {
            final LocalDateTime tenantDateNow = tenantDateTime();
            final LocalDateTime nextTriggerDate = campaign.getNextTriggerDate();
            if (nextTriggerDate == null) {
                continue;
            }
            LOG.info("WhatsApp campaign schedule check tenant={} trigger={} job={}", tenantDateNow, nextTriggerDate,
                    JobName.UPDATE_WHATSAPP_OUTBOUND_WITH_CAMPAIGN_MESSAGE.name());
            if (nextTriggerDate.isBefore(tenantDateNow)) {
                try {
                    insertDirectCampaignIntoOutboundTable(campaign);
                    // Only advance after enqueue completed without materialization failure.
                    updateTriggerDates(campaign.getId());
                } catch (final RuntimeException e) {
                    LOG.error("WhatsApp campaign {} outbound materialization failed; trigger not advanced", campaign.getId(), e);
                    errors.add(e);
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    private void updateTriggerDates(final Long campaignId) {
        final WhatsAppCampaign campaign = this.whatsAppCampaignRepository.findById(campaignId)
                .orElseThrow(() -> new WhatsAppCampaignNotFoundException(campaignId));
        final LocalDateTime previousNext = campaign.getNextTriggerDate();
        campaign.setLastTriggerDate(previousNext);
        LocalDateTime nextRuntime = CalendarUtils.getNextRecurringDate(campaign.getRecurrence(), campaign.getNextTriggerDate(),
                previousNext);
        if (nextRuntime.isBefore(DateUtils.getLocalDateTimeOfTenant())) {
            nextRuntime = CalendarUtils.getNextRecurringDate(campaign.getRecurrence(), campaign.getNextTriggerDate(),
                    DateUtils.getLocalDateTimeOfTenant());
        }
        campaign.setNextTriggerDate(nextRuntime);
        this.whatsAppCampaignRepository.saveAndFlush(campaign);
    }

    private LocalDateTime tenantDateTime() {
        LocalDateTime today = LocalDateTime.now(DateUtils.getDateTimeZoneOfTenant());
        final FineractPlatformTenant tenant = ThreadLocalContextUtil.getTenant();
        if (tenant != null) {
            final ZoneId zone = ZoneId.of(tenant.getTimezoneId());
            today = LocalDateTime.now(zone);
        }
        return today;
    }

    void insertDirectCampaignIntoOutboundTable(final WhatsAppCampaign campaign) {
        final List<HashMap<String, Object>> runReportObject;
        try {
            final HashMap<String, String> campaignParams = new ObjectMapper().readValue(campaign.getParamValue(),
                    new TypeReference<HashMap<String, String>>() {});

            final HashMap<String, String> queryParamForRunReport = new ObjectMapper().readValue(campaign.getParamValue(),
                    new TypeReference<HashMap<String, String>>() {});

            runReportObject = getRunReportByServiceImpl(campaignParams.get("reportName"), queryParamForRunReport);
        } catch (final IOException | RuntimeException e) {
            LOG.error("Error running audience report for WhatsApp campaign {}.", campaign.getId(), e);
            throw new GeneralPlatformDomainRuleException("error.msg.whatsapp.campaign.materialization.failed",
                    "WhatsApp campaign " + campaign.getId() + " audience report failed: " + e.getMessage());
        }

        if (runReportObject == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.whatsapp.campaign.materialization.failed",
                    "WhatsApp campaign " + campaign.getId() + " audience report returned no result set");
        }

        int enqueued = 0;
        int skipped = 0;
        int rowFailures = 0;
        for (final HashMap<String, Object> entry : runReportObject) {
            try {
                if (enqueueCampaignRow(campaign, entry)) {
                    enqueued++;
                } else {
                    skipped++;
                }
            } catch (final IOException | RuntimeException e) {
                skipped++;
                rowFailures++;
                LOG.error("Skipping recipient for WhatsApp campaign {}; the remaining recipients are unaffected.", campaign.getId(), e);
            }
        }
        LOG.info("WhatsApp campaign {} enqueued {} message(s), skipped {}.", campaign.getId(), enqueued, skipped);
        if (!runReportObject.isEmpty() && enqueued == 0 && rowFailures > 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.whatsapp.campaign.enqueue.failed",
                    "WhatsApp campaign " + campaign.getId() + " failed to enqueue any of " + runReportObject.size() + " recipient(s)");
        }
    }

    private boolean enqueueCampaignRow(final WhatsAppCampaign campaign, final HashMap<String, Object> entry) throws IOException {
        final Object mobileNo = entry.get("mobileNo");
        final String phoneNumber = mobileNo == null ? null : this.phoneNumberNormalizer.normalize(mobileNo.toString());
        if (StringUtils.isBlank(phoneNumber)) {
            LOG.warn("Skipping recipient with a missing or unusable mobile number for WhatsApp campaign {}.", campaign.getId());
            return false;
        }

        final String triggerInstant = campaign.getNextTriggerDate() != null ? campaign.getNextTriggerDate().toString()
                : DateUtils.getLocalDateTimeOfTenant().toString();
        final String idempotencyKey = buildCampaignIdempotencyKey(campaign.getId(), phoneNumber, triggerInstant);

        final NotificationCommand command;
        if (campaign.getMessageType() == WhatsAppMessageType.FREEFORM) {
            final WhatsAppFreeformMessageResolver.ResolveResult freeform = WhatsAppFreeformMessageResolver
                    .resolveStrict(campaign.getMessage(), entry);
            if (!freeform.isComplete()) {
                LOG.warn("Skipping recipient for WhatsApp campaign {}: unresolved FREEFORM placeholders {}", campaign.getId(),
                        freeform.getUnresolvedKeys());
                return false;
            }
            Client client = null;
            Staff staff = null;
            final Long recipientId = extractRecipientId(entry.get("id"));
            if (recipientId != null) {
                if (campaign.isStaffCampaign()) {
                    staff = this.staffRepositoryWrapper.findOneWithNotFoundDetection(recipientId);
                } else {
                    client = this.clientRepositoryWrapper.findOneWithNotFoundDetection(recipientId);
                }
            }
            this.sendRateLimiter.acquire();
            // Queue PENDING only — dispatch job sends to AT once; deterministic key prevents double-send on job retry.
            command = NotificationCommand.freeformWhatsApp(NotificationPurpose.CAMPAIGN, phoneNumber, campaign.getRecipientType(), client,
                    staff, freeform.getResolvedMessage(), campaign.getId(), false, idempotencyKey);
        } else {
            final WhatsAppTemplateVariableMapper.MappingResult mapping = WhatsAppTemplateVariableMapper
                    .toBodyValuesStrict(campaign.getBodyVariableMapping(), entry);
            if (!mapping.isComplete()) {
                LOG.warn("Skipping recipient for WhatsApp campaign {}: incomplete TEMPLATE bodyValues {}", campaign.getId(),
                        mapping.getUnresolvedKeys());
                return false;
            }
            final List<String> bodyValues = mapping.getBodyValues();
            final String templateBodyValuesJson = new ObjectMapper().writeValueAsString(bodyValues);
            final String auditMessageBody = bodyValues.isEmpty() ? campaign.getMessage() : String.join("|", bodyValues);
            Client client = null;
            Staff staff = null;
            final Long recipientId = extractRecipientId(entry.get("id"));
            if (recipientId != null) {
                if (campaign.isStaffCampaign()) {
                    staff = this.staffRepositoryWrapper.findOneWithNotFoundDetection(recipientId);
                } else {
                    client = this.clientRepositoryWrapper.findOneWithNotFoundDetection(recipientId);
                }
            }
            this.sendRateLimiter.acquire();
            command = NotificationCommand.templateWhatsApp(NotificationPurpose.CAMPAIGN, phoneNumber, campaign.getRecipientType(), client,
                    staff, campaign.getAtTemplateName(), campaign.getLanguageCode(), templateBodyValuesJson, auditMessageBody,
                    campaign.getId(), false, idempotencyKey);
        }
        final NotificationResult result = notificationCommandService.send(command);
        return result.isAccepted();
    }

    static String buildCampaignIdempotencyKey(final Long campaignId, final String phoneNumber, final String triggerInstant) {
        final String raw = campaignId + "|" + phoneNumber + "|" + triggerInstant;
        return StringUtils.left(raw, 100);
    }

    private static Long extractRecipientId(final Object rawId) {
        if (rawId == null || rawId.toString().isBlank()) {
            return null;
        }
        if (rawId instanceof Number) {
            return ((Number) rawId).longValue();
        }
        return Long.parseLong(rawId.toString().trim());
    }

    private List<HashMap<String, Object>> getRunReportByServiceImpl(final String reportName, final Map<String, String> queryParams) {
        final String reportType = "report";
        // Strip "R_" prefix from parameter keys so they match ${officeId} style placeholders in report SQL,
        // aligning with SMS campaign behavior where plain keys are used (no R_ prefix).
        final Map<String, String> normalizedParams = new HashMap<>();
        for (final Map.Entry<String, String> entry : queryParams.entrySet()) {
            final String key = entry.getKey();
            final String normalizedKey = key.startsWith("R_") ? key.substring(2) : key;
            normalizedParams.put(normalizedKey, entry.getValue());
        }
        final GenericResultsetData results = this.readReportingService.retrieveGenericResultSetForSmsEmailCampaign(reportName, reportType,
                normalizedParams);
        // Map rows directly — avoid generateJsonFromGenericResultsetData + Jackson parse, which breaks on
        // unescaped control characters (tabs/newlines) common in stretchy-report string columns.
        final List<ResultsetColumnHeaderData> columnHeaders = results.getColumnHeaders();
        final List<HashMap<String, Object>> resultList = new ArrayList<>();
        if (columnHeaders == null || results.getData() == null) {
            return resultList;
        }
        for (final ResultsetRowData rowData : results.getData()) {
            final List<String> row = rowData.getRow();
            if (row == null) {
                continue;
            }
            final HashMap<String, Object> entry = new HashMap<>();
            for (int j = 0; j < columnHeaders.size() && j < row.size(); j++) {
                entry.put(columnHeaders.get(j).getColumnName(), row.get(j));
            }
            resultList.add(entry);
        }
        return resultList;
    }

    private JsonCommand parseCommand(final String json, final Long resourceId) {
        final JsonElement element = this.fromJsonHelper.parse(json);
        return JsonCommand.from(json, element, this.fromJsonHelper, WhatsAppCampaignConstants.RESOURCE_NAME, resourceId, null, null, null,
                null, null, null, null, null, null, null);
    }

    private String ensureMessageDefault(final String json) {
        final JsonObject jsonObject = JsonParser.parseString(json).getAsJsonObject();
        if (!jsonObject.has(WhatsAppCampaignValidator.message) || jsonObject.get(WhatsAppCampaignValidator.message).isJsonNull()) {
            jsonObject.addProperty(WhatsAppCampaignValidator.message, "");
        }
        return jsonObject.toString();
    }

    private void handleDataIntegrityIssues(final JsonCommand command, final Throwable realCause, final Exception dve) {
        final String message = realCause == null ? "" : StringUtils.defaultString(realCause.getMessage());
        if (StringUtils.containsIgnoreCase(message, "campaign_name")) {
            final String campaignName = command.stringValueOfParameterNamed(WhatsAppCampaignValidator.campaignName);
            throw new PlatformDataIntegrityException("error.msg.whatsapp.campaign.duplicate.name",
                    "A WhatsApp campaign with name `" + campaignName + "` already exists", "campaignName", campaignName);
        }
        LOG.error("Unknown WhatsApp campaign data integrity issue.", dve);
        throw new PlatformDataIntegrityException("error.msg.whatsapp.campaign.unknown.data.integrity.issue",
                "Unknown data integrity issue with resource: " + message);
    }
}
