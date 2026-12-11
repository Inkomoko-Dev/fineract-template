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
package org.apache.fineract.portfolio.loanaccount.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.IOException;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.HttpUrl;
import okhttp3.FormBody;
import org.apache.commons.collections.CollectionUtils;
import org.apache.fineract.infrastructure.codes.data.CodeValueData;
import org.apache.fineract.infrastructure.codes.exception.CodeValueNotFoundException;
import org.apache.fineract.infrastructure.codes.service.CodeValueReadPlatformService;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.apache.fineract.infrastructure.core.service.IntegrationHttpRetryService;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.dataqueries.data.GenericResultsetData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetColumnHeaderData;
import org.apache.fineract.infrastructure.dataqueries.data.ResultsetRowData;
import org.apache.fineract.infrastructure.dataqueries.service.ReadWriteNonCoreDataService;
import org.apache.fineract.infrastructure.documentmanagement.data.DocumentData;
import org.apache.fineract.infrastructure.documentmanagement.domain.StorageType;
import org.apache.fineract.infrastructure.documentmanagement.service.DocumentReadPlatformServiceImpl;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.domain.ClientRecruitmentSurvey;
import org.apache.fineract.portfolio.client.domain.ClientRecruitmentSurveyRepository;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanAccount;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanAccountSchedule;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanAccountScheduleParameters;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanAwaitingApprovalData;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanAwaitingRepaymentData;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanData;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanRepaymentData;
import org.apache.fineract.portfolio.loanaccount.data.KivaLocaleData;
import org.apache.fineract.portfolio.loanaccount.data.KivaLocationData;
import org.apache.fineract.portfolio.loanaccount.data.KivaSupportedCurrencyData;
import org.apache.fineract.portfolio.loanaccount.data.KivaSupportedLocationData;
import org.apache.fineract.portfolio.loanaccount.data.KivaSupportedThemeData;
import org.apache.fineract.portfolio.loanaccount.data.KivaLoanExceptions;
import org.apache.fineract.portfolio.loanaccount.data.LoanDetailToKivaData;
import org.apache.fineract.portfolio.loanaccount.data.ThemeData;
import org.apache.fineract.portfolio.loanaccount.domain.KivaCurrency;
import org.apache.fineract.portfolio.loanaccount.domain.KivaCurrencyRepository;
import org.apache.fineract.portfolio.loanaccount.domain.KivaLoanAwaitingApproval;
import org.apache.fineract.portfolio.loanaccount.domain.KivaLoanAwaitingApprovalRepository;
import org.apache.fineract.portfolio.loanaccount.domain.KivaLocation;
import org.apache.fineract.portfolio.loanaccount.domain.KivaLocationRepository;
import org.apache.fineract.portfolio.loanaccount.domain.KivaPostingLogger;
import org.apache.fineract.portfolio.loanaccount.domain.KivaPostingLoggerRepository;
import org.apache.fineract.portfolio.loanaccount.domain.KivaTheme;
import org.apache.fineract.portfolio.loanaccount.domain.KivaThemeRepository;
import org.apache.fineract.portfolio.loanaccount.domain.KivaSectorActivity;
import org.apache.fineract.portfolio.loanaccount.domain.KivaSectorActivityRepository;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.exception.LoanDueDiligenceException;
import org.apache.fineract.portfolio.loanaccount.serialization.KivaDateSerializerApi;
import org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations;
import org.apache.fineract.useradministration.domain.AppUser;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.util.FileCopyUtils;

@Service
@RequiredArgsConstructor
@Slf4j
public class KivaLoanServiceImpl implements KivaLoanService {

    private static final Logger LOG = LoggerFactory.getLogger(KivaLoanServiceImpl.class);
    public static final String FORM_URL_ENCODED = "application/x-www-form-urlencoded";
    public static final String FORM_URL_CONTENT_TYPE = "Content-Type";
    public static final String LOAN_STATUS = "payingBack";
    public static final Integer INITIAL_LOAN_LIMIT = 100;
    private static final int KIVA_LOAN_POST_BATCH_SIZE = 200;
    private static final int KIVA_REPAYMENT_POST_BATCH_SIZE = 100;
    public static final String LOAN_USE = "loanUse";
    public static final Integer DESCRIPTION_LANGUAGE_ID = 1;

    private final LoanRepository loanRepository;
    private final DocumentReadPlatformServiceImpl documentReadPlatformService;
    private final ClientRecruitmentSurveyRepository clientRecruitmentSurveyRepository;
    private final KivaLoanAwaitingApprovalRepository kivaLoanAwaitingApprovalRepository;
    private final KivaLoanAwaitingApprovalReadPlatformService kivaLoanAwaitingApprovalReadPlatformService;
    private final KivaThemeRepository kivaThemeRepository;
    private final KivaLocationRepository kivaLocationRepository;
    private final KivaCurrencyRepository kivaCurrencyRepository;
    private final KivaSectorActivityRepository kivaSectorActivityRepository;
    private final ReadWriteNonCoreDataService readWriteNonCoreDataService;
    private final CodeValueReadPlatformService codeValueReadPlatformService;
    private final KivaPostingLoggerRepository kivaPostingLoggerRepository;
    private final PlatformSecurityContext context;
    @Autowired
    @Qualifier("kivaHttpClient")
    private OkHttpClient kivaHttpClient;
    @Autowired
    private IntegrationHttpRetryService integrationHttpRetryService;
    @Autowired
    private Environment env;

    private static final String KIVA_DEPARTMENT_NOT_FOUND = "Loan Department not supported by kiva";
    private static final String KIVA_SECTOR_ACTIVITY_MISMATCH = "The Sector and Activity are not compatible with Kiva";
    private static final String STAGE_PREFLIGHT_VALIDATION = "PREFLIGHT_VALIDATION";
    private static final String STAGE_PAYLOAD_MAPPING = "PAYLOAD_MAPPING";
    private static final String STAGE_KIVA_POST_LOAN_DRAFT = "KIVA_POST_LOAN_DRAFT";
    private static final String STAGE_AUTHENTICATION = "AUTHENTICATION";
    private static final String CATEGORY_MISSING_PROFILE_IMAGE = "MISSING_PROFILE_IMAGE";
    private static final String CATEGORY_UNSUPPORTED_PROFILE_IMAGE_TYPE = "UNSUPPORTED_PROFILE_IMAGE_TYPE";
    private static final String CATEGORY_MISSING_DESCRIPTION = "MISSING_DESCRIPTION";
    private static final String CATEGORY_MISSING_RECRUITMENT_SURVEY = "MISSING_RECRUITMENT_SURVEY";
    private static final String CATEGORY_UNSUPPORTED_LOCATION = "UNSUPPORTED_LOCATION";
    private static final String CATEGORY_MISSING_KIVA_BUSINESS_DETAILS = "MISSING_KIVA_BUSINESS_DETAILS";
    private static final String CATEGORY_MISSING_LOAN_USE = "MISSING_LOAN_USE";
    private static final String CATEGORY_UNSUPPORTED_SECTOR_ACTIVITY = "UNSUPPORTED_SECTOR_ACTIVITY";
    private static final String CATEGORY_UNSUPPORTED_CURRENCY = "UNSUPPORTED_CURRENCY";
    private static final String CATEGORY_UNSUPPORTED_THEME = "UNSUPPORTED_THEME";
    private static final String CATEGORY_MULTIPLE_DATA_INTEGRITY_ISSUES = "MULTIPLE_DATA_INTEGRITY_ISSUES";
    private static final String CATEGORY_KIVA_REJECTION = "KIVA_REJECTION";
    private static final String CATEGORY_KIVA_SYSTEM_ERROR = "KIVA_SYSTEM_ERROR";
    private static final String CATEGORY_UNEXPECTED_ERROR = "UNEXPECTED_ERROR";
    private static final String CATEGORY_KIVA_AUTHENTICATION_FAILED = "KIVA_AUTHENTICATION_FAILED";

    @JsonIgnoreProperties({"stackTrace", "suppressed", "localizedMessage"})
    static abstract class ThrowableMixin {}
    @Override
    @CronTarget(jobName = JobName.POST_LOAN_ACCOUNTS_TO_KIVA)
    public void postLoanAccountsToKiva() {
        final AppUser currentUser = this.context.authenticatedUser();
        final String batchId = UUID.randomUUID().toString();
        final LocalDate date = LocalDate.now(ZoneId.systemDefault());

        String accessToken;
        try {
            accessToken = requestKivaAccessToken();
        } catch (Exception e) {
            log.error("Authentication to KIVA has failed", e);
            throw new RuntimeException(new JobExecutionException(List.<Throwable>of(e)));
        }

        List<KivaLoanAccountSchedule> kivaLoanAccountSchedules = new ArrayList<>();
        List<KivaLoanAccount> kivaLoanAccounts = new ArrayList<>();
        List<Boolean> notPictured = new ArrayList<>(); // use it when need to send group loans
        notPictured.add(Boolean.TRUE);

        ArrayList<KivaLoanExceptions> kivaLoanExceptions = new ArrayList<>();
        List<Throwable> jobFailingExceptions = new ArrayList<>();

        long afterId = 0L;
        int totalFetched = 0;
        while (true) {
            final List<Loan> loanList = loanRepository.findLoanAccountsToBePostedToKivaAfterId(afterId,
                    org.springframework.data.domain.PageRequest.of(0, KIVA_LOAN_POST_BATCH_SIZE));
            if (CollectionUtils.isEmpty(loanList)) {
                break;
            }
            totalFetched += loanList.size();
            LOG.info("Posting Loan Accounts To Kiva batch fetched={}, afterId={}, totalSoFar={}", loanList.size(), afterId, totalFetched);
            for (Loan loan : loanList) {
                afterId = loan.getId();
                String loanToKiva = null;
                try {
                    kivaLoanAccounts.clear();
                    kivaLoanAccountSchedules.clear();
                    validateLoanForKivaPosting(loan);
                    loanToKiva = loanPayloadToKivaMapper(kivaLoanAccountSchedules, kivaLoanAccounts, notPictured, loan);
                    LOG.info("Loan Account To be Sent to Kiva : =GSON = >  " + sanitizeKivaPayloadForLogging(loanToKiva));
                    String loanDraftUUID = postLoanToKiva(accessToken, loanToKiva);
                    loan.setKivaUUId(loanDraftUUID);
                    loanRepository.saveAndFlush(loan);
                    saveKivaPostingLogger(loan, batchId, true, null, null, loanDraftUUID, null, loanToKiva, currentUser, date);
                } catch (KivaPreflightValidationException e) {
                    log.info("Loan account {} skipped for Kiva because {}", loan.getAccountNumber(), e.getMessage());
                    addKivaLoanException(kivaLoanExceptions, loan, e);
                    saveKivaPostingLogger(loan, batchId, false, e.getFailureStage(), e.getFailureCategory(), null, e.getMessage(),
                            loanToKiva, currentUser, date);
                } catch (PlatformDataIntegrityException e) {
                    log.info("Kiva rejected loan account {}: {}", loan.getAccountNumber(), e.getDefaultUserMessage());
                    addKivaLoanException(kivaLoanExceptions, loan, e);
                    saveKivaPostingLogger(loan, batchId, false, STAGE_KIVA_POST_LOAN_DRAFT, CATEGORY_KIVA_REJECTION, null,
                            e.getDefaultUserMessage(), loanToKiva, currentUser, date);
                } catch (Exception e) {
                    String failureCategory = isInfrastructureFailure(e) ? CATEGORY_KIVA_SYSTEM_ERROR : CATEGORY_UNEXPECTED_ERROR;
                    String failureStage = loanToKiva == null ? STAGE_PAYLOAD_MAPPING : STAGE_KIVA_POST_LOAN_DRAFT;
                    log.error("Post Loan to KIVA failed for loan account {}", loan.getAccountNumber(), e);
                    addKivaLoanException(kivaLoanExceptions, loan, e);
                    saveKivaPostingLogger(loan, batchId, false, failureStage, failureCategory, null, getExceptionMessage(e),
                            loanToKiva, currentUser, date);
                    jobFailingExceptions.add(e);
                }
            }
        }
        if (!CollectionUtils.isEmpty(kivaLoanExceptions)) {
            try {
                postKivaExceptions(kivaLoanExceptions);
            } catch (Exception e) {
                log.error("Could not post Kiva record errors to external service", e);
                if (!CollectionUtils.isEmpty(jobFailingExceptions)) {
                    jobFailingExceptions.add(e);
                }
            }
        }
        if (!CollectionUtils.isEmpty(jobFailingExceptions)) {
            try {
                throw new JobExecutionException(jobFailingExceptions);
            } catch (JobExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private void postKivaExceptions(ArrayList<KivaLoanExceptions> kivaLoanExceptions) {

        ObjectMapper mapper = new ObjectMapper();
        mapper.addMixIn(Throwable.class, ThrowableMixin.class);

        String json = null;
        try {
            json = mapper.writeValueAsString(kivaLoanExceptions);

            RequestBody body = RequestBody.create(json, MediaType.parse(org.springframework.http.MediaType.APPLICATION_JSON_VALUE));
            Request request = new Request.Builder()
                    .url(getConfigProperty("fineract.integrations.kiva.logsUrl"))
                    .method("POST", body)
                    .addHeader(FORM_URL_CONTENT_TYPE, org.springframework.http.MediaType.APPLICATION_JSON_VALUE)
                    .build();
            try (Response response = integrationHttpRetryService.execute("Kiva", "post exception logs", kivaHttpClient, request)) {
                log.info("External log service response: " + (response.body() != null ? response.body().string() : ""));
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void addKivaLoanException(ArrayList<KivaLoanExceptions> kivaLoanExceptions, Loan loan, Throwable throwable) {
        KivaLoanExceptions kivaLoanException = new KivaLoanExceptions();
        kivaLoanException.setError(throwable);
        kivaLoanException.setLoanId(loan.getAccountNumber());
        kivaLoanExceptions.add(kivaLoanException);
    }

    private void saveKivaPostingLogger(Loan loan, String batchId, Boolean hasPassed, String failureStage, String failureCategory,
            String kivaResponseId, String errorLogs, String payload, AppUser currentUser, LocalDate date) {
        Client client = loan.getClient();
        String clientName = client != null ? client.getDisplayName() : null;
        KivaPostingLogger logger = new KivaPostingLogger(batchId, hasPassed, loan.getId(), loan.getAccountNumber(), loan.getClientId(),
                clientName, failureStage, failureCategory, kivaResponseId, errorLogs, sanitizeKivaPayloadForLogging(payload), date);
        logger.setTriggerType(ThreadLocalContextUtil.getJobTriggerType());
        logger.setTriggeredByUserId(ThreadLocalContextUtil.getJobTriggeredByUserId());
        logger.setCreatedBy(currentUser.getId());
        logger.setLastModifiedBy(currentUser.getId());
        kivaPostingLoggerRepository.saveAndFlush(logger);
    }

    private void validateLoanForKivaPosting(Loan loan) {
        List<KivaPreflightValidationException> validationFailures = new ArrayList<>();
        collectKivaValidationFailure(validationFailures, () -> validateKivaProfileImageForPosting(loan));
        collectKivaValidationFailure(validationFailures, () -> validateKivaDescriptionForPosting(loan));
        collectKivaValidationFailure(validationFailures, () -> validateKivaRecruitmentSurveyForPosting(loan));
        collectKivaValidationFailure(validationFailures, () -> validateKivaBusinessDetailsForPosting(loan));
        collectKivaValidationFailure(validationFailures, () -> validateKivaCurrencyForPosting(loan));
        collectKivaValidationFailure(validationFailures, () -> validateKivaThemeForPosting(loan));

        if (!validationFailures.isEmpty()) {
            throw KivaPreflightValidationException.aggregate(validationFailures);
        }
    }

    private void collectKivaValidationFailure(List<KivaPreflightValidationException> validationFailures, Runnable validation) {
        try {
            validation.run();
        } catch (KivaPreflightValidationException e) {
            validationFailures.add(e);
        }
    }

    private void validateKivaProfileImageForPosting(Loan loan) {
        DocumentData documentData;
        try {
            documentData = this.documentReadPlatformService.retrieveKivaLoanProfileImage("loans", loan.getId());
        } catch (EmptyResultDataAccessException e) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_PROFILE_IMAGE,
                    "Loan profile image not uploaded");
        }

        if (documentData == null || documentData.fileLocation() == null || !StorageType.FILE_SYSTEM.equals(documentData.storageType())) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_PROFILE_IMAGE,
                    "Loan profile image not uploaded");
        }

        String contentType = documentData.contentType();
        if (!"image/png".equalsIgnoreCase(contentType) && !"image/jpg".equalsIgnoreCase(contentType)
                && !"image/jpeg".equalsIgnoreCase(contentType) && !"image/gif".equalsIgnoreCase(contentType)) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_PROFILE_IMAGE_TYPE,
                    "Only PNG, GIF, JPEG and JPG profile images are accepted by Kiva but " + contentType + " was found");
        }
    }

    private void validateKivaDescriptionForPosting(Loan loan) {
        if (isBlank(loan.getDescription())) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_DESCRIPTION,
                    "Loan description required");
        }
    }

    private void validateKivaRecruitmentSurveyForPosting(Loan loan) {
        ClientRecruitmentSurvey clientRecruitmentSurvey = clientRecruitmentSurveyRepository.getByClientId(loan.getClientId());
        if (clientRecruitmentSurvey == null) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_RECRUITMENT_SURVEY,
                    "Client recruitment survey required");
        }
        if (clientRecruitmentSurvey.getSurveyLocation() == null || clientRecruitmentSurvey.getCountry() == null) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_LOCATION,
                    "Client recruitment survey location and country are required");
        }

        String clientLocation = clientRecruitmentSurvey.getSurveyLocation().label();
        String clientCountry = clientRecruitmentSurvey.getCountry().label();
        if (isBlank(clientLocation) || isBlank(clientCountry)) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_LOCATION,
                    "Client recruitment survey location and country are required");
        }

        boolean supportedLocation = this.kivaLocationRepository.findAll().stream()
                .anyMatch(location -> clientLocation.equalsIgnoreCase(location.getLocation())
                        && clientCountry.equalsIgnoreCase(location.getCountry()));
        if (!supportedLocation) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_LOCATION,
                    "Client survey location/country not supported by Kiva");
        }
    }

    private void validateKivaBusinessDetailsForPosting(Loan loan) {
        Map<String, Object> kivaBusinessDetails;
        try {
            kivaBusinessDetails = getKivaBusinessDetails(loan.getId());
        } catch (LoanDueDiligenceException | CodeValueNotFoundException | NumberFormatException | NullPointerException e) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_KIVA_BUSINESS_DETAILS,
                    getExceptionMessage(e));
        }

        String loanUse = (String) kivaBusinessDetails.get(LOAN_USE);
        if (isBlank(loanUse)) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_LOAN_USE,
                    "Loan Use is required");
        }

        String sector = (String) kivaBusinessDetails.get("sector");
        String activity = (String) kivaBusinessDetails.get("activity");
        if (isBlank(sector) || isBlank(activity)) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MISSING_KIVA_BUSINESS_DETAILS,
                    "Loan is missing Kiva sector or activity");
        }

        if (this.kivaSectorActivityRepository.findBySectorAndActivity(sector, activity).isEmpty()) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_SECTOR_ACTIVITY,
                    KIVA_SECTOR_ACTIVITY_MISMATCH);
        }
    }

    private void validateKivaCurrencyForPosting(Loan loan) {
        String currencyCode = loan.getCurrencyCode();
        if (isBlank(currencyCode)) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_CURRENCY,
                    "Loan Currency is required by Kiva");
        }

        boolean supportedCurrency = this.kivaCurrencyRepository.findAll().stream()
                .anyMatch(currency -> currencyCode.equalsIgnoreCase(currency.getName()));
        if (!supportedCurrency) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_CURRENCY,
                    "Loan Currency not supported by Kiva");
        }
    }

    private void validateKivaThemeForPosting(Loan loan) {
        if (loan.getDepartment() == null || isBlank(loan.getDepartment().label())) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_THEME,
                    KIVA_DEPARTMENT_NOT_FOUND);
        }

        if (this.kivaThemeRepository.findByName(loan.getDepartment().label()).isEmpty()) {
            throw new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_UNSUPPORTED_THEME,
                    KIVA_DEPARTMENT_NOT_FOUND);
        }
    }

    private boolean isInfrastructureFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof IOException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private String getExceptionMessage(Throwable throwable) {
        if (throwable instanceof LoanDueDiligenceException) {
            return ((LoanDueDiligenceException) throwable).getDefaultUserMessage();
        }
        if (throwable instanceof GeneralPlatformDomainRuleException) {
            return ((GeneralPlatformDomainRuleException) throwable).getDefaultUserMessage();
        }
        if (throwable instanceof PlatformDataIntegrityException) {
            return ((PlatformDataIntegrityException) throwable).getDefaultUserMessage();
        }
        if (!isBlank(throwable.getMessage())) {
            return throwable.getMessage();
        }
        if (throwable.getCause() != null && !isBlank(throwable.getCause().getMessage())) {
            return throwable.getCause().getMessage();
        }
        return throwable.getClass().getSimpleName();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String sanitizeKivaPayloadForLogging(String payload) {
        if (isBlank(payload)) {
            return payload;
        }
        try {
            JsonObject jsonObject = JsonParser.parseString(payload).getAsJsonObject();
            if (jsonObject.has("image_encoded")) {
                jsonObject.addProperty("image_encoded", "[base64 image redacted]");
            }
            return jsonObject.toString();
        } catch (Exception e) {
            int maxLength = 60_000;
            return payload.length() > maxLength ? payload.substring(0, maxLength) : payload;
        }
    }

    @Override
    @CronTarget(jobName = JobName.POST_LOAN_REPAYMENTS_TO_KIVA)
    public void postLoanRepaymentsToKiva() throws JobExecutionException {
        // Authenticate to KIVA
        String accessToken = authenticateToKiva();
        // Run-scoped staging: write the new run first, then drop other runs so readers never see an empty wipe window.
        final String stagingRunId = UUID.randomUUID().toString();
        // Get Loan Accounts expecting repayment from KIVA
        KivaLoanAwaitingRepaymentData intialKivaLoanRequest = getLoanAccountsReadyForRepayments(accessToken, 1, 0, LOAN_STATUS);
        log.info("Kiva Loan Waiting Repayment" + intialKivaLoanRequest.toString());
        Integer totalPages = getKivaLoanPageSize(intialKivaLoanRequest.getTotal_records());
        log.info("Kiva Loan Total Records  " + intialKivaLoanRequest.getTotal_records());
        log.info("Kiva Loan Pages  " + totalPages);
        if (totalPages > 0) {
            for (int page = 1; page <= totalPages; page++) {
                int offset = (page - 1) * INITIAL_LOAN_LIMIT;
                KivaLoanAwaitingRepaymentData kivaLoanAwaitingRepaymentData = getLoanAccountsReadyForRepayments(accessToken, 100, offset,
                        LOAN_STATUS);
                log.info("Kiva Loan Waiting Repayment-- Page - - " + page + " - Offset - " + offset + "  ** "
                        + kivaLoanAwaitingRepaymentData.toString());

                saveKivaLoanAccountsAwaitingForRepayment(kivaLoanAwaitingRepaymentData, stagingRunId);
            }

            kivaLoanAwaitingApprovalRepository.deleteOtherStagingRuns(stagingRunId);

            // Check for loans not found in CBS and log warnings
            final Collection<KivaLoanAwaitingApprovalData> notReportedLoans = this.kivaLoanAwaitingApprovalReadPlatformService
                    .retrieveNotReportedLoans(stagingRunId);

            if (!CollectionUtils.isEmpty(notReportedLoans)) {
                LOG.warn("===== NOT REPORTED LOANS - KIVA Repayment Report via GET =====");
                for (KivaLoanAwaitingApprovalData notReported : notReportedLoans) {
                    LOG.warn("[NOT REPORTED LOAN] KIVA Repayment Report via GET - "
                            + "Loan ID: {} | Client ID: {} | Timestamp: {} | "
                            + "Reason: Loan ID not found in CBS (MIS). Excluded from repayment report.", notReported.getLoan_id(),
                            notReported.getClient_id(), java.time.LocalDateTime.now(ZoneId.systemDefault()));
                }
                LOG.warn("===== Total Not Reported Loans: {} =====", notReportedLoans.size());
            }

            // Page repayment posts so large portfolios do not build one giant payload.
            final List<KivaLoanAwaitingApprovalData> loanAwaitingApprovalData = new ArrayList<>(
                    this.kivaLoanAwaitingApprovalReadPlatformService.retrieveAllKivaLoanAwaitingApproval(stagingRunId));
            final Gson gson = new GsonBuilder().create();
            for (int from = 0; from < loanAwaitingApprovalData.size(); from += KIVA_REPAYMENT_POST_BATCH_SIZE) {
                final int to = Math.min(from + KIVA_REPAYMENT_POST_BATCH_SIZE, loanAwaitingApprovalData.size());
                final KivaLoanRepaymentData kivaLoanRepaymentData = new KivaLoanRepaymentData();
                kivaLoanRepaymentData.setRepayments(loanAwaitingApprovalData.subList(from, to));
                LOG.info("Kiva repayment batch {}-{} of {}", from, to, loanAwaitingApprovalData.size());
                final String repayment = gson.toJson(kivaLoanRepaymentData);
                LOG.info("Repayment Object to Kiva :=> " + repayment);
                postLoanRepaymentToKiva(accessToken, repayment);
            }
            kivaLoanAwaitingApprovalRepository.deleteByStagingRunId(stagingRunId);
        }

    }

    private void saveKivaLoanAccountsAwaitingForRepayment(KivaLoanAwaitingRepaymentData kivaLoanAwaitingRepaymentData,
            final String stagingRunId) {
        if (!CollectionUtils.isEmpty(kivaLoanAwaitingRepaymentData.getData())) {

            for (KivaLoanData kivaLoanData : kivaLoanAwaitingRepaymentData.getData()) {
                KivaLoanAwaitingApproval kivaLoanAwaitingApproval = new KivaLoanAwaitingApproval(kivaLoanData, stagingRunId);
                kivaLoanAwaitingApprovalRepository.saveAndFlush(kivaLoanAwaitingApproval);
            }
        }
    }

    private String loanPayloadToKivaMapper(List<KivaLoanAccountSchedule> kivaLoanAccountSchedules, List<KivaLoanAccount> kivaLoanAccounts,
            List<Boolean> notPictured, Loan loan) {

        Client client = loan.getClient();
        String gender = (client.gender() != null) ? client.gender().label().toLowerCase() : "unknown";
        String clientKivaId = client.getKivaId();
        String base64Image = generateBase64Image(loan);

        if (base64Image == null) {
            throw new LoanDueDiligenceException("validation.msg.loan.profile.image.not.uploaded", "Loan profile image not uploaded");
        }

        ClientRecruitmentSurvey clientRecruitmentSurvey = clientRecruitmentSurveyRepository.getByClientId(client.getId());
        String location = getClientLocation(clientRecruitmentSurvey);

        KivaLoanAccount loanAccount = new KivaLoanAccount(loan.getLoanSummary().getTotalPrincipalDisbursed(), clientKivaId,
                client.getFirstname(), gender, client.getLastname(), getLoanKivaId(loan));
        kivaLoanAccounts.add(loanAccount);

        for (LoanRepaymentScheduleInstallment scheduleInstallment : loan.getRepaymentScheduleInstallments()) {
            KivaLoanAccountSchedule schedule = new KivaLoanAccountSchedule(Date.valueOf(scheduleInstallment.getDueDate()),
                    scheduleInstallment.getInterestOutstanding(loan.getCurrency()).getAmount(),
                    scheduleInstallment.getPrincipal(loan.getCurrency()).getAmount());
            kivaLoanAccountSchedules.add(schedule);
        }
        Date firstRepaymentDate = loan.getExpectedFirstRepaymentOnDate() != null ? Date.valueOf(loan.getExpectedFirstRepaymentOnDate())
                : null;
        KivaLoanAccountScheduleParameters scheduleParameters = new KivaLoanAccountScheduleParameters(firstRepaymentDate,
                loan.getNumberOfRepayments(), loan.getLoanRepaymentScheduleDetail().getRepayEvery(),
                LoanEnumerations.repaymentFrequencyType(loan.getLoanRepaymentScheduleDetail().getRepaymentPeriodFrequencyType().getValue())
                        .getValue().toLowerCase(),
                LoanEnumerations.interestType(loan.getLoanProductRelatedDetail().getInterestMethod().getValue()).getValue(),
                loan.getLoanProductRelatedDetail().getAnnualNominalInterestRate().toString());

        Map<String,Object> kivaBusinessDetails = getKivaBusinessDetails(loan.getId());
        String loanUse = (String) kivaBusinessDetails.get(LOAN_USE);
        Long activityId = getActivityId(loan);

        // build final object
        LoanDetailToKivaData loanDetailToKivaData = new LoanDetailToKivaData(activityId, Boolean.TRUE, loan.getCurrencyCode(),
                loan.getDescription(), DESCRIPTION_LANGUAGE_ID, Date.valueOf(loan.getDisbursementDate()), " ", base64Image,
                client.getId().toString(), generateInternalLoanId(loan.getDisbursementDate(), loan.getId()), loanUse, location,
                getKivaLoanDepartmentThemeType(loan), kivaLoanAccounts, kivaLoanAccountSchedules, notPictured, scheduleParameters);

        Gson gson = new GsonBuilder().registerTypeAdapter(Date.class, new KivaDateSerializerApi()).create();

        return gson.toJson(loanDetailToKivaData);
    }

    private String getClientLocation(ClientRecruitmentSurvey clientRecruitmentSurvey) {
        String clientLocation = (clientRecruitmentSurvey != null) ? clientRecruitmentSurvey.getSurveyLocation().label() : "Not Defined";
        String clientCountry = (clientRecruitmentSurvey != null) ? clientRecruitmentSurvey.getCountry().label() : "Not Defined";
        return clientLocation + ": " + clientCountry;
    }

    private String generateBase64Image(Loan loan) {
        final DocumentData documentData = this.documentReadPlatformService.retrieveKivaLoanProfileImage("loans", loan.getId());
        if (documentData != null && documentData.fileLocation() != null && documentData.storageType().equals(StorageType.FILE_SYSTEM)) {
            String formatIdentifier = null;

            if ("image/png".equalsIgnoreCase(documentData.contentType())) {
                formatIdentifier = "data:image/png;base64,";
            } else if ("image/jpg".equalsIgnoreCase(documentData.contentType())
                    || "image/jpeg".equalsIgnoreCase(documentData.contentType())) {
                formatIdentifier = "data:image/jpeg;base64,";
            } else if ("image/gif".equalsIgnoreCase(documentData.contentType())) {
                formatIdentifier = "data:image/gif;base64,";
            } else {
                throw new GeneralPlatformDomainRuleException("error.msg.unsupported.image.type.to.kiva",
                        "Only PNG,GIF,JPEG,JPG are accepted but this " + documentData.contentType() + " was found");
            }

            return formatIdentifier + getImageAsBase64(documentData.fileLocation());
        }
        return null;
    }

    @NotNull
    private Integer getKivaLoanDepartmentThemeType(Loan loan) {

        Optional<KivaTheme> kivaTheme = kivaThemeRepository.findByName(loan.getDepartment().label());
        if (kivaTheme.isPresent()) {
            return kivaTheme.get().getThemeId().intValue();
        } else {
            throw new LoanDueDiligenceException("validation.msg.loan.department.not.supported.by.kiva", KIVA_DEPARTMENT_NOT_FOUND);
        }
    }

    private Map<String,Object> getKivaBusinessDetails(Long loanId){

        Map<String,Object> kivaBusinessDetails = new HashMap<>();
        final String datatableName =  "Kiva Business Details";

        GenericResultsetData data = this.readWriteNonCoreDataService.retrieveDataTableGenericResultSet(
                datatableName, loanId, null, null, null, null);

        if (data.getData().isEmpty()){
            throw new LoanDueDiligenceException("validation.msg.loan.sector.activity.missing", "Loan is missing Kiva business details");
        }

        ResultsetRowData kivaResultsRowData = data.getData().get(0);
        List<ResultsetColumnHeaderData> columns = data.getColumnHeaders();

        Long sectorId = null;
        Long activityId = null;
        String loanUse = null;

        for (int i = 0; i < columns.size() ;i++ ){
            ResultsetColumnHeaderData columnHeader = columns.get(i);
            if(columnHeader.getColumnName().equals("KivaSector_cd_Sector")) sectorId = Long.valueOf(kivaResultsRowData.getRow().get(i));
            else if (columnHeader.getColumnName().equals("KivaActivity_cd_Activity")) activityId = Long.valueOf(kivaResultsRowData.getRow().get(i));
            else if(columnHeader.getColumnName().equals("Loan Use")) loanUse = String.valueOf(kivaResultsRowData.getRow().get(i));
        }

        CodeValueData sectorCodeValue = this.codeValueReadPlatformService.retrieveCodeValue(sectorId);
        CodeValueData activityCoderValue = this.codeValueReadPlatformService.retrieveCodeValue(activityId);

        kivaBusinessDetails.put("activity",activityCoderValue.getName());
        kivaBusinessDetails.put("sector",sectorCodeValue.getName());
        kivaBusinessDetails.put(LOAN_USE, loanUse);

        return kivaBusinessDetails;
    }

    private Long getActivityId(Loan loan){

        final Long loanId = loan.getId();

        Map<String,Object> kivaBusinessDetails = getKivaBusinessDetails(loanId);

        String sector = (String) kivaBusinessDetails.get("sector");
        String activity = (String) kivaBusinessDetails.get("activity");

        Optional<KivaSectorActivity> kivaSectorActivity =  this.kivaSectorActivityRepository.findBySectorAndActivity(sector,activity);


        if (kivaSectorActivity.isPresent()) {
            return kivaSectorActivity.get().getActivityId();
        } else {
            throw new LoanDueDiligenceException("validation.msg.loan.sector.activity.not.supported.by.kiva", KIVA_SECTOR_ACTIVITY_MISMATCH);
        }
    }

    private String getLoanKivaId(Loan loan) {
        return loan.getKivaId();
    }

    private String authenticateToKiva() {
        try {
            return requestKivaAccessToken();
        } catch (Exception e) {
            log.error("Authentication to KIVA has failed" + e);
            throw new RuntimeException(new JobExecutionException(List.<Throwable>of(e)));
        }
    }

    private String requestKivaAccessToken() {
        HttpUrl.Builder urlBuilder = HttpUrl.parse(getConfigProperty("fineract.integrations.kiva.oAuthUrl")).newBuilder();
        String url = urlBuilder.build().toString();

        RequestBody formBody = new FormBody.Builder().add("grant_type", getConfigProperty("fineract.integrations.kiva.grantType"))
                .add("scope", getConfigProperty("fineract.integrations.kiva.scope"))
                .add("audience", getConfigProperty("fineract.integrations.kiva.audience"))
                .add("client_id", getConfigProperty("fineract.integrations.kiva.clientId"))
                .add("client_secret", getConfigProperty("fineract.integrations.kiva.clientSecret")).build();

        Request request = new Request.Builder().url(url).header(FORM_URL_CONTENT_TYPE, FORM_URL_ENCODED).post(formBody).build();

        try (Response response = integrationHttpRetryService.execute("Kiva", "authenticate", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                log.error("Login to KIVA failed with Message:" + resObject);
                handleAPIIntegrityIssues(resObject);
            }
            JsonObject jsonResponse = JsonParser.parseString(resObject).getAsJsonObject();
            String accessToken = jsonResponse.get("access_token").getAsString();
            log.info("Login to KIVA is Successful");
            return accessToken;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void handleAPIIntegrityIssues(String httpResponse) {
        throw new PlatformDataIntegrityException(httpResponse, httpResponse);
    }

    private String getConfigProperty(String propertyName) {
        return this.env.getProperty(propertyName);
    }

    private String generateInternalLoanId(LocalDate disbursementDate, Long loanId) {
        Integer year = disbursementDate.getYear();
        return "LOAN/" + loanId + "/" + year;
    }

    private String postLoanToKiva(String accessToken, String loanToKiva) {
        HttpUrl urlBuilder = new HttpUrl.Builder().scheme(getConfigProperty("fineract.integrations.kiva.httpType"))
                .host(getConfigProperty("fineract.integrations.kiva.baseUrl"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.apiVersion"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerCode"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerId")).addPathSegment("loan_draft").build();

        String url = urlBuilder.toString();

        RequestBody formBody = RequestBody.create(MediaType.parse(FORM_URL_CONTENT_TYPE), loanToKiva);

        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + accessToken).post(formBody).build();

        try (Response response = integrationHttpRetryService.execute("Kiva", "post loan draft", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {

                JsonObject jsonResponse = JsonParser.parseString(resObject).getAsJsonObject();
                log.info("Loan Account Response from KIVA :=>" + resObject);

                return jsonResponse.get("loan_draft_uuid").getAsString();

            } else {
                log.error("Post Loan to KIVA failed with Message:" + resObject);

                handleAPIIntegrityIssues(resObject);

            }
        } catch (IOException e) {
            log.error("Post Loan to KIVA has failed", e);
            throw new RuntimeException(e);
        }
        return null;
    }

    public String getImageAsBase64(String imageName) {
        File imageFile = new File(imageName);
        byte[] imageBytes;
        try {
            imageBytes = FileCopyUtils.copyToByteArray(imageFile);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return Base64.getEncoder().encodeToString(imageBytes);
    }

    private KivaLoanAwaitingRepaymentData getLoanAccountsReadyForRepayments(String accessToken, Integer limit, Integer offset,
            String status) {

        HttpUrl.Builder builder = new HttpUrl.Builder().scheme(getConfigProperty("fineract.integrations.kiva.httpType"))
                .host(getConfigProperty("fineract.integrations.kiva.baseUrl"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.apiVersion"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerCode"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerId")).addPathSegment("loans")
                .addQueryParameter("limit", String.valueOf(limit)).addQueryParameter("offset", String.valueOf(offset))
                .addQueryParameter("status", status);

        String url = builder.build().toString();

        List<Throwable> exceptions = new ArrayList<>();

        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + accessToken).get().build();

        try (Response response = integrationHttpRetryService.execute("Kiva", "get repayment loans", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {
                return fromJson(JsonParser.parseString(resObject).getAsJsonObject());
            } else {
                log.error("Get Loans expecting repayment from KIVA failed with Message:" + resObject);

                handleAPIIntegrityIssues(resObject);

            }
        } catch (Exception e) {
            log.error("Get Loans expecting repayment from KIVA failed" + e);
            exceptions.add(e);
        }
        if (!CollectionUtils.isEmpty(exceptions)) {
            try {
                throw new JobExecutionException(exceptions);
            } catch (JobExecutionException e) {
                throw new RuntimeException(e);
            }
        }
        return null;
    }

    public KivaLoanAwaitingRepaymentData fromJson(JsonObject jsonResponse) {

        KivaLoanAwaitingRepaymentData loanResponse = new KivaLoanAwaitingRepaymentData();

        loanResponse.setTotal_records(jsonResponse.get("total_records").getAsInt());

        JsonArray dataArray = jsonResponse.getAsJsonArray("data");
        List<KivaLoanData> loanDataList = new ArrayList<>();
        for (int i = 0; i < dataArray.size(); i++) {
            JsonObject loanDataObject = dataArray.get(i).getAsJsonObject();

            KivaLoanData loanData = new KivaLoanData();

            loanData.setBorrower_count(loanDataObject.get("borrower_count").getAsInt());
            loanData.setInternal_loan_id(loanDataObject.get("internal_loan_id").getAsString());
            loanData.setInternal_client_id(loanDataObject.get("internal_client_id").getAsString());
            loanData.setPartner_id(loanDataObject.get("partner_id").getAsString());
            loanData.setPartner(loanDataObject.get("partner").getAsString());
            loanData.setKiva_id(loanDataObject.get("kiva_id").getAsString());
            loanData.setUuid(loanDataObject.get("uuid").getAsString());
            loanData.setName(loanDataObject.get("name").getAsString());
            loanData.setLocation(loanDataObject.get("location").getAsString());
            loanData.setStatus(loanDataObject.get("status").getAsString());
            loanData.setLoan_price(loanDataObject.get("loan_price").getAsString());
            loanData.setLoan_local_price(loanDataObject.get("loan_local_price").getAsString());
            loanData.setLoan_currency(loanDataObject.get("loan_currency").getAsString());
            loanData.setDelinquent(loanDataObject.get("delinquent").getAsBoolean());
            loanData.setFundedAmount(loanDataObject.get("fundedAmount").getAsBigDecimal());

            loanDataList.add(loanData);
        }
        loanResponse.setData(loanDataList);

        return loanResponse;
    }

    private Integer getKivaLoanPageSize(Integer totalRecords) {

        Integer totalPages = totalRecords / INITIAL_LOAN_LIMIT;
        Integer remainder = totalRecords % INITIAL_LOAN_LIMIT;

        if (remainder > 0) {
            totalPages++;
        }
        return totalPages;
    }

    private void postLoanRepaymentToKiva(String accessToken, String repayments) {
        HttpUrl urlBuilder = new HttpUrl.Builder().scheme(getConfigProperty("fineract.integrations.kiva.httpType"))
                .host(getConfigProperty("fineract.integrations.kiva.baseUrl"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.apiVersion"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerCode"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerId")).addPathSegment("repayments").build();

        String url = urlBuilder.toString();
        LOG.info("Post Loan Repayments to KIVA URL :=>" + url);

        RequestBody formBody = RequestBody.create(MediaType.parse(FORM_URL_CONTENT_TYPE), repayments);

        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + accessToken).post(formBody).build();

        List<Throwable> exceptions = new ArrayList<>();

        try (Response response = integrationHttpRetryService.execute("Kiva", "post repayments", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {

                JsonObject jsonResponse = JsonParser.parseString(resObject).getAsJsonObject();
                log.info("Loan Account Repayment Response from KIVA :=>" + resObject);

            } else {
                log.error("Post Loan Repayments to KIVA failed with Message:" + resObject);

                handleAPIIntegrityIssues(resObject);

            }
        } catch (Exception e) {
            log.error("Post Loan Repayments to KIVA has failed" + e);
            exceptions.add(e);
        }
        if (!CollectionUtils.isEmpty(exceptions)) {
            try {
                throw new JobExecutionException(exceptions);
            } catch (JobExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }

    @Override
    public boolean validateLoanKivaDetails(Loan loan) {
        Map<String,Object> kivaBusinessDetails = getKivaBusinessDetails(loan.getId());
        String loanUse = (String) kivaBusinessDetails.get(LOAN_USE);

        if ( loanUse == null || loanUse.isEmpty()) {
            throw new LoanDueDiligenceException("validation.msg.loan.loanUse.cannot.be.blank", "Loan Use is required.");
        }
        if (loan.getDescription() == null) {
            throw new LoanDueDiligenceException("validation.msg.loan.description.cannot.be.blank", "Loan description required.");
        }

        ClientRecruitmentSurvey clientRecruitmentSurvey = clientRecruitmentSurveyRepository.getByClientId(loan.getClientId());
        if (clientRecruitmentSurvey == null) {
            throw new LoanDueDiligenceException("validation.msg.client.recruitment.survey.required", "Client recruitment survey required");
        }
        String clientLocation = clientRecruitmentSurvey.getSurveyLocation().label();
        String clientCountry = clientRecruitmentSurvey.getCountry().label();

        if (clientCountry == null) {
            throw new LoanDueDiligenceException("validation.msg.client.recruitment.survey.country.required",
                    "Client recruitment survey country required");
        }
        if (clientLocation == null) {
            throw new LoanDueDiligenceException("validation.msg.client.recruitment.survey.location.required",
                    "Client recruitment survey location required");
        }

        List<KivaLocation> locations = this.kivaLocationRepository.findAll();
        KivaLocation kivaLocation = locations.stream().filter(location -> clientLocation.equalsIgnoreCase(location.getLocation())
                && clientCountry.equalsIgnoreCase(location.getCountry())).findAny().orElse(null);
        if (kivaLocation == null) {
            throw new LoanDueDiligenceException("validation.msg.client.survey.location.not.supported.by.kiva",
                    "Client Survey location/country not supported by kiva");
        }

        List<KivaCurrency> currencies = this.kivaCurrencyRepository.findAll();
        KivaCurrency kivaCurrency = currencies.stream()
                .filter(currency -> loan.getCurrency().getCode().equalsIgnoreCase(currency.getName())).findAny().orElse(null);
        if (kivaCurrency == null) {
            throw new LoanDueDiligenceException("validation.msg.loan.currency.not.supported.by.kiva",
                    "Loan Currency not supported by kiva");
        }

        List<KivaTheme> themes = this.kivaThemeRepository.findAll();
        KivaTheme kivaTheme = themes.stream().filter(theme -> loan.getDepartment().label().equalsIgnoreCase(theme.getName())).findAny()
                .orElse(null);
        if (kivaTheme == null) {
            throw new LoanDueDiligenceException("validation.msg.loan.department.not.supported.by.kiva", KIVA_DEPARTMENT_NOT_FOUND);
        }
        try {
            final DocumentData documentData = this.documentReadPlatformService.retrieveKivaLoanProfileImage("loans", loan.getId());
        } catch (EmptyResultDataAccessException e) {
            throw new LoanDueDiligenceException("validation.msg.loan.profile.image.not.uploaded", "Loan profile image not uploaded");
        }

        getActivityId(loan); //used to verify if the sector and activity are as expected

        return true;
    }

    @Override
    @CronTarget(jobName = JobName.DOWNLOAD_KIVA_DEPENDENCIES_META_DATA)
    public void updateKivaDependenciesMetaData() {
        LOG.info("starting download kiva metadata job");
        String accessToken = authenticateToKiva();
        updateKivaSupportedCurrencies(accessToken);
        updateKivaSupportedThemes(accessToken);
        updateKivaSupportedLocations(accessToken);
        LOG.info("end download kiva metadata job");

    }

    private void updateKivaSupportedCurrencies(String accessToken) {

        HttpUrl.Builder builder = new HttpUrl.Builder().scheme(getConfigProperty("fineract.integrations.kiva.httpType"))
                .host(getConfigProperty("fineract.integrations.kiva.baseUrl"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.apiVersion"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerCode"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerId")).addPathSegment("config")
                .addPathSegment("locales");

        String url = builder.build().toString();

        List<Throwable> exceptions = new ArrayList<>();
        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + accessToken).get().build();

        try (Response response = integrationHttpRetryService.execute("Kiva", "get supported currencies", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {
                ObjectMapper objectMapper = new ObjectMapper();
                KivaSupportedCurrencyData data = objectMapper.readValue(resObject, KivaSupportedCurrencyData.class);
                List<KivaCurrency> currencies = new ArrayList<KivaCurrency>();
                for (KivaLocaleData locale : data.getLocales()) {
                    KivaCurrency currency = new KivaCurrency();
                    currency.setName(locale.getCurrency());
                    currency.setLanguage(locale.getLanguageCode());
                    currencies.add(currency);
                }

                this.kivaCurrencyRepository.truncateTable();
                this.kivaCurrencyRepository.saveAllAndFlush(currencies);
            } else {
                log.error("Get supported currencies from KIVA failed with Message:" + resObject);

                handleAPIIntegrityIssues(resObject);

            }
        } catch (Exception e) {
            log.error("Get supported currencies from KIVA failed" + e);
            exceptions.add(e);
        }
        if (!CollectionUtils.isEmpty(exceptions)) {
            try {
                throw new JobExecutionException(exceptions);
            } catch (JobExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private void updateKivaSupportedThemes(String accessToken) {

        HttpUrl.Builder builder = new HttpUrl.Builder().scheme(getConfigProperty("fineract.integrations.kiva.httpType"))
                .host(getConfigProperty("fineract.integrations.kiva.baseUrl"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.apiVersion"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerCode"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerId")).addPathSegment("config")
                .addPathSegment("themes");

        String url = builder.build().toString();

        List<Throwable> exceptions = new ArrayList<>();
        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + accessToken).get().build();

        try (Response response = integrationHttpRetryService.execute("Kiva", "get supported themes", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {
                ObjectMapper objectMapper = new ObjectMapper();
                KivaSupportedThemeData data = objectMapper.readValue(resObject, KivaSupportedThemeData.class);
                List<KivaTheme> themes = new ArrayList<KivaTheme>();
                for (ThemeData theme : data.getThemes()) {
                    KivaTheme kivaTheme = new KivaTheme();
                    kivaTheme.setThemeId(theme.getThemeTypeId());
                    kivaTheme.setName(theme.getThemeType());
                    themes.add(kivaTheme);
                }

                this.kivaThemeRepository.truncateTable();
                this.kivaThemeRepository.saveAllAndFlush(themes);
            } else {
                log.error("Get supported themese from KIVA failed with Message:" + resObject);

                handleAPIIntegrityIssues(resObject);

            }
        } catch (Exception e) {
            log.error("Get supported themes from KIVA failed" + e);
            exceptions.add(e);
        }
        if (!CollectionUtils.isEmpty(exceptions)) {
            try {
                throw new JobExecutionException(exceptions);
            } catch (JobExecutionException e) {
                throw new RuntimeException(e);
            }
        }

    }

    private void updateKivaSupportedLocations(String accessToken) {

        HttpUrl.Builder builder = new HttpUrl.Builder().scheme(getConfigProperty("fineract.integrations.kiva.httpType"))
                .host(getConfigProperty("fineract.integrations.kiva.baseUrl"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.apiVersion"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerCode"))
                .addPathSegment(getConfigProperty("fineract.integrations.kiva.partnerId")).addPathSegment("config")
                .addPathSegment("locations");

        String url = builder.build().toString();

        List<Throwable> exceptions = new ArrayList<>();
        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + accessToken).get().build();

        try (Response response = integrationHttpRetryService.execute("Kiva", "get supported locations", kivaHttpClient, request)) {
            String resObject = response.body() != null ? response.body().string() : "";
            if (response.isSuccessful()) {
                ObjectMapper objectMapper = new ObjectMapper();
                KivaSupportedLocationData data = objectMapper.readValue(resObject, KivaSupportedLocationData.class);
                List<KivaLocation> locations = new ArrayList<KivaLocation>();
                for (KivaLocationData location : data.getLocations()) {
                    KivaLocation kivaLocation = new KivaLocation();
                    kivaLocation.setCountry(location.getCountry());
                    kivaLocation.setLocation(location.getLocation());
                    kivaLocation.setFullName(location.getFullName());
                    locations.add(kivaLocation);
                }

                this.kivaLocationRepository.truncateTable();
                this.kivaLocationRepository.saveAllAndFlush(locations);
            } else {
                log.error("Get supported locations from KIVA failed with Message:" + resObject);

                handleAPIIntegrityIssues(resObject);

            }
        } catch (Exception e) {
            log.error("Get supported locations from KIVA failed" + e);
            exceptions.add(e);
        }
        if (!CollectionUtils.isEmpty(exceptions)) {
            try {
                throw new JobExecutionException(exceptions);
            } catch (JobExecutionException e) {
                throw new RuntimeException(e);
            }
        }

    }

    private static final class KivaPreflightValidationException extends RuntimeException {

        private final String failureStage;
        private final String failureCategory;

        private KivaPreflightValidationException(String failureStage, String failureCategory, String message) {
            super(message);
            this.failureStage = failureStage;
            this.failureCategory = failureCategory;
        }

        private static KivaPreflightValidationException aggregate(List<KivaPreflightValidationException> validationFailures) {
            if (validationFailures.size() == 1) {
                return validationFailures.get(0);
            }

            StringBuilder message = new StringBuilder();
            for (KivaPreflightValidationException validationFailure : validationFailures) {
                if (message.length() > 0) {
                    message.append("; ");
                }
                message.append(validationFailure.getFailureCategory()).append(": ").append(validationFailure.getMessage());
            }
            return new KivaPreflightValidationException(STAGE_PREFLIGHT_VALIDATION, CATEGORY_MULTIPLE_DATA_INTEGRITY_ISSUES,
                    message.toString());
        }

        private String getFailureStage() {
            return failureStage;
        }

        private String getFailureCategory() {
            return failureCategory;
        }
    }

}
