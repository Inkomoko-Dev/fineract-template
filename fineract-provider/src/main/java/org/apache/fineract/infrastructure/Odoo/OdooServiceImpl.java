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
package org.apache.fineract.infrastructure.Odoo;

import com.google.common.base.Splitter;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.MalformedURLException;
import java.net.URL;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.annotation.PostConstruct;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.collections.CollectionUtils;
import org.apache.fineract.accounting.journalentry.domain.JournalEntry;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryRepository;
import org.apache.fineract.accounting.journalentry.data.JournalData;
import org.apache.fineract.accounting.journalentry.data.JournalItemData;
import org.apache.fineract.accounting.provisioning.data.ProvisionBatchJournalData;
import org.apache.fineract.accounting.provisioning.domain.ProvisionBatchJournal;
import org.apache.fineract.accounting.provisioning.domain.ProvisionBatchJournalLine;
import org.apache.fineract.accounting.provisioning.domain.ProvisionBatchJournalRepository;
import org.apache.fineract.accounting.provisioning.domain.ProvisionBatchStatus;
import org.apache.fineract.infrastructure.Odoo.event.ClientEventPublisher;
import org.apache.fineract.infrastructure.Odoo.event.JournalEntryEventPublisher;
import org.apache.fineract.infrastructure.Odoo.exception.OdooFailedException;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.persistence.AfterCommitExecutor;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.ingestion.LogReporter;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.client.api.ClientApiConstants;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.portfolio.client.domain.FailedClientCreationOnDataMigration;
import org.apache.fineract.portfolio.client.domain.FailedClientCreationOnDataMigrationRepository;
import org.apache.fineract.portfolio.client.domain.LegalForm;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionNotPostedToOdooInstanceData;
import org.apache.fineract.portfolio.loanaccount.domain.FailedLoanCreationOnDataMigration;
import org.apache.fineract.portfolio.loanaccount.domain.FailedLoanCreationOnDataMigrationRepository;
import org.apache.fineract.portfolio.loanaccount.domain.FailedLoanRepaymentOnDataMigration;
import org.apache.fineract.portfolio.loanaccount.domain.FailedLoanRepaymentOnDataMigrationRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanHistoricalPenaltyWaiverRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.service.EntityDisbursementDefaultsService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.useradministration.domain.AppUserRepository;
import org.apache.xmlrpc.XmlRpcException;
import org.apache.xmlrpc.client.XmlRpcClient;
import org.apache.xmlrpc.client.XmlRpcClientConfigImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static java.nio.charset.StandardCharsets.UTF_8;

@Service
@SuppressWarnings({ "unchecked", "rawtypes", "cast" })
public class OdooServiceImpl implements OdooService {

    private static final Logger LOG = LoggerFactory.getLogger(OdooServiceImpl.class);
    public static final String FORM_URL_CONTENT_TYPE = "Content-Type";
    private static final long AUTH_FAILURE_LOG_INTERVAL_MS = 60_000L;

    @Value("${fineract.integrations.odoo.db}")
    private String odooDB;

    @Value("${fineract.integrations.odoo.username}")
    private String username;

    @Value("${fineract.integrations.odoo.password}")
    private String password;

    @Value("${fineract.integrations.odoo.url}")
    private String url;

    @Value("${fineract.integrations.celery.url}")
    private String celeryUrl;

    @Value("${app.local-ip}")
    private String localIpAddress;

    @Value("${fineract.integrations.integration-layer.enabled}")
    private Boolean integrationLayerEnabled;

    @Value("${fineract.integrations.integration-layer.base-url}")
    private String integrationLayerBaseUrl;

    @Value("${fineract.integrations.integration-layer.api-key}")
    private String integrationLayerApiKey;

    @Value("${fineract.integrations.integration-layer.delivery-mode}")
    private String integrationLayerDeliveryMode;

    @Autowired
    private ObjectProvider<JournalEntryEventPublisher> journalEntryEventPublisher;
    @Autowired
    private ObjectProvider<ClientEventPublisher> clientEventPublisher;
    @Autowired
    private LogReporter logReporter;
    @Autowired
    private OdooJournalDispatchClaim dispatchClaim;
    private ClientRepositoryWrapper clientRepository;
    private ConfigurationDomainService configurationDomainService;

    private final JournalEntryRepository journalEntryRepository;
    private final LoanReadPlatformService loanReadPlatformService;
    private final LoanTransactionRepository loanTransactionRepository;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final EntityDisbursementDefaultsService entityDisbursementDefaultsService;
    private final LoanHistoricalPenaltyWaiverRepository loanHistoricalPenaltyWaiverRepository;
    private final AfterCommitExecutor afterCommitExecutor;
    private ExecutorService genericExecutorService;
    private FailedClientCreationOnDataMigrationRepository failedClientCreationOnDataMigrationRepository;
    private FailedLoanCreationOnDataMigrationRepository failedLoanCreationOnDataMigrationRepository;
    private FailedLoanRepaymentOnDataMigrationRepository failedLoanRepaymentOnDataMigrationRepository;
    private final ProvisionBatchJournalRepository provisionBatchJournalRepository;
    private final AppUserRepository appUserRepository;

    /** Reused across posts — building SSL + OkHttpClient per call was expensive under load. */
    private OkHttpClient celeryHttpClient;
    private OkHttpClient integrationLayerHttpClient;
    private final AtomicLong lastAuthFailureLogAtMs = new AtomicLong(0);

    @Autowired
    public OdooServiceImpl(ClientRepositoryWrapper clientRepository, ConfigurationDomainService configurationDomainService,
            JournalEntryRepository journalEntryRepository, LoanReadPlatformService loanReadPlatformService,
            LoanTransactionRepository loanTransactionRepository, LoanRepositoryWrapper loanRepositoryWrapper,
            EntityDisbursementDefaultsService entityDisbursementDefaultsService,
            LoanHistoricalPenaltyWaiverRepository loanHistoricalPenaltyWaiverRepository, AfterCommitExecutor afterCommitExecutor,
            FailedClientCreationOnDataMigrationRepository failedClientCreationOnDataMigrationRepository,
            FailedLoanCreationOnDataMigrationRepository failedLoanCreationOnDataMigrationRepository,
            FailedLoanRepaymentOnDataMigrationRepository failedLoanRepaymentOnDataMigrationRepository,
            ProvisionBatchJournalRepository provisionBatchJournalRepository, AppUserRepository appUserRepository) {
        this.clientRepository = clientRepository;
        this.configurationDomainService = configurationDomainService;
        this.journalEntryRepository = journalEntryRepository;
        this.loanReadPlatformService = loanReadPlatformService;
        this.loanTransactionRepository = loanTransactionRepository;
        this.loanRepositoryWrapper = loanRepositoryWrapper;
        this.entityDisbursementDefaultsService = entityDisbursementDefaultsService;
        this.loanHistoricalPenaltyWaiverRepository = loanHistoricalPenaltyWaiverRepository;
        this.afterCommitExecutor = afterCommitExecutor;
        this.failedClientCreationOnDataMigrationRepository = failedClientCreationOnDataMigrationRepository;
        this.failedLoanCreationOnDataMigrationRepository = failedLoanCreationOnDataMigrationRepository;
        this.failedLoanRepaymentOnDataMigrationRepository = failedLoanRepaymentOnDataMigrationRepository;
        this.provisionBatchJournalRepository = provisionBatchJournalRepository;
        this.appUserRepository = appUserRepository;
    }

    @PostConstruct
    public void initializeExecutorService() {
        genericExecutorService = Executors.newSingleThreadExecutor();
        this.celeryHttpClient = new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build();
        this.integrationLayerHttpClient = new OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    @Override
    public Integer loginToOddo() {
        try {
            final XmlRpcClientConfigImpl commonConfig = new XmlRpcClientConfigImpl();
            final XmlRpcClient client = new XmlRpcClient();
            commonConfig.setServerURL(new URL(String.format("%s/xmlrpc/2/common", url)));

            Object uid = (Object) client.execute(commonConfig, "authenticate",
                    Arrays.asList(odooDB, username, password, Collections.emptyMap()));
            if (!uid.equals(false)) {
                LOG.debug("Odoo Authentication successful uid={}", uid);
                return (Integer) uid;
            } else {
                LOG.error("Odoo Authentication failed");
                return 0;
            }
        } catch (Exception e) {
            LOG.error(e.getMessage());
        }
        return 0;
    }

    @SuppressWarnings({ "unchecked", "rawtypes", "cast" })
    @Override
    public Integer createCustomerToOddo(Client client) {
        try {
            final Integer uid = loginToOddo();
            if (uid > 0) {
                XmlRpcClient models = getCommonConfig();
                // Create client
                Integer partnerId = getPartner(client.getId(), uid, models);
                if (partnerId == null) {
                    Map<String, Object> map = new HashMap<>();
                    map.put("name", client.getDisplayName());
                    map.put("mobile", client.getMobileNo() != null ? client.getMobileNo() : false);
                    map.put("customer_rank", 1);
                    map.put("fineract_customer_id", client.getId().toString() != null ? client.getId().toString() : false);
                    map.put("is_company", LegalForm.fromInt(client.getLegalForm().intValue()).isEntity() ? true : false);

                    final Integer id = (Integer) models.execute("execute_kw",
                            Arrays.asList(odooDB, uid, password, "res.partner", "create", Arrays.asList(map)));
                    if (id != null) {
                        LOG.info("Odoo Client created with id " + id);
                    }
                    return id;
                }
            }
        } catch (XmlRpcException e) {
            throw new OdooFailedException(e);
        }
        return null;
    }

    private Integer getPartner(Long clientId, Integer uid, XmlRpcClient models) {

        try {
            if (uid > 0) {
                List partners;
                Map<String, Object> map = new HashMap<>();
                map.put("fields", Arrays.asList("id", "name", "email"));
                map.put("limit", 5);

                if (clientId != null) {
                    partners = Arrays.asList(
                            (Object[]) models.execute("execute_kw", Arrays.asList(odooDB, uid, password, "res.partner", "search_read",
                                    Arrays.asList(Arrays.asList(Arrays.asList("fineract_customer_id", "=", clientId.intValue()))), map)));
                    Integer partnerId = null;
                    if (partners != null && partners.size() > 0) {
                        HashMap partner = (HashMap) partners.get(0);
                        partnerId = (Integer) partner.get("id");
                    }
                    return partnerId;
                }
            }
        } catch (XmlRpcException e) {
            throw new OdooFailedException(e);
        }
        return null;
    }

    private XmlRpcClient getCommonConfig() {
        XmlRpcClient models;
        models = new XmlRpcClient() {

            {
                setConfig(new XmlRpcClientConfigImpl() {

                    {
                        try {
                            setServerURL(new URL(String.format("%s/xmlrpc/2/object", url)));
                        } catch (MalformedURLException e) {
                            throw new RuntimeException(e);
                        }
                    }
                });
            }
        };
        return models;
    }

    @Override
    @CronTarget(jobName = JobName.POST_CUSTOMERS_TO_ODDO)
    public void postClientsToOddo() throws JobExecutionException {
        Boolean isOdooEnabled = this.configurationDomainService.isOdooIntegrationEnabled();
        if (isOdooEnabled && integrationLayerEnabled) {
            syncClientsToOdoo(this.clientRepository.getClientByIsOdooPosted(false));
            return;
        }
        if (isOdooEnabled) {
            List<Client> clients = this.clientRepository.getClientByIsOdooPosted(false);

            List<Throwable> errors = new ArrayList<>();

            if (clients != null && clients.size() > 0) {
                for (Client client : clients) {
                    try {
                        Integer id = createCustomerToOddo(client);
                        if (id != null) {
                            client.setOdooCustomerPosted(true);
                            client.setOdooCustomerId(id);
                            this.clientRepository.saveAndFlush(client);
                        }
                    } catch (Exception e) {
                        Throwable realCause = e;
                        if (e.getCause() != null) {
                            realCause = e.getCause();
                        }
                        LOG.error("Error occurred while posting client to Odoo with id " + client.getId() + " message "
                                + realCause.getMessage());
                        errors.add(realCause);
                    }
                }
            }

            if (errors.size() > 0) {
                throw new JobExecutionException(errors);
            }
        }
    }

    @Override
    public Boolean updateCustomerToOddo(Client client) {
        try {
            final Integer uid = loginToOddo();
            if (uid > 0) {
                XmlRpcClient models = getCommonConfig();
                Integer partnerId = getPartner(client.getId(), uid, models);
                // Update client
                if (partnerId != null) {
                    Map<String, Object> map = new HashMap<>();
                    map.put("name", client.getDisplayName());
                    map.put("mobile", client.getMobileNo() != null ? client.getMobileNo() : false);

                    Boolean status = (Boolean) models.execute("execute_kw",
                            Arrays.asList(odooDB, uid, password, "res.partner", "write", Arrays.asList(Arrays.asList(partnerId), map)));

                    LOG.info("Odoo Client updated with id " + partnerId);
                    return status;
                }
            }
        } catch (XmlRpcException e) {
            throw new OdooFailedException(e);
        }
        return false;
    }

    @Override
    @CronTarget(jobName = JobName.POST_UPDATED_DETAILS_OF_CUSTOMER_TO_ODDO)
    public void postCustomerUpdatedDetailsToOddo() throws JobExecutionException {
        Boolean isOdooEnabled = this.configurationDomainService.isOdooIntegrationEnabled();
        if (isOdooEnabled && integrationLayerEnabled) {
            syncClientsToOdoo(this.clientRepository.getClientUpdatedDetailsNotPostedToOdoo(true));
            return;
        }
        if (isOdooEnabled) {
            List<Client> clients = this.clientRepository.getClientUpdatedDetailsNotPostedToOdoo(true);
            List<Throwable> errors = new ArrayList<>();

            if (clients != null && clients.size() > 0) {
                for (Client client : clients) {
                    try {
                        Boolean status = updateCustomerToOddo(client);
                        updateClientWithOdooUpdateStatus(status, client);
                    } catch (Exception e) {
                        Throwable realCause = e;
                        if (e.getCause() != null) {
                            realCause = e.getCause();
                        }
                        LOG.error("Error occurred while updating client to Odoo with id " + client.getId() + " message "
                                + realCause.getMessage());
                        errors.add(realCause);
                    }
                }
            }
            if (errors.size() > 0) {
                throw new JobExecutionException(errors);
            }
        }
    }

    // stops at the first failure: it's the transport (Kafka or the integration layer), the rest would fail the same way
    private void syncClientsToOdoo(List<Client> clients) throws JobExecutionException {
        for (Client client : clients) {
            try {
                syncClient(client);
            } catch (Exception e) {
                LOG.error("Client sync to Odoo stopped at client {}: {}", client.getId(), e.getMessage());
                throw new JobExecutionException(List.<Throwable>of(e));
            }
        }
    }

    @Override
    public void syncClientToOdoo(Long clientId) {
        syncClient(this.clientRepository.findOneWithNotFoundDetection(clientId));
    }

    private void syncClient(Client client) {
        final JsonObject payload = buildClientSyncPayload(client);
        if ("ASYNC".equalsIgnoreCase(integrationLayerDeliveryMode)) {
            final ClientEventPublisher publisher = clientEventPublisher.getIfAvailable();
            if (publisher == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.client.event.publish.failed",
                        "ASYNC client sync requires Kafka (set fineract.integrations.kafka.enabled=true)");
            }
            publisher.publish(client.getId(), payload);
            return;
        }
        try {
            final JsonObject integrationResponse = postToIntegrationLayer("CBS_CLIENT", payload.toString());
            if (!getBooleanField(integrationResponse, "success") || !integrationResponse.has("data")
                    || !integrationResponse.get("data").isJsonObject()) {
                throw new GeneralPlatformDomainRuleException("error.msg.client.sync.to.odoo.failed",
                        "Failed to sync client " + client.getId() + " via integration layer: "
                                + getStringField(integrationResponse, "errorCause"));
            }
            applyClientSyncOutcome(integrationResponse.getAsJsonObject("data"));
        } catch (IOException e) {
            throw new GeneralPlatformDomainRuleException("error.msg.client.sync.to.odoo.failed",
                    "Failed to sync client " + client.getId() + " via integration layer: " + e.getMessage());
        }
    }

    JsonObject buildClientSyncPayload(Client client) {
        final LegalForm legalForm = client.getLegalForm() == null ? null : LegalForm.fromInt(client.getLegalForm());
        JsonObject payload = new JsonObject();
        payload.addProperty("clientId", client.getId());
        payload.addProperty("displayName", client.getDisplayName());
        payload.addProperty("mobileNo", client.getMobileNo());
        payload.addProperty("isCompany", legalForm != null && legalForm.isEntity());
        payload.addProperty("officeId", client.officeId());
        return payload;
    }

    @Override
    public void applyClientSyncOutcome(JsonObject outcome) {
        final Long clientId = getLongField(outcome, "clientId");
        final Long partnerId = getLongField(outcome, "partnerId");
        final String responseCode = getStringField(outcome, "responseCode");
        if (clientId == null) {
            LOG.warn("Odoo client sync outcome without a clientId: {}", outcome);
            logReporter.odooSyncFailed("CLIENT", null, "Odoo client sync outcome without a clientId");
            return;
        }
        if (("CREATED".equals(responseCode) || "UPDATED".equals(responseCode)) && partnerId != null) {
            if (this.clientRepository.markSyncedToOdoo(clientId, partnerId.intValue()) == 0) {
                LOG.warn("Odoo client sync outcome for unknown client {}", clientId);
                logReporter.odooSyncFailed("CLIENT", clientId, "Odoo synced a client CBS doesn't know");
            } else {
                LOG.info("Client {} synced to Odoo partner {} ({})", clientId, partnerId, responseCode);
            }
            return;
        }
        LOG.warn("Odoo did not sync client {} ({}): {}", clientId, responseCode, getStringField(outcome, "responseMessage"));
    }

    private Long getLongField(JsonObject jsonObject, String fieldName) {
        if (jsonObject != null && jsonObject.has(fieldName) && jsonObject.get(fieldName).isJsonPrimitive()
                && jsonObject.get(fieldName).getAsJsonPrimitive().isNumber()) {
            return jsonObject.get(fieldName).getAsLong();
        }
        return null;
    }

    private static boolean isOdooRelevantChange(Map<String, Object> changes) {
        return changes.containsKey(ClientApiConstants.firstnameParamName) || changes.containsKey(ClientApiConstants.fullnameParamName)
                || changes.containsKey(ClientApiConstants.lastnameParamName) || changes.containsKey(ClientApiConstants.middlenameParamName)
                || changes.containsKey(ClientApiConstants.mobileNoParamName) || changes.containsKey(ClientApiConstants.legalFormIdParamName);
    }

    // after commit so the client row is visible, on the executor so the request doesn't wait on Kafka or the integration layer
    private void syncClientAfterCommit(Long clientId) {
        final FineractContext context = ThreadLocalContextUtil.getContext();
        AfterCommitExecutor.execute(() -> this.genericExecutorService.execute(() -> {
            ThreadLocalContextUtil.init(context);
            try {
                syncClientToOdoo(clientId);
            } catch (Exception e) {
                LOG.warn("Client {} not synced to Odoo, the client sync job will retry: {}", clientId, e.getMessage());
                logReporter.odooSyncFailed("CLIENT", clientId, e);
            }
        }));
    }

    public void updateClientWithOdooUpdateStatus(boolean status, Client client) {
        if (status) {
            client.setUpdatedToOdoo(true);
            this.clientRepository.saveAndFlush(client);
        }
    }

    @Override
    // unlike createCustomerToOddo/updateCustomerToOddo, no loginToOddo() gate — must not block the ASYNC Kafka publish
    public JsonObject createJournalEntryToOddo(List<JournalEntry> list, Long loanTransactionId, Long transactionType, Boolean isReversed, String loanAccountNo, String location,Long fundSource)
            throws IOException {

        JournalItemData journalEntry;
        List<JournalItemData> journalItems = new ArrayList<>();

        JournalEntryToOdooData journalEntryToOdooData = new JournalEntryToOdooData();
        JournalData journalData = new JournalData();
        Client client = null;
        Office office = null;

        for (JournalEntry entry : list) {

            Integer accountId = extractGlCode(entry.getGlAccount().getGlCode());
            client = entry.getClient();
            office = entry.getOffice();

            if (entry.isCorrection()){
                journalData.setIsCorrection(true);
                journalData.setCorrectionDate(entry.getCorrectionDate().toString());
            }

            journalEntry = new JournalItemData(entry, entry.getGlAccount().getGlCode());
            journalItems.add(journalEntry);
            if (accountId == null) {
                throw new GeneralPlatformDomainRuleException(
                        "error.posting.journal.entries.to.odoo.has.failed.due.missing.gl.account.id",
                        "Error occurred while creating Journal Entry to Odoo with Loan Transaction Id  " + loanTransactionId
                                + " and Type " + transactionType + " Error: GL Account  not found. GL Account ID on CBS  =: "
                                + entry.getGlAccount().getId());
            }
        }

        journalEntryToOdooData.setResourceId(loanTransactionId.toString());

        final boolean residualBalanceAdjustment = Long
                .valueOf(LoanTransactionType.RESIDUAL_BALANCE_ADJUSTMENT.getValue().longValue()).equals(transactionType);
        final LoanTransaction loanTransaction = this.loanTransactionRepository.findById(loanTransactionId).orElse(null);
        String ref;
        if (residualBalanceAdjustment) {
            ref = (isReversed ? "Reversal of " : "") + "Residual Balance Adjustment - Loan Account: " + loanAccountNo
                    + "; CBS Transaction ID: L" + loanTransactionId;
        } else {
            ref = isReversed ? "Reversal of Journal Entry made by CBS for Loan ID : " + loanAccountNo + "; Transaction ID : L"
                    + loanTransactionId
                    : "Journal Entry made by CBS for Loan ID : " + loanAccountNo + "; Transaction ID : L" + loanTransactionId;
        }

        if (Boolean.TRUE.equals(journalData.getIsCorrection())) {
            final boolean accrualReversal = Boolean.TRUE.equals(isReversed)
                    && Long.valueOf(LoanTransactionType.ACCRUAL.getValue().longValue()).equals(transactionType);
            ref = ref + "; Original Transaction Date: "
                    + (accrualReversal && loanTransaction != null ? loanTransaction.getTransactionDate().toString()
                            : journalData.getCorrectionDate());
        }

        Integer partnerId = client.getOdooCustomerId();
        if (partnerId == null) {
            throw new GeneralPlatformDomainRuleException(
                    "error.posting.journal.entries.to.odoo.has.failed.due.to.missing.client.id.or.partner.id",
                    "Error occurred while creating Journal Entry to Odoo with Loan Transaction Id  " + loanTransactionId
                            + " and Type " + transactionType + " Error: Client or Partner id not found. Client is Posted =  : "
                            + client.isOdooCustomerPosted());
        }

        journalData.setRef(ref);
        journalData.setTransactionId(loanTransactionId.toString());
        journalData.setTransactionTypeName(LoanTransactionType.fromInt(transactionType.intValue()).name());
        journalData.setTransactionTypeUniqueId(transactionType.toString());
        journalData.setReversed(isReversed);
        journalData.setClientId(client.getOdooCustomerId().longValue());
        journalData.setClientDisplayName(client.getDisplayName());
        journalData.setEntryDate(list.get(0).getTransactionDate().toString());
        journalData.setOfficeId(office.getId());
        applyCreatedByToOdooJournal(journalData, list.get(0));
        journalData.setJournalItems(journalItems);
        journalData.setLocation(location);

        if (fundSource != null) {
            journalData.setFundSource(fundSource);
        }

        if (loanTransaction != null) {
            Loan loan = loanTransaction.getLoan();
            journalData.setLoanId(loan.getAccountNumber());
            journalData.setCurrencyCode(loan.getCurrencyCode());
            journalData.setExternalId(loanTransaction.getExternalId());

            if (loanTransaction.isDisbursement()) {
                applyDisbursementFieldsToOdooJournal(journalData, loan, loanTransaction, office);
            }
        }

        journalEntryToOdooData.setResource(journalData);
        if (!integrationLayerEnabled) {
            // localIp only exists to drive the legacy middleware's ip_temp() routing
            journalEntryToOdooData.setLocalIp(localIpAddress);
        }

        LOG.debug("Journal Entry to Odoo {}", journalEntryToOdooData);
        String jsonPayload = convertRequestPayloadToJson(journalEntryToOdooData);
        LOG.debug("Journal Entry to Odoo JSON Payload {}", jsonPayload);
        try {
            if (integrationLayerEnabled) {
                // ASYNC: entries stay unposted until the outcome listener applies Odoo's response
                if ("ASYNC".equalsIgnoreCase(integrationLayerDeliveryMode)) {
                    return publishJournalEntryEvent(loanTransactionId, jsonPayload);
                }
                return sendRequestViaIntegrationLayer(jsonPayload);
            }
            return sendRequest(jsonPayload);
        } catch (IOException | RuntimeException e) {
            throw new OdooDispatchAttemptedException(e);
        }
    }

    static final class OdooDispatchAttemptedException extends RuntimeException {

        OdooDispatchAttemptedException(final Exception cause) {
            super(cause.getMessage(), cause);
        }
    }

    /**
     * createdBy is populated automatically by JPA auditing on every JournalEntry, so no
     * new tracking is needed — just surface it (and the AppUser it resolves to) to Odoo.
     */
    void applyCreatedByToOdooJournal(final JournalData journalData, final JournalEntry entry) {
        entry.getCreatedBy().flatMap(appUserRepository::findById).ifPresent(user -> {
            journalData.setCreatedByUsername(user.getUsername());
            journalData.setCreatedByDisplayName(user.getDisplayName());
        });
    }

    /**
     * Copy FX/beneficiary fields from the matching disbursement detail, then always apply
     * entity disbursement defaults. Enrichment must not sit inside the matching loop — a
     * successful match previously {@code break}s before Kenya Capital department/budget
     * were sent to Odoo.
     */
    void applyDisbursementFieldsToOdooJournal(final JournalData journalData, final Loan loan,
            final LoanTransaction loanTransaction, final Office office) {
        if (journalData == null || loan == null || loanTransaction == null || !loanTransaction.isDisbursement()) {
            return;
        }
        if (loan.getDisbursementDetails() != null) {
            for (LoanDisbursementDetails disbursementDetail : loan.getDisbursementDetails()) {
                if (disbursementDetail.getActualDisbursementDate() != null
                        && disbursementDetail.getActualDisbursementDate().equals(loanTransaction.getTransactionDate())
                        && disbursementDetail.getPrincipal() != null
                        && loanTransaction.getAmount(loan.getCurrency()) != null
                        && disbursementDetail.getPrincipal()
                                .compareTo(loanTransaction.getAmount(loan.getCurrency()).getAmount()) == 0) {

                    journalData.setDisbursementType(disbursementDetail.getDisbursementType());
                    journalData.setFxRate(disbursementDetail.getFxRate());
                    journalData.setUsdAmount(disbursementDetail.getUsdAmount());
                    journalData.setFxSource(disbursementDetail.getFxSource());
                    journalData.setBeneficiaryName(disbursementDetail.getBeneficiaryName());
                    if (disbursementDetail.getFxTimestamp() != null) {
                        journalData.setFxTimestamp(disbursementDetail.getFxTimestamp().toString());
                    }
                    break;
                }
            }
        }
        this.entityDisbursementDefaultsService.enrichOdooJournalData(journalData, loan, loanTransaction, office);
    }

    @Override
    public String buildProvisioningJournalEntryPayload(ProvisionBatchJournal journal, boolean isReversed) {

        final List<JournalItemData> journalItems = new ArrayList<>();
        for (ProvisionBatchJournalLine line : journal.getJournalLines()) {
            final JournalItemData item = new JournalItemData();
            item.setId(line.getId());
            item.setAccountId(line.getGlAccountCode());
            final boolean isDebit = "DEBIT".equals(line.getEntryType());
            item.setType(isDebit ? "debit" : "credit");
            item.setDebit(line.getDebitAmount() != null ? line.getDebitAmount().doubleValue() : 0.0);
            item.setCredit(line.getCreditAmount() != null ? line.getCreditAmount().doubleValue() : 0.0);
            journalItems.add(item);
        }

        final JournalData journalData = new JournalData();
        journalData.setTransactionId(journal.getTransactionId());
        journalData.setName(ProvisionBatchJournalData.journalDisplayName(journal.getOfficeName(), isReversed));
        journalData.setRef(journal.getReference());
        journalData.setReversed(isReversed);
        journalData.setEntryDate(journal.getEntryDate() != null ? journal.getEntryDate().toString() : null);
        journalData.setOfficeId(journal.getOfficeId());
        journalData.setCurrencyCode(journal.getCurrencyCode());
        journalData.setTransactionTypeName("PROVISIONING");
        // Matches Odoo cbstransaction.type cbs_no for PROVISIONING.
        journalData.setTransactionTypeUniqueId("3");
        journalData.setJournalItems(journalItems);

        final JournalEntryToOdooData journalEntryToOdooData = new JournalEntryToOdooData();
        journalEntryToOdooData.setResourceId(journal.getJournalReference());
        journalEntryToOdooData.setResource(journalData);
        journalEntryToOdooData.setLocalIp(localIpAddress);

        final String jsonPayload = convertRequestPayloadToJson(journalEntryToOdooData);
        LOG.debug("Provisioning journal entry payload for Odoo - journal '{}' (reversal={}): {}", journal.getJournalReference(), isReversed,
                jsonPayload);
        return jsonPayload;
    }

    @Override
    public JsonObject postProvisioningJournalEntry(ProvisionBatchJournal journal) throws IOException {

        if (!this.configurationDomainService.isOdooIntegrationEnabled()) {
            throw new GeneralPlatformDomainRuleException("error.msg.odoo.integration.disabled",
                    "Odoo integration is disabled");
        }

        String payload = journal.getPayloadJson();
        if (payload == null || payload.isBlank()) {
            payload = buildProvisioningJournalEntryPayload(journal, journal.isReversal());
            journal.setPayloadJson(payload);
        }

        LOG.debug("Posting provision journal '{}' to Odoo (officeId={}, currency={}, reversal={})", journal.getJournalReference(),
                journal.getOfficeId(), journal.getCurrencyCode(), journal.isReversal());
        return sendRequest(payload);
    }

    @Override
    public String updateJournalEntryWithOdooStatus(String stringRequest) {
        LOG.debug("Received Odoo Journal entry response: {}", stringRequest);

        JsonObject odooRequest = JsonParser.parseString(stringRequest).getAsJsonObject();

        return applyOdooStatus(odooRequest).toString();
    }

    private JsonObject applyOdooStatus(JsonObject odooRequest) {
        JsonObject response = new JsonObject();

        String responseCode = getStringField(odooRequest, "responseCode");
        String responseMessage = getStringField(odooRequest, "responseMessage");
        String transactionId = firstNonBlank(getStringField(odooRequest, "cbs_journal_entry_id"), getStringField(odooRequest, "resourceId"),
                getStringField(odooRequest, "journal_reference"));

        if (transactionId == null) {
            logMissingJournalReference(odooRequest);
            logReporter.odooSyncFailed("JOURNALENTRY", null, "Odoo journal response without a transaction reference (" + responseCode + ")");
            response.addProperty("success", false);
            response.addProperty("message", "cbs_journal_entry_id not found");
            response.addProperty("data", odooRequest.toString());
            response.addProperty("ack", true);
            return response;
        }

        if (isProvisionJournalReference(transactionId)) {
            return updateProvisionBatchJournalOdooStatus(odooRequest, responseCode, responseMessage, transactionId);
        }

        List<JournalEntry> journalEntries = journalEntryRepository.findJournalEntriesByLoanTransactionId("L" + transactionId);

        // Create a map of journal entry ID -> JournalEntry for fast lookup
        Map<Long, JournalEntry> journalEntryMap = journalEntries.stream()
                .collect(Collectors.toMap(JournalEntry::getId, je -> je));

        // one round trip for the whole message instead of one saveAndFlush per journal-entry line —
        // under concurrent write load (web traffic, the daily posting cron, other outcome-listener
        // threads) each extra flush is a fresh chance to queue behind a row lock, and this loop can
        // run dozens of times for a single multi-line disbursement
        List<JournalEntry> toSave = new ArrayList<>();

        if ("POSTED".equals(responseCode) || "REVERSED".equals(responseCode) || "EXISTING".equals(responseCode)) {
            String odooJournalId = getStringField(odooRequest, "journal_entry_no");

            if (odooJournalId != null && odooRequest.has("journalDetails") && odooRequest.get("journalDetails").isJsonArray()) {
                JsonArray journalDetails = odooRequest.getAsJsonArray("journalDetails");

                final List<Long> echoedIds = new ArrayList<>();

                for (JsonElement element : journalDetails) {
                    JsonObject detail = element.getAsJsonObject();
                    if (!detail.has("id")) continue;

                    Long journalEntryId = detail.get("id").getAsLong();
                    echoedIds.add(journalEntryId);
                    JournalEntry je = journalEntryMap.get(journalEntryId);
                    String oddAccountGl = detail.has("gl_account") ? detail.get("gl_account").getAsString() : null;

                    if (je != null) {
                        BigDecimal credit = detail.has("credit") ? detail.get("credit").getAsBigDecimal() : BigDecimal.ZERO;
                        BigDecimal debit = detail.has("debit") ? detail.get("debit").getAsBigDecimal() : BigDecimal.ZERO;
                        BigDecimal odooAmount = credit.compareTo(BigDecimal.ZERO) > 0 ? credit : debit;

                        if (je.getOdooAccountGl() == null)
                            je.setOdooAccountGl(oddAccountGl);
                        if (je.getOdooAmount() == null)
                            je.setOdooAmount(odooAmount);
                        if (je.getOdooJournalId() == null)
                            je.setOdooJournalId(odooJournalId);
                        if (je.getOdooResponse() == null)
                            je.setOdooResponse(responseCode);
                        je.setOddoPosted(true);
                        toSave.add(je);
                    } else {
                        LOG.warn(
                                "Odoo journalDetails id {} (gl_account={}) for transactionId {} does not match any local unposted "
                                        + "JournalEntry — expected ids {}. This line will NOT be recorded as posted.",
                                journalEntryId, oddAccountGl, transactionId, journalEntryMap.keySet());
                    }
                }

                if (toSave.size() < journalEntries.size()) {
                    LOG.warn(
                            "transactionId {}: Odoo response '{}' matched only {} of {} expected local JournalEntry rows. "
                                    + "Local ids expected: {} — Odoo echoed ids: {}. The unmatched rows stay is_oddo_posted=false "
                                    + "and will be retried by the daily sweep, but this may indicate the Odoo move is missing lines "
                                    + "(e.g. an id collision on cbs_journal_entry_id).",
                            transactionId, responseCode, toSave.size(), journalEntries.size(), journalEntryMap.keySet(), echoedIds);
                    logReporter.odooSyncFailed("JOURNALENTRY", transactionId, "Odoo matched only some journal lines of the transaction ("
                            + toSave.size() + " of " + journalEntries.size() + ")");
                }
            } else {
                logReporter.odooSyncFailed("JOURNALENTRY", transactionId,
                        "Odoo answered " + responseCode + " without journal_entry_no or journalDetails");
            }

        } else if ("NOT_FOUND".equals(responseCode)) {
            for (JournalEntry je : journalEntries) {
                je.setOddoPosted(true);
                je.setOdooResponse(responseCode + ": " + responseMessage);
                toSave.add(je);
            }
        } else {
            LOG.debug("Loan Transaction Not Posted to Odoo - Code:{} - Message: {}", responseCode, responseMessage);
            if (transactionId.matches("\\d+")) {
                dispatchClaim.release(Long.valueOf(transactionId));
            }
            for (JournalEntry je : journalEntries) {
                je.setOdooResponse(responseCode + ": " + responseMessage);
                toSave.add(je);
            }
        }

        if (!toSave.isEmpty()) {
            journalEntryRepository.saveAllAndFlush(toSave);
        }

        response.addProperty("success", true);
        response.addProperty("message", "Successful");
        response.addProperty("ack", true);
        return response;
    }

    private JsonObject updateProvisionBatchJournalOdooStatus(final JsonObject odooRequest, final String responseCode,
            final String responseMessage, final String journalReference) {

        final JsonObject response = new JsonObject();
        final Optional<ProvisionBatchJournal> journalOptional =
                provisionBatchJournalRepository.findByJournalReference(journalReference);

        if (journalOptional.isEmpty()) {
            LOG.warn("Provision batch journal not found for reference '{}'", journalReference);
            response.addProperty("success", false);
            response.addProperty("message", "Provision batch journal not found: " + journalReference);
            response.addProperty("ack", true);
            return response;
        }

        final ProvisionBatchJournal journal = journalOptional.get();

        if ("POSTED".equals(responseCode) || "REVERSED".equals(responseCode) || "EXISTING".equals(responseCode)) {
            final String odooJournalId = firstNonBlank(
                    getStringField(odooRequest, "journal_entry_no"),
                    getStringField(odooRequest, "odoo_journal_id"));
            journal.setStatus(ProvisionBatchStatus.POSTED);
            journal.setPostedAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
            journal.setFailureReason(null);
            if (odooJournalId != null) {
                journal.setOdooJournalId(odooJournalId);
            }
        } else {
            journal.setStatus(ProvisionBatchStatus.FAILED);
            journal.setFailureReason(responseCode + ": " + responseMessage);
        }

        provisionBatchJournalRepository.saveAndFlush(journal);

        response.addProperty("success", true);
        response.addProperty("message", "Successful");
        response.addProperty("ack", true);
        return response;
    }

    private boolean isProvisionJournalReference(final String reference) {
        return reference != null && reference.startsWith("PROV-");
    }

    private String firstNonBlank(final String... values) {
        if (values == null) {
            return null;
        }
        for (final String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private void logMissingJournalReference(final JsonObject odooRequest) {
        final String message = firstNonBlank(getStringField(odooRequest, "message"), getStringField(odooRequest, "data"),
                "missing journal reference / cbs_journal_entry_id");
        final boolean authOrTransportFailure = odooRequest.has("success") && !getBooleanField(odooRequest, "success");

        if (authOrTransportFailure) {
            final long now = System.currentTimeMillis();
            final long previous = lastAuthFailureLogAtMs.get();
            if (now - previous >= AUTH_FAILURE_LOG_INTERVAL_MS && lastAuthFailureLogAtMs.compareAndSet(previous, now)) {
                LOG.warn("Odoo journal callback failed without journal reference (credentials/config?). message={}", message);
            } else {
                LOG.debug("Odoo journal callback failed without journal reference: {}", message);
            }
            return;
        }

        LOG.warn("Odoo response missing journal reference / cbs_journal_entry_id");
    }

    private JsonObject sendRequest(String payload) throws IOException {

        final OkHttpClient httpClient = this.celeryHttpClient != null ? this.celeryHttpClient
                : new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build();

        String authorization = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(UTF_8));

        RequestBody requestBody = RequestBody.create(MediaType.parse(FORM_URL_CONTENT_TYPE), payload);
        Request request = new Request.Builder().url(celeryUrl).post(requestBody).addHeader("Content-Type", "application/json")
                .addHeader("Authorization", "Basic " + authorization).build();

        try (Response response = httpClient.newCall(request).execute()) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {
                LOG.debug("Response on Odoo Journal Entry Posting: {}", resObject);
                return JsonParser.parseString(resObject).getAsJsonObject();
            }
            JsonObject js = JsonParser.parseString(resObject).getAsJsonObject();
            throw new GeneralPlatformDomainRuleException("error.msg.journal.entry.posting.to.odoo.failed",
                    " Failed to post Journal Entries to Odoo: " + response.code() + ":" + response.message() + " -Code From Odoo :-"
                            + getStringField(js, "responseCode") + " -Message From Odoo :-" + getStringField(js, "responseMessage"));
        }
    }

    private JsonObject publishJournalEntryEvent(Long loanTransactionId, String payload) {
        final JournalEntryEventPublisher publisher = journalEntryEventPublisher.getIfAvailable();
        LOG.info("publisher initialized {} ", publisher);
        if (publisher == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.journal.entry.event.publish.failed",
                    "ASYNC journal posting requires Kafka (set fineract.integrations.kafka.enabled=true)");
        }
        String eventId = publisher.publish(loanTransactionId.toString(), payload);

        JsonObject ack = new JsonObject();
        ack.addProperty("success", true);
        ack.addProperty("message", "Queued");
        ack.addProperty("ack", true);
        ack.addProperty("queued", true);
        ack.addProperty("eventId", eventId);
        return ack;
    }

    private JsonObject sendRequestViaIntegrationLayer(String payload) throws IOException {
        JsonObject integrationResponse = postToIntegrationLayer("CBS_JOURNAL_ENTRY", payload);

        if (!getBooleanField(integrationResponse, "success")) {
            throw new GeneralPlatformDomainRuleException("error.msg.journal.entry.posting.to.odoo.failed",
                    " Failed to post Journal Entries to Odoo via integration layer: " + integrationResponse.get("errorCode") + " -Cause :-"
                            + getStringField(integrationResponse, "errorCause"));
        }

        if (!integrationResponse.has("data") || !integrationResponse.get("data").isJsonObject()) {
            throw new GeneralPlatformDomainRuleException("error.msg.journal.entry.posting.to.odoo.failed",
                    " Integration layer returned success without the Odoo response body");
        }

        // the synchronous Odoo response replaces the legacy updateOdooStatus callback
        applyOdooStatus(integrationResponse.getAsJsonObject("data"));

        JsonObject ack = new JsonObject();
        ack.addProperty("success", true);
        ack.addProperty("message", "Successful");
        ack.addProperty("ack", true);
        return ack;
    }

    private JsonObject postToIntegrationLayer(String serviceName, String payload) throws IOException {

        // read timeout must exceed the integration layer's own 30s Odoo timeout
        final OkHttpClient httpClient = this.integrationLayerHttpClient != null ? this.integrationLayerHttpClient
                : new OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build();

        JsonObject envelope = new JsonObject();
        envelope.addProperty("id", UUID.randomUUID().toString());
        envelope.addProperty("creationDate", OffsetDateTime.now(ZoneOffset.UTC).toString());
        envelope.addProperty("requester", "CBS");
        envelope.addProperty("target", "ODOO");
        envelope.addProperty("serviceName", serviceName);
        envelope.addProperty("version", "1.0");
        envelope.addProperty("deliveryMode", "SYNC");
        envelope.add("payload", JsonParser.parseString(payload));

        RequestBody requestBody = RequestBody.create(MediaType.parse("application/json"), envelope.toString());
        Request request = new Request.Builder().url(integrationLayerBaseUrl + "/api/v1/integration").post(requestBody)
                .addHeader("Content-Type", "application/json").addHeader("Authorization", "Bearer " + integrationLayerApiKey).build();

        try (Response response = httpClient.newCall(request).execute()) {
            String resObject = response.body() != null ? response.body().string() : "";
            LOG.debug("Integration layer response for {}: {}", serviceName, resObject);

            // the integration layer returns a parseable IntegrationResponse body on both 200 and 502
            return JsonParser.parseString(resObject).getAsJsonObject();
        }
    }

    @Override
    public JsonObject postJournalEntryToOddo(LocalDate fromDate, LocalDate toDate, Long officeId, String currency) {
        return postJournalEntryToOddo(fromDate, toDate, officeId, currency, null);
    }

    @Override
    public JsonObject postJournalEntryToOddo(LocalDate fromDate, LocalDate toDate, Long officeId, String currency, Long transactionId) {
        Boolean isOdooEnabled = this.configurationDomainService.isOdooIntegrationEnabled();
        List<Throwable> errors = new ArrayList<>();
        JsonObject response = new JsonObject();
        int transactions = 0;
        if (isOdooEnabled) {
            // get loan accounts with transactions not posted to Odoo
            List<LoanTransactionNotPostedToOdooInstanceData> loanTransactionNotPostedToOdooInstanceData = loanReadPlatformService
                    .retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(fromDate, toDate, officeId, currency, transactionId);
            if (!CollectionUtils.isEmpty(loanTransactionNotPostedToOdooInstanceData)) {
                transactions = getTransactions(loanTransactionNotPostedToOdooInstanceData, errors, transactions);
                response.addProperty("responseMessage", "Posted Entries");
            }else{
                response.addProperty("responseMessage", "No entries to post");
            }

            response.addProperty("numberOfTransactions", transactions);

            if (errors.size() > 0) {
                List<String> errorMessages = new ArrayList<>();
                for( Throwable error : errors) {
                    errorMessages.add(error.getMessage());
                }
                Gson gson = new Gson();
                response.add("errors", gson.toJsonTree(errorMessages));
            }
            response.addProperty("responseCode", "DONE");
            return response;
        }

        response.addProperty("responseMessage", "Odoo not Enabled");
        response.addProperty("responseCode", "ERROR");

        return response;
    }

    // testing-only: same flow as postJournalEntryToOddo, always bounded by limit
    @Override
    public JsonObject postJournalEntryToOddoTest(LocalDate fromDate, LocalDate toDate, Long officeId, String currency, Long transactionId, int limit) {
        Boolean isOdooEnabled = this.configurationDomainService.isOdooIntegrationEnabled();
        List<Throwable> errors = new ArrayList<>();
        JsonObject response = new JsonObject();
        response.addProperty("testMode", true);
        response.addProperty("limitApplied", limit);
        int transactions = 0;
        if (isOdooEnabled) {
            List<LoanTransactionNotPostedToOdooInstanceData> notPostedTransactions = loanReadPlatformService
                    .retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(fromDate, toDate, officeId, currency, transactionId, limit);
            if (!CollectionUtils.isEmpty(notPostedTransactions)) {
                transactions = getTransactions(notPostedTransactions, errors, transactions);
                response.addProperty("responseMessage", "Posted Entries");
            } else {
                response.addProperty("responseMessage", "No entries to post");
            }

            response.addProperty("numberOfTransactions", transactions);

            if (errors.size() > 0) {
                List<String> errorMessages = new ArrayList<>();
                for (Throwable error : errors) {
                    errorMessages.add(error.getMessage());
                }
                Gson gson = new Gson();
                response.add("errors", gson.toJsonTree(errorMessages));
            }
            response.addProperty("responseCode", "DONE");
            return response;
        }

        response.addProperty("responseMessage", "Odoo not Enabled");
        response.addProperty("responseCode", "ERROR");

        return response;
    }

    @Override
    @CronTarget(jobName = JobName.POST_JOURNAL_ENTRY_TO_ODDO)
    public void postJournalEntryToOddo() throws JobExecutionException {
        Boolean isOdooEnabled = this.configurationDomainService.isOdooIntegrationEnabled();
        List<Throwable> errors = new ArrayList<>();
        if (isOdooEnabled) {
            // get loan accounts with transactions not posted to Odoo
            List<LoanTransactionNotPostedToOdooInstanceData> loanTransactionNotPostedToOdooInstanceData = loanReadPlatformService
                    .retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo();
            LOG.trace("Loan Transaction Not Posted to Odoo " + loanTransactionNotPostedToOdooInstanceData.toString());
            if (!CollectionUtils.isEmpty(loanTransactionNotPostedToOdooInstanceData)) {
                getTransactions(loanTransactionNotPostedToOdooInstanceData, errors, 0);
            }
            // CGLT-656: a historical penalty waiver stays PENDING_ODOO_SYNC until Odoo holds every entry it touched.
            // Run this even when some transactions failed, so waivers whose entries did land are still completed.
            final int completed = this.loanHistoricalPenaltyWaiverRepository
                    .completeWaiversFullyPostedToOdoo(DateUtils.getOffsetDateTimeOfTenant());
            if (completed > 0) {
                LOG.info("Historical penalty waivers completed after Odoo sync: " + completed);
            }
            if (errors.size() > 0) {
                throw new JobExecutionException(errors);
            }
        }
    }

    private int getTransactions(List<LoanTransactionNotPostedToOdooInstanceData> loanTransactionNotPostedToOdooInstanceData, List<Throwable> errors, int transactions) {

        LOG.debug("Number of Transactions to post: {}", loanTransactionNotPostedToOdooInstanceData.size());
        for (LoanTransactionNotPostedToOdooInstanceData transaction : loanTransactionNotPostedToOdooInstanceData) {
            if (!dispatchClaim.claim(transaction.getLoanTransactionId())) {
                LOG.info("Odoo idempotency match: loan transaction {} is already on its way to Odoo, not sent again",
                        transaction.getLoanTransactionId());
                continue;
            }
            List<JournalEntry> JE = this.journalEntryRepository.findJournalEntriesByIsOddoPosted(false,
                    transaction.getLoanTransactionId());
            // Posted originals are excluded by the query. Reversed rows still in this list are unposted originals.
            if (Boolean.TRUE.equals(transaction.getIsReversed())
                    && Long.valueOf(LoanTransactionType.ACCRUAL.getValue().longValue()).equals(transaction.getTransactionType())
                    && JE.stream().anyMatch(JournalEntry::isReversed)) {
                dispatchClaim.release(transaction.getLoanTransactionId());
                final String message = "Original accrual journals are not confirmed in Odoo. Reconcile the originals before posting the reversal.";
                logReporter.odooSyncFailed("JOURNALENTRY", transaction.getLoanTransactionId(), message);
                errors.add(new IllegalStateException(message + " CBS transaction ID: " + transaction.getLoanTransactionId()));
                continue;
            }
            postJournalEntries(errors, JE, transaction.getLoanTransactionId(), transaction.getTransactionType(),
                    transaction.getIsReversed(), transaction.getLoanAccountNo(), transaction.getLocation(),transaction.getFundId());
            transactions +=1;

        }
        return transactions;
    }

    @Override
    public void postJournalEntryToOddoTask(Long loanTransactionId) {
        FineractContext context = ThreadLocalContextUtil.getContext();
        try {
            this.genericExecutorService.execute(new PostLoanJournalEntryToOddo(loanTransactionId, context));
        } catch (Exception ex) {
            // don't throw exception here — the is_oddo_posted=false cron sweep is the safety net
            logReporter.odooSyncFailed("JOURNALENTRY", loanTransactionId, ex);
        }
    }

    @Override
    public void postClientToOdooOnCreateTask(Client client) {
        if (integrationLayerEnabled) {
            if (configurationDomainService.isOdooIntegrationEnabled()) {
                syncClientAfterCommit(client.getId());
            }
            return;
        }
        try {
            this.genericExecutorService.execute(new PostClientCreationToOdoo(client, ThreadLocalContextUtil.getContext()));
        } catch (Exception ex) {
            // don't throw exception here
        }
    }

    @Override
    public void postClientToOdooOnUpdateTask(Map<String, Object> changes, Client client) {
        if (integrationLayerEnabled) {
            if (configurationDomainService.isOdooIntegrationEnabled() && isOdooRelevantChange(changes)) {
                client.setUpdatedToOdoo(false);
                syncClientAfterCommit(client.getId());
            }
            return;
        }
        try {
            this.genericExecutorService.execute(new PostClientUpdateToOdoo(changes, client, ThreadLocalContextUtil.getContext()));
        } catch (Exception ex) {
            // don't throw exception here
        }
    }

    @Override
    public void postFailedClientsOnMigration(Client client, String errorMsg, String jsonObject) {
        try {
            this.genericExecutorService
                    .execute(new LogFailedClientCreationOnDataMigration(client, ThreadLocalContextUtil.getContext(), errorMsg, jsonObject));
        } catch (Exception ex) {
            // don't throw exception here
        }
    }

    @Override
    public void postFailedLoansOnMigration(BigDecimal amount, Long clientID, String odooLoanNumber, String odooLoanId, String errorMsg,
            String jsonObject) {
        try {
            this.genericExecutorService.execute(new LogFailedLoanCreationOnDataMigration(amount, clientID, odooLoanNumber, odooLoanId,
                    ThreadLocalContextUtil.getContext(), errorMsg, jsonObject));
        } catch (Exception ex) {
            // don't throw exception here
        }
    }

    @Override
    public void postFailedLoanRepaymentOnMigration(BigDecimal transactionAmount, Long loanId, String transactionDate, String note,
            String paymentType, String errorMsg, String jsonObject) {
        try {
            this.genericExecutorService.execute(new LogFailedLoanRepaymentOnDataMigration(transactionAmount, loanId, transactionDate, note,
                    paymentType, ThreadLocalContextUtil.getContext(), errorMsg, jsonObject));
        } catch (Exception ex) {
            // don't throw exception here
        }
    }

    private void postJournalEntries(List<Throwable> errors, List<JournalEntry> journalEntryDebitCredit, Long loanTransactionId,
            Long transactionType, Boolean isReversed, String loanAccountNo, String location, Long fundId) {
        if (!CollectionUtils.isEmpty(journalEntryDebitCredit)) {
            try {

                if (journalEntryDebitCredit.size() < 2) {
                    dispatchClaim.release(loanTransactionId);
                    logReporter.odooSyncFailed("JOURNALENTRY", loanTransactionId,
                            "Transaction has a single unposted journal line, not sent to Odoo");
                } else {
                    JsonObject odooAck = createJournalEntryToOddo(journalEntryDebitCredit, loanTransactionId, transactionType, isReversed, loanAccountNo, location, fundId);

                    boolean ack =  getBooleanField(odooAck,"ack");
                    boolean success = getBooleanField (odooAck,"success");
                    String message = getStringField(odooAck, "message");
                    if (success) {
                        if (integrationLayerEnabled) {
                            // SYNC already updated these entries via applyOdooStatus; don't re-save and overwrite that state
                            LOG.debug("Journal entries for Loan Transaction Id {} {}", loanTransactionId,
                                    getBooleanField(odooAck, "queued") ? "queued to Kafka via integration layer"
                                            : "posted via integration layer");
                        } else {
                            for (JournalEntry je : journalEntryDebitCredit) {
                                je.setOdooAck(ack);
                            }
                            this.journalEntryRepository.saveAll(journalEntryDebitCredit);
                        }
                    }
                    else {
                        dispatchClaim.release(loanTransactionId);
                        Throwable throwable = new Throwable("Posting to odoo failed: "+ message);
                        LOG.error("Error occurred while Posting Journals to Odoo with Loan Transaction Id  " + loanTransactionId + " and Type "
                                + transactionType + message);
                        errors.add(throwable);
                        logReporter.odooSyncFailed("JOURNALENTRY", loanTransactionId, "Posting to odoo failed: " + message);
                    }
                }
            } catch (Exception caught) {
                final boolean sent = caught instanceof OdooDispatchAttemptedException;
                if (!sent) {
                    dispatchClaim.release(loanTransactionId);
                }
                final Throwable e = sent ? caught.getCause() : caught;
                Throwable realCause = e;
                if (e.getCause() != null) {
                    realCause = e.getCause();
                }
                LOG.error("Error occurred while Posting Journals to Odoo with Loan Transaction Id  " + loanTransactionId + " and Type "
                        + transactionType + realCause.getMessage());
                errors.add(realCause);
                logReporter.odooSyncFailed("JOURNALENTRY", loanTransactionId, realCause);
            }
        }
    }

    /*
     * This will help extract the GL Code from the concatenated GL code with id posted to fineract during data
     * migration. The Code on Odoo is not unique so we concatenate the GL code with the GL id {code_id} so we need to
     * extract the GLCode from the code again if we want the integration with Odoo from Fineract work as expected. We
     * accommodated the aspect of the GL code not concatenated with the id if this is created in fineract direct
     */
    private Integer extractGlCode(String glCode) {
        if (glCode.contains("-")) {
            List<String> parts = Splitter.on(Pattern.compile("-", Pattern.LITERAL)).splitToList(glCode);
            return Integer.parseInt(parts.get(1));
        } else {
            throw new GeneralPlatformDomainRuleException("error.msg.gl.code.not.concatenated.with.id",
                    "The GL Code is not concatenated with the GL Id. Please ensure the GL Code is concatenated with the GL Id for :-"
                            + glCode);
        }
    }

    private String convertRequestPayloadToJson(JournalEntryToOdooData journalEntryToOdooData) {
        Gson gson = new GsonBuilder().create();
        String request = gson.toJson(journalEntryToOdooData);
        LOG.debug("Actual (Journal Entries) Payload to be sent to Odoo API: {}", request);
        return request;
    }

    @Override
    public String getStringField(JsonObject jsonObject, String fieldName) {
        if (jsonObject != null && jsonObject.has(fieldName) && jsonObject.get(fieldName).isJsonPrimitive()
                && jsonObject.get(fieldName).getAsJsonPrimitive().isString()) {
            return jsonObject.get(fieldName).getAsString();
        }
        return null;
    }

    @Override
    public boolean getBooleanField(JsonObject jsonObject, String fieldName) {
        if (jsonObject != null && jsonObject.has(fieldName) && jsonObject.get(fieldName).isJsonPrimitive()
                && jsonObject.get(fieldName).getAsJsonPrimitive().isBoolean()) {
            return jsonObject.get(fieldName).getAsBoolean();
        }
        return false;
    }

    class PostLoanJournalEntryToOddo implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final Long loanTransactionId;
        private final FineractContext context;

        public PostLoanJournalEntryToOddo(Long loanTransactionId, FineractContext context) {
            this.loanTransactionId = loanTransactionId;
            this.context = context;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            try {
                // reuses the same query and posting path as the cron, scoped to this one transaction —
                // if the customer isn't yet synced to Odoo, this finds nothing and no-ops; the cron
                // sweep picks it up once that gate clears, same as it would have without this task
                postJournalEntryToOddo(null, null, null, null, loanTransactionId);
            } catch (Exception ex) {
                LOG.error("Real-time Odoo posting failed for loan transaction " + loanTransactionId, ex);
                logReporter.odooSyncFailed("JOURNALENTRY", loanTransactionId, ex);
            }
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            LOG.info("Shutting down the ExecutorService");
        }
    }

    class PostClientCreationToOdoo implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final FineractContext context;
        private final Client client;

        public PostClientCreationToOdoo(Client client, FineractContext context) {
            this.context = context;
            this.client = client;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            postClientToOdoo(client);
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            LOG.info("Shutting down the ExecutorService");
        }

        private void postClientToOdoo(Client newClient) {

            boolean isOdooIntegrationEnable = configurationDomainService.isOdooIntegrationEnabled();
            if (isOdooIntegrationEnable) {
                Integer customerId = createCustomerToOddo(newClient);
                if (customerId != null) {
                    newClient.setOdooCustomerId(customerId);
                    newClient.setOdooCustomerPosted(true);
                    clientRepository.save(newClient);
                }
            }
        }

    }

    class PostClientUpdateToOdoo implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final FineractContext context;
        private final Client client;
        private final Map<String, Object> changes;

        public PostClientUpdateToOdoo(Map<String, Object> changes, Client client, FineractContext context) {
            this.context = context;
            this.client = client;
            this.changes = changes;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            updateClientOnOdoo(changes, client);
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            LOG.info("Shutting down the ExecutorService");
        }

        private void updateClientOnOdoo(Map<String, Object> changes, Client clientForUpdate) {

            boolean isOdooEnabled = configurationDomainService.isOdooIntegrationEnabled();
            if (isOdooEnabled) {
                if (changes.containsKey(ClientApiConstants.firstnameParamName) || changes.containsKey(ClientApiConstants.fullnameParamName)
                        || changes.containsKey(ClientApiConstants.lastnameParamName)
                        || changes.containsKey(ClientApiConstants.middlenameParamName)
                        || changes.containsKey(ClientApiConstants.mobileNoParamName)) {

                    boolean status = updateCustomerToOddo(clientForUpdate);
                    if (status) {
                        clientForUpdate.setUpdatedToOdoo(true);
                    } else {
                        clientForUpdate.setUpdatedToOdoo(false);
                    }
                }
            } else {
                clientForUpdate.setUpdatedToOdoo(false);
            }

        }
    }

    class LogFailedClientCreationOnDataMigration implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final FineractContext context;
        private final Client client;
        private final String errorMsg;
        private final String jsonObject;

        public LogFailedClientCreationOnDataMigration(Client client, FineractContext context, String errorMsg, String jsonObject) {
            this.context = context;
            this.client = client;
            this.errorMsg = errorMsg;
            this.jsonObject = jsonObject;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            postFailedClients(client, errorMsg, jsonObject);
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            LOG.info("Shutting down the ExecutorService");
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        private void postFailedClients(Client newClient, String errorMsg, String jsonObject) {

            FailedClientCreationOnDataMigration failedClientCreationOnDataMigration = new FailedClientCreationOnDataMigration();
            failedClientCreationOnDataMigration.setExternalId(newClient.getExternalId());
            failedClientCreationOnDataMigration.setOffice(newClient.getOffice());
            failedClientCreationOnDataMigration.setClientType(newClient.getLegalForm());
            failedClientCreationOnDataMigration.setFirstname(newClient.getFirstname());
            failedClientCreationOnDataMigration.setLastname(newClient.getLastname());
            failedClientCreationOnDataMigration.setErrorMsg(errorMsg);
            failedClientCreationOnDataMigration.setJsonObject(jsonObject);

            failedClientCreationOnDataMigrationRepository.saveAndFlush(failedClientCreationOnDataMigration);
        }

    }

    class LogFailedLoanCreationOnDataMigration implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final FineractContext context;
        private final String errorMsg;
        private final String jsonObject;
        private final BigDecimal amount;
        private final Long clientID;
        private final String odooLoanNumber;
        private final String odooLoanId;

        public LogFailedLoanCreationOnDataMigration(BigDecimal amount, Long clientID, String odooLoanNumber, String odooLoanId,
                FineractContext context, String errorMsg, String jsonObject) {
            this.context = context;
            this.amount = amount;
            this.clientID = clientID;
            this.odooLoanNumber = odooLoanNumber;
            this.odooLoanId = odooLoanId;
            this.errorMsg = errorMsg;
            this.jsonObject = jsonObject;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            postFailedLoans(amount, clientID, odooLoanNumber, odooLoanId, errorMsg, jsonObject);
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            LOG.info("Shutting down the ExecutorService for failed loans  . . ");
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        private void postFailedLoans(BigDecimal amount, Long clientID, String odooLoanNumber, String odooLoanId, String errorMsg,
                String jsonObject) {

            FailedLoanCreationOnDataMigration failedLoanCreationOnDataMigration = new FailedLoanCreationOnDataMigration();
            failedLoanCreationOnDataMigration.setOdooLoanNumber(odooLoanNumber);
            failedLoanCreationOnDataMigration.setClient(clientID);
            failedLoanCreationOnDataMigration.setOdooLoanId(odooLoanId);
            failedLoanCreationOnDataMigration.setAmount(amount);
            failedLoanCreationOnDataMigration.setErrorMsg(errorMsg);
            failedLoanCreationOnDataMigration.setJsonObject(jsonObject);

            failedLoanCreationOnDataMigrationRepository.saveAndFlush(failedLoanCreationOnDataMigration);
        }

    }

    class LogFailedLoanRepaymentOnDataMigration implements Runnable, ApplicationListener<ContextClosedEvent> {

        private final FineractContext context;
        private final String errorMsg;
        private final String jsonObject;
        private final BigDecimal transactionAmount;
        private final Long loanId;
        private final String transactionDate;
        private final String paymentType;
        private final String note;

        public LogFailedLoanRepaymentOnDataMigration(BigDecimal transactionAmount, Long loanId, String transactionDate, String note,
                String paymentType, FineractContext context, String errorMsg, String jsonObject) {
            this.context = context;
            this.errorMsg = errorMsg;
            this.jsonObject = jsonObject;
            this.transactionAmount = transactionAmount;
            this.loanId = loanId;
            this.transactionDate = transactionDate;
            this.paymentType = paymentType;
            this.note = note;
        }

        @Override
        public void run() {
            ThreadLocalContextUtil.init(context);
            postFailedLoanRepayment(transactionAmount, loanId, transactionDate, note, paymentType, errorMsg, jsonObject);
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            genericExecutorService.shutdown();
            LOG.info("Shutting down the ExecutorService for failed loans   Repayment. . ");
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        private void postFailedLoanRepayment(BigDecimal transactionAmount, Long loanId, String transactionDate, String note,
                String paymentType, String errorMsg, String jsonObject) {

            FailedLoanRepaymentOnDataMigration failedLoanRepaymentOnDataMigration = new FailedLoanRepaymentOnDataMigration();
            failedLoanRepaymentOnDataMigration.setTransactionAmount(transactionAmount);
            failedLoanRepaymentOnDataMigration.setLoanId(loanId);
            failedLoanRepaymentOnDataMigration.setTransactionDate(transactionDate);
            failedLoanRepaymentOnDataMigration.setNote(note);
            failedLoanRepaymentOnDataMigration.setPaymentType(paymentType);
            failedLoanRepaymentOnDataMigration.setErrorMsg(errorMsg);
            failedLoanRepaymentOnDataMigration.setJsonObject(jsonObject);

            failedLoanRepaymentOnDataMigrationRepository.saveAndFlush(failedLoanRepaymentOnDataMigration);
        }

    }

}
