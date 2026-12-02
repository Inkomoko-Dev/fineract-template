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

import com.google.common.base.Splitter;
import com.google.common.collect.Iterables;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import okhttp3.Credentials;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.fineract.accounting.glaccount.data.GLAccountData;
import org.apache.fineract.accounting.producttoaccountmapping.data.PaymentTypeToGLAccountMapper;
import org.apache.fineract.accounting.producttoaccountmapping.service.ProductToGLAccountMappingReadPlatformService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.dataqueries.service.ReadWriteNonCoreDataService;
import org.apache.fineract.portfolio.address.service.ClientAddressLocationValidator;
import org.apache.fineract.portfolio.client.domain.ClientOtherInfo;
import org.apache.fineract.portfolio.client.domain.ClientOtherInfoRepository;
import org.apache.fineract.portfolio.client.exception.ClientOtherInfoNotFoundException;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.data.DisbursementRequestData;
import org.apache.fineract.portfolio.loanaccount.data.PaymentHubStatusQueryResult;
import org.apache.fineract.portfolio.loanaccount.data.PaymentHubTransactionStatus;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.PaymentHubDisbursementPoll;
import org.apache.fineract.portfolio.loanaccount.domain.PaymentHubDisbursementPollRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDueDiligenceInfo;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDueDiligenceInfoRepository;
import org.apache.fineract.portfolio.loanaccount.exception.LoanDisbursementRequestException;
import org.apache.fineract.portfolio.loanaccount.service.EntityDisbursementDefaultsService;
import org.apache.fineract.portfolio.loanproduct.data.LoanProductData;
import org.apache.fineract.portfolio.loanproduct.service.LoanProductReadPlatformService;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.paymenttype.data.PaymentTypeData;
import org.apache.fineract.portfolio.paymenttype.service.PaymentTypeReadPlatformService;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class DisbursementRequestServiceImpl implements DisbursementRequestService {

    private static final Logger LOG = LoggerFactory.getLogger(DisbursementRequestServiceImpl.class);

    private final ClientOtherInfoRepository clientOtherInfoRepository;

    private final PaymentTypeReadPlatformService paymentTypeReadPlatformService;

    private final NoteRepository noteRepository;

    private final ClientAddressLocationValidator clientAddressLocationValidator;

    private final LoanProductReadPlatformService loanProductReadPlatformService;

    final ProductToGLAccountMappingReadPlatformService accountMappingReadPlatformService;

    private final ReadWriteNonCoreDataService readWriteNonCoreDataService;

    private final LoanDueDiligenceInfoRepository loanDueDiligenceInfoRepository;

    private final EntityDisbursementDefaultsService entityDisbursementDefaultsService;

    private final PlatformTransactionManager transactionManager;

    private final PaymentHubDisbursementPollRepository paymentHubDisbursementPollRepository;

    private OkHttpClient client = new OkHttpClient();
    private Gson gson = new Gson();
    @Autowired
    private Environment env;

    private String authenticateToIntegrationApi() {

        String credential = Credentials.basic(getConfigProperty("fineract.integrations.inkomoko.rest.username"),
                getConfigProperty("fineract.integrations.inkomoko.rest.password"));

        Request request = new Request.Builder().url(getConfigProperty("fineract.integrations.inkomoko.rest.authenticationUrl"))
                .header("Authorization", credential).build();
        Gson gson = new GsonBuilder().create();
        OkHttpClient client = new OkHttpClient();
        Response response = null;
        try {
            response = client.newCall(request).execute();
            String resObject = response.body().string();
            if (response.isSuccessful()) {

                JsonObject jsonResponse = JsonParser.parseString(resObject).getAsJsonObject();
                String accessToken = jsonResponse.get("access_token").getAsString();

                LOG.info("Login to Payment Hub is Successful");
                return accessToken;
            } else {
                LOG.error("Login to Payment Hub has failed:" + resObject);
                throw new LoanDisbursementRequestException(
                        "The disbursement could not be sent to the Payment Hub. Please try again later or contact support.",
                        "integration.disbursementRequest.loginFailed");
            }
        } catch (LoanDisbursementRequestException e) {
            throw e;
        } catch (Exception e) {
            LOG.error("Login to Payment Hub failed", e);
            throw new LoanDisbursementRequestException(
                    "The disbursement could not be sent to the Payment Hub. Please try again later or contact support.",
                    "integration.disbursementRequest.loginFailed");
        }
    }

    private String getConfigProperty(String propertyName) {
        return this.env.getProperty(propertyName);
    }

    @Override
    public String disburseRequestLoan(Loan loan, JsonCommand command) {
        String token = authenticateToIntegrationApi();
        final ClientOtherInfo clientOtherInfo = this.clientOtherInfoRepository.getByClientId(loan.client().getId());
        if (clientOtherInfo == null) {
            throw new ClientOtherInfoNotFoundException(null, loan.client().getId());
        }

        final LoanDisbursementDetails disbursementDetail = loan.getNextUndisbursedDisbursementDetail();
        if (disbursementDetail == null) {
            throw new LoanDisbursementRequestException("Missing disbursement details for this loan",
                    "integration.disbursementRequest.missingDisbursementDetails");
        }
        final int trancheNumber = loan.getDisbursementTrancheNumber(disbursementDetail);
        final BigDecimal totalDisbursementCharge = trancheNumber == 1 ? getDisbursementChargeAmount(loan) : BigDecimal.ZERO;

        final BigDecimal disbursementPrincipal = resolveDisbursementRequestPrincipal(loan);
        if (totalDisbursementCharge.compareTo(disbursementPrincipal) > 0) {
            throw new LoanDisbursementRequestException("Disbursement charge is greater than the loan amount ",
                    "integration.disbursementRequest.chargeGreaterThanLoanAmount");
        }

        BigDecimal totalPrincipalToBeDisbursed = disbursementPrincipal.subtract(totalDisbursementCharge);
        LOG.info(" Loan Id :=>  [ " + loan.getId() + " ]  Tranche Principal  [" + disbursementPrincipal + "  ]  Currency   [ "
                + loan.getPrincpal().getCurrencyCode() + "  ]  Total Principal to be disbursed to middleware  ==>  ["
                + totalPrincipalToBeDisbursed + " ]  Total Disbursement Charge  ==>  " + totalDisbursementCharge);

        Long paymentTypeId = command.longValueOfParameterNamed("paymentTypeId");
        final PaymentTypeData paymentTypes = this.paymentTypeReadPlatformService.retrieveOne(paymentTypeId);
        // Deterministic idempotency key: same disbursement event => same requestId on retries
        final String disbursementDetailIdPart = (disbursementDetail != null && disbursementDetail.getId() != null)
                ? disbursementDetail.getId().toString()
                : "0";
        final String requestId = "cbs_disb_" + loan.getId() + "_" + disbursementDetailIdPart;
        final String loanOfficer = loan.getLoanOfficer().emailAddress();
        final String clientName = loan.getClient().getDisplayName();
        final String narration = "Loan Disbursement for Loan Account No: " + loan.getAccountNumber() + "  Client " + clientName;
        String resolvedLocation = this.clientAddressLocationValidator.resolveRequiredLocation(loan.getClient().getId());
        final LocalDate disbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        if (this.entityDisbursementDefaultsService.resolve(loan, disbursementDate).isApplicable()) {
            if (disbursementDetail != null && StringUtils.isNotBlank(disbursementDetail.getBudgetLocation())) {
                resolvedLocation = disbursementDetail.getBudgetLocation();
            } else {
                resolvedLocation = this.entityDisbursementDefaultsService.resolve(loan, disbursementDate).getBudgetLocation();
            }
        }

        LoanProductData loanProductData=  this.loanProductReadPlatformService.retrieveLoanProduct(loan.getLoanProduct().getId());

        Collection<PaymentTypeToGLAccountMapper> paymentChannelToFundSourceMappings = null;

        if (loanProductData.hasAccountingEnabled()) {
            paymentChannelToFundSourceMappings = this.accountMappingReadPlatformService
                    .fetchPaymentTypeToFundSourceMappingsForLoanProduct(loan.getLoanProduct().getId());
        }

        GLAccountData fundSource = null;

        if (paymentChannelToFundSourceMappings != null) {
            for (PaymentTypeToGLAccountMapper m : paymentChannelToFundSourceMappings) {
                if (m.getPaymentType().getId().equals(paymentTypes.getId())) {
                    fundSource = m.getFundSourceAccount();
                    break;
                }
            }
        }

        String glCode = null;
        if (fundSource != null) {
            glCode = Iterables.get(Splitter.on('-').split(fundSource.getGlCode()), 0);
        }

        refreshVendorFxForDisbursementDate(loan, disbursementDetail, command);

        DisbursementRequestData disbursementRequestData = new DisbursementRequestData(requestId, loan.getAccountNumber(),
                totalPrincipalToBeDisbursed, loan.getPrincpal().getCurrencyCode(), paymentTypes.getName(), paymentTypes.getId(), disbursementDetail.getClientPhoneNumber(),
                disbursementDetail.getClientAccountNumber(), disbursementDetail.getClientBankName(), "CBS", paymentTypeId);
        disbursementRequestData.setLoanId(loan.getId());

        if (disbursementDetail.getPaymentToType().equals(LoanDisbursementDetails.PaymentToType.CLIENT)) {
            disbursementRequestData.setBeneficiaryName(clientName);
        } else if (disbursementDetail.getPaymentToType().equals(LoanDisbursementDetails.PaymentToType.SUPPLIER)){
            disbursementRequestData.setBeneficiaryName(disbursementDetail.getBeneficiaryName());
        }
        disbursementRequestData.setDisbursementType(disbursementDetail.getDisbursementType());
        disbursementRequestData.setFxRate(disbursementDetail.getFxRate());
        disbursementRequestData.setUsdAmount(disbursementDetail.getUsdAmount());
        disbursementRequestData.setFxSource(disbursementDetail.getFxSource());
        if (disbursementDetail.getFxTimestamp() != null) {
            disbursementRequestData.setFxTimestamp(disbursementDetail.getFxTimestamp().toString());
        }

        disbursementRequestData.setNarration(narration);
        disbursementRequestData.setNotifier(loanOfficer);
        disbursementRequestData.setLocation(resolvedLocation);
        disbursementRequestData.setGlCode(glCode);
        disbursementRequestData.setTransactionType("DISBURSEMENT");

        MediaType JSON = MediaType.get("application/json; charset=utf-8");
        logDisbursementRequestPayload(loan, requestId, disbursementDetail, disbursementRequestData);
        String requestJson;
        try {
            requestJson = gson.toJson(disbursementRequestData);
        } catch (RuntimeException e) {
            LOG.error("Failed to serialize Payment Hub disbursement payload for loanId={}, requestId={}, payloadClass={}", loan.getId(),
                    requestId, disbursementRequestData.getClass().getName(), e);
            throw e;
        }

        RequestBody body = RequestBody.create(requestJson, JSON);
        Request request = new Request.Builder().url(getConfigProperty("fineract.integrations.inkomoko.rest.initiate.disbursement"))
                .addHeader("Authorization", "Bearer " + token).post(body).build();
        try (Response response = client.newCall(request).execute()) {
            String responseBody = null;
            if (response.body() != null) {
                responseBody = response.body().string();
            }
            if (response.isSuccessful()) {
                LOG.info("Payment Hub disbursement request accepted loanId={}, requestId={}, httpStatus={}, responseBody={}", loan.getId(),
                        requestId, response.code(), responseBody);
                final Note responseNote = Note.loanNote(loan, paymentHubSubmissionSuccessNote(requestId));
                this.noteRepository.saveAndFlush(responseNote);
                registerPendingPaymentHubDisbursement(loan, command, requestId, disbursementDetail, responseBody);
            } else {
                final int responseCode = response.code();
                final PaymentHubErrorResponse parsedError = parsePaymentHubErrorResponse(responseBody);
                final String errorCategory = disbursementFailureCategory(responseCode, parsedError);
                final String userMessage = failureMessage(errorCategory, parsedError);
                LOG.error("Payment Hub disbursement request rejected loanId={}, requestId={}, httpStatus={}, category={}, responseBody={}",
                        loan.getId(), requestId, responseCode, errorCategory, responseBody);
                saveLoanNoteOutsideCurrentTransaction(loan, paymentHubSubmissionFailureNote(requestId, userMessage));
                throw new LoanDisbursementRequestException(userMessage, "integration.disbursementRequest." + errorCategory, requestId);
            }

        } catch (IOException e) {
            LOG.error("Connection failure while sending Payment Hub disbursement request loanId={}, requestId={}", loan.getId(), requestId,
                    e);
            final String userMessage = "There was a connection issue while sending the disbursement to the Payment Hub. Please try again.";
            saveLoanNoteOutsideCurrentTransaction(loan, paymentHubSubmissionFailureNote(requestId, userMessage));
            throw new LoanDisbursementRequestException(userMessage, "integration.disbursementRequest.connectionFailed", requestId);
        }
        return requestId;
    }

    static boolean shouldPollPaymentHubStatus(final PaymentHubTransactionStatus status) {
        if (status == null || StringUtils.isBlank(status.getStatus())) {
            return true;
        }
        return status.isPending();
    }

    private void registerPendingPaymentHubDisbursement(final Loan loan, final JsonCommand command, final String requestId,
            final LoanDisbursementDetails disbursementDetail, final String responseBody) {
        final PaymentHubTransactionStatus hubStatus = PaymentHubTransactionStatus.parse(responseBody);
        if (!shouldPollPaymentHubStatus(hubStatus)) {
            return;
        }
        final String transactionId = hubStatus == null ? null : hubStatus.getTransactionId();
        final Long paymentTypeId = command.longValueOfParameterNamed("paymentTypeId");
        final LocalDate actualDisbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        final Long disbursementDetailId = disbursementDetail == null ? null : disbursementDetail.getId();
        final Optional<PaymentHubDisbursementPoll> existing = this.paymentHubDisbursementPollRepository.findByRequestId(requestId);
        final PaymentHubDisbursementPoll poll;
        if (existing.isPresent()) {
            poll = existing.get();
            poll.reopenPending(transactionId, paymentTypeId, actualDisbursementDate, disbursementDetailId);
        } else {
            poll = PaymentHubDisbursementPoll.pending(loan.getId(), disbursementDetailId, requestId, transactionId, paymentTypeId,
                    actualDisbursementDate);
        }
        if (command.parameterExists(LoanApiConstants.mfiCodeParameterName)) {
            poll.setPostingMfiCode(StringUtils.trimToEmpty(command.stringValueOfParameterNamed(LoanApiConstants.mfiCodeParameterName)));
        }
        this.paymentHubDisbursementPollRepository.save(poll);
        LOG.info("Registered pending Payment Hub disbursement for status polling loanId={}, requestId={}, transactionId={}", loan.getId(),
                requestId, transactionId);
    }

    @Override
    public String paymentHubAccessToken() {
        return authenticateToIntegrationApi();
    }

    @Override
    public PaymentHubStatusQueryResult queryTransactionStatus(final String accessToken, final String requestId, final String transactionId) {
        final String url = getConfigProperty("fineract.integrations.inkomoko.rest.query.transaction.status");
        if (StringUtils.isBlank(url) || "XXXXXX".equals(url)) {
            throw new LoanDisbursementRequestException("Payment Hub transaction status URL is not configured.",
                    "integration.disbursementRequest.statusQueryNotConfigured");
        }
        final String requestJson = PaymentHubTransactionStatus.queryRequestJson(requestId, transactionId);
        if ("{}".equals(requestJson)) {
            throw new LoanDisbursementRequestException("A Payment Hub request id or transaction id is required to check status.",
                    "integration.disbursementRequest.statusQueryMissingIdentifier");
        }
        final MediaType json = MediaType.get("application/json; charset=utf-8");
        final Request request = new Request.Builder().url(url).addHeader("Authorization", "Bearer " + accessToken)
                .post(RequestBody.create(requestJson, json)).build();
        try (Response response = client.newCall(request).execute()) {
            final String responseBody = response.body() == null ? null : response.body().string();
            if (response.isSuccessful()) {
                final PaymentHubTransactionStatus parsed = PaymentHubTransactionStatus.parse(responseBody);
                if (parsed == null) {
                    LOG.error("Payment Hub status response could not be read requestId={}, httpStatus={}, responseBody={}", requestId,
                            response.code(), responseBody);
                    return PaymentHubStatusQueryResult.error(response.code(), null, "Payment Hub status response could not be read.");
                }
                LOG.info("Payment Hub status query loan requestId={}, transactionId={}, status={}, statusCode={}", requestId, transactionId,
                        parsed.getStatus(), parsed.getStatusCode());
                return PaymentHubStatusQueryResult.success(response.code(), parsed);
            }
            final PaymentHubErrorResponse parsedError = parsePaymentHubErrorResponse(responseBody);
            final String errorCode = parsedError == null ? null : parsedError.code;
            final String errorMessage = parsedError == null || StringUtils.isBlank(parsedError.message) ? responseBody : parsedError.message;
            LOG.error("Payment Hub status query failed requestId={}, httpStatus={}, code={}, responseBody={}", requestId, response.code(),
                    errorCode, responseBody);
            return PaymentHubStatusQueryResult.error(response.code(), errorCode, errorMessage);
        } catch (IOException e) {
            LOG.error("Connection failure while querying Payment Hub status requestId={}, transactionId={}", requestId, transactionId, e);
            throw new LoanDisbursementRequestException(
                    "There was a connection issue while checking the Payment Hub status. The check will be tried again.",
                    "integration.disbursementRequest.statusQueryFailed");
        }
    }

    static String disbursementFailureCategory(final int responseCode) {
        return disbursementFailureCategory(responseCode, null);
    }

    public static String disbursementFailureCategory(final int responseCode, final PaymentHubErrorResponse parsedError) {
        if (parsedError != null && "VALIDATION_FAILED".equals(parsedError.code)) {
            return "validationFailed";
        }
        if (parsedError != null && "MALFORMED_REQUEST".equals(parsedError.code)) {
            return "validationFailed";
        }
        if (responseCode == 408 || responseCode == 504) {
            return "timeout";
        }
        if (responseCode == 400 || responseCode == 422) {
            return "validationFailed";
        }
        if (responseCode >= 400 && responseCode < 500) {
            return "paymentHubRejection";
        }
        return "serviceUnavailable";
    }

    static String paymentHubSubmissionSuccessNote(final String requestId) {
        return "Disbursement request sent to the Payment Hub successfully. Reference: " + requestId;
    }

    static String paymentHubSubmissionFailureNote(final String requestId, final String userMessage) {
        final String detail = StringUtils.isBlank(userMessage) ? "The Payment Hub could not accept the disbursement details."
                : userMessage.trim();
        if (StringUtils.isBlank(requestId)) {
            return "Payment Hub rejected this disbursement. " + detail;
        }
        return "Payment Hub rejected this disbursement. " + detail + " Reference: " + requestId;
    }

    private void saveLoanNoteOutsideCurrentTransaction(final Loan loan, final String noteText) {
        if (loan == null || StringUtils.isBlank(noteText)) {
            return;
        }
        try {
            final TransactionTemplate template = new TransactionTemplate(this.transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.execute(status -> {
                this.noteRepository.saveAndFlush(Note.loanNote(loan, noteText));
                return null;
            });
        } catch (RuntimeException e) {
            LOG.warn("Unable to persist Payment Hub disbursement failure note for loanId={}", loan.getId(), e);
        }
    }

    public static String failureMessage(final String errorCategory, final PaymentHubErrorResponse parsedError) {
        if (parsedError != null && !parsedError.fieldErrors.isEmpty()) {
            return String.join("; ", parsedError.fieldErrors);
        }
        if (parsedError != null && StringUtils.isNotBlank(parsedError.message) && "validationFailed".equals(errorCategory)) {
            return parsedError.message;
        }
        return defaultFailureMessage(errorCategory);
    }

    public static PaymentHubErrorResponse parsePaymentHubErrorResponse(final String responseBody) {
        if (StringUtils.isBlank(responseBody)) {
            return null;
        }
        try {
            final JsonElement element = JsonParser.parseString(responseBody);
            if (!element.isJsonObject()) {
                return null;
            }
            final JsonObject body = element.getAsJsonObject();
            final String code = jsonString(body, "code");
            final String message = jsonString(body, "message");
            final List<String> fieldErrors = new ArrayList<>();
            if (body.has("errors") && body.get("errors").isJsonArray()) {
                for (final JsonElement errorElement : body.getAsJsonArray("errors")) {
                    if (!errorElement.isJsonObject()) {
                        continue;
                    }
                    final JsonObject error = errorElement.getAsJsonObject();
                    final String field = jsonString(error, "field");
                    final String fieldMessage = jsonString(error, "message");
                    if (StringUtils.isNotBlank(field) && StringUtils.isNotBlank(fieldMessage)) {
                        fieldErrors.add(field + ": " + fieldMessage);
                    } else if (StringUtils.isNotBlank(fieldMessage)) {
                        fieldErrors.add(fieldMessage);
                    }
                }
            }
            return new PaymentHubErrorResponse(code, message, fieldErrors);
        } catch (RuntimeException e) {
            LOG.warn("Unable to parse Payment Hub error response", e);
            return null;
        }
    }

    private static String jsonString(final JsonObject object, final String property) {
        if (object == null || !object.has(property) || object.get(property).isJsonNull()) {
            return null;
        }
        return object.get(property).getAsString();
    }

    private static String defaultFailureMessage(final String errorCategory) {
        switch (errorCategory) {
            case "timeout":
            case "connectionFailed":
                return "There was a connection issue while sending the disbursement to the Payment Hub. Please try again.";
            case "validationFailed":
                return "The Payment Hub could not accept the disbursement details. Please review them or contact support.";
            case "paymentHubRejection":
                return "Payment Hub rejected this disbursement. Please contact support.";
            default:
                return "The disbursement could not be sent to the Payment Hub. Please try again later or contact support.";
        }
    }

    public static final class PaymentHubErrorResponse {

        public final String code;
        public final String message;
        public final List<String> fieldErrors;

        public PaymentHubErrorResponse(final String code, final String message, final List<String> fieldErrors) {
            this.code = code;
            this.message = message;
            this.fieldErrors = fieldErrors;
        }
    }

    private void refreshVendorFxForDisbursementDate(final Loan loan, final LoanDisbursementDetails disbursementDetail,
            final JsonCommand command) {
        if (!LoanDisbursementDetails.DisbursementType.VENDOR.name().equals(disbursementDetail.getDisbursementType())) {
            return;
        }

        final boolean isSouthSudanSsp = isSouthSudanLoan(loan) && "SSP".equalsIgnoreCase(loan.getPrincpal().getCurrencyCode());
        if (!isSouthSudanSsp) {
            return;
        }

        final LocalDate disbursementDate = command.localDateValueOfParameterNamed("actualDisbursementDate");
        if (disbursementDate == null) {
            return;
        }

        final BigDecimal manualFxRate = command.bigDecimalValueOfParameterNamed(LoanApiConstants.fxRateParameterName);
        final BigDecimal fxRate;
        final LocalDateTime fxTimestamp;
        final String fxSource;

        if (manualFxRate != null) {
            fxRate = manualFxRate;
            fxTimestamp = DateUtils.getLocalDateTimeOfTenant();
            fxSource = "MANUAL_ENTRY";
        } else {
            fxRate = this.readWriteNonCoreDataService.getFxRateForDate("Fx_rate", loan.getOfficeId(), disbursementDate);
            fxTimestamp = this.readWriteNonCoreDataService.getFxTimestampForDate("Fx_rate", loan.getOfficeId(), disbursementDate);
            fxSource = "CBS_DAILY_RATE";
        }

        if (fxRate == null || fxRate.compareTo(BigDecimal.ZERO) <= 0) {
            throw new LoanDisbursementRequestException("FX rate is required for vendor disbursement on " + disbursementDate,
                    "validation.msg.loanapproval.fxRate.required");
        }

        disbursementDetail.setFxRate(fxRate);
        disbursementDetail.setFxTimestamp(fxTimestamp);
        disbursementDetail.setFxSource(fxSource);
        disbursementDetail.setUsdAmount(loan.getPrincpal().getAmount().divide(fxRate, 6, RoundingMode.HALF_UP));
    }

    private boolean isSouthSudanLoan(final Loan loan) {
        final LoanDueDiligenceInfo loanDueDiligenceInfo = this.loanDueDiligenceInfoRepository.findLoanDueDiligenceInfoByLoanId(loan.getId());
        if (loanDueDiligenceInfo != null && loanDueDiligenceInfo.getCountry() != null
                && StringUtils.isNotBlank(loanDueDiligenceInfo.getCountry().label())) {
            return "SOUTH SUDAN".equalsIgnoreCase(StringUtils.normalizeSpace(loanDueDiligenceInfo.getCountry().label()));
        }
        return "SSP".equalsIgnoreCase(loan.getPrincpal().getCurrencyCode());
    }

    private void logDisbursementRequestPayload(Loan loan, String requestId, LoanDisbursementDetails disbursementDetail,
            DisbursementRequestData disbursementRequestData) {
        Object sourceFxTimestamp = disbursementDetail.getFxTimestamp();
        LOG.info("Preparing Payment Hub disbursement payload loanId={}, requestId={}, disbursementDetailId={}, sourceFxTimestampType={}, "
                + "sourceFxTimestampValue={}, payloadFxTimestampType={}, payloadFxTimestampValue={}", loan.getId(), requestId,
                disbursementDetail.getId(), typeName(sourceFxTimestamp), sourceFxTimestamp, typeName(disbursementRequestData.getFxTimestamp()),
                disbursementRequestData.getFxTimestamp());

        for (Field field : DisbursementRequestData.class.getDeclaredFields()) {
            try {
                field.setAccessible(true);
                Object value = field.get(disbursementRequestData);
                LOG.debug("Payment Hub disbursement payload field loanId={}, requestId={}, field={}, declaredType={}, valueType={}, value={}",
                        loan.getId(), requestId, field.getName(), field.getType().getName(), typeName(value), value);
            } catch (IllegalAccessException e) {
                LOG.warn("Unable to inspect Payment Hub disbursement payload field loanId={}, requestId={}, field={}", loan.getId(), requestId,
                        field.getName(), e);
            }
        }
    }

    private String typeName(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

    static BigDecimal resolveDisbursementRequestPrincipal(Loan loan) {
        loan.alignUndisbursedTranchesToApprovedPrincipal();
        return loan.getDisburseAmountForTemplate();
    }

    public static BigDecimal getDisbursementChargeAmount(Loan loan) {
        BigDecimal chargeAmount = BigDecimal.ZERO;
        final Collection<LoanCharge> loanCharges = loan.getLoanCharges();

        for (final LoanCharge loanCharge : loanCharges) {
            if (loanCharge.isDueAtDisbursement() && loanCharge.isChargePending() && loanCharge.isActive()) {
                chargeAmount = chargeAmount.add(loanCharge.amount());
            }
        }
        return chargeAmount;
    }
}
