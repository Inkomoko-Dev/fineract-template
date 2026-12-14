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

import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.api.ApiRequestParameterHelper;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.PlatformServiceUnavailableException;
import org.apache.fineract.infrastructure.core.serialization.ApiRequestJsonSerializationSettings;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.creditbureau.data.CreditBureauConfigurationData;
import org.apache.fineract.infrastructure.creditbureau.data.CreditBureauData;
import org.apache.fineract.infrastructure.creditbureau.data.CreditBureauLoanProductMappingData;
import org.apache.fineract.infrastructure.creditbureau.data.OrganisationCreditBureauData;
import org.apache.fineract.infrastructure.creditbureau.service.CrbVerificationAttempts;
import org.apache.fineract.infrastructure.creditbureau.service.CreditBureauLoanProductMappingReadPlatformService;
import org.apache.fineract.infrastructure.creditbureau.service.CreditBureauReadConfigurationService;
import org.apache.fineract.infrastructure.creditbureau.service.CreditBureauReadPlatformService;
import org.apache.fineract.infrastructure.creditbureau.service.OrganisationCreditBureauReadPlatformService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.data.CrbKenyaMetropolRequestData;
import org.apache.fineract.portfolio.loanaccount.data.TransUnionRwandaCrbReportData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.MetropolCrbReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.TransUnionCrbConsumerVerificationReadPlatformService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Scope;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Path("/CreditBureauConfiguration")
@Component
@Scope("singleton")
@Tag(name = "Credit Bureau Configuration", description = "")
public class CreditBureauConfigurationAPI {

    private static final Logger LOG = LoggerFactory.getLogger(CreditBureauConfigurationAPI.class);

    private final Set<String> responseDataParameters = new HashSet<>(
            Arrays.asList("creditBureauId", "alias", "country", "creditBureauProductId", "startDate", "endDate", "isActive"));
    private final String resourceNameForPermissions = "CreditBureau";
    private final PlatformSecurityContext context;
    private final CreditBureauReadPlatformService readPlatformService;
    private final DefaultToApiJsonSerializer<CreditBureauData> toApiJsonSerializer;
    private final CreditBureauLoanProductMappingReadPlatformService readPlatformServiceCreditBureauLoanProduct;
    private final OrganisationCreditBureauReadPlatformService readPlatformServiceOrganisationCreditBureau;
    private final DefaultToApiJsonSerializer<CreditBureauLoanProductMappingData> toApiJsonSerializerCreditBureauLoanProduct;
    private final DefaultToApiJsonSerializer<OrganisationCreditBureauData> toApiJsonSerializerOrganisationCreditBureau;
    private final DefaultToApiJsonSerializer<CreditBureauConfigurationData> toApiJsonSerializerReport;
    private final ApiRequestParameterHelper apiRequestParameterHelper;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final CreditBureauReadConfigurationService creditBureauConfiguration;
    private final TransUnionCrbConsumerVerificationReadPlatformService transUnionCrbClientVerificationReadPlatformService;
    private final MetropolCrbReadPlatformService metropolCrbReadPlatformService;
    private final LoanReadPlatformService loanReadPlatformService;
    private final LoanRepositoryWrapper loanRepository;
    private final CrbVerificationAttempts verificationAttempts;

    @Autowired
    public CreditBureauConfigurationAPI(final PlatformSecurityContext context, final CreditBureauReadPlatformService readPlatformService,
            final DefaultToApiJsonSerializer<CreditBureauData> toApiJsonSerializer,
            final CreditBureauLoanProductMappingReadPlatformService readPlatformServiceCreditBureauLoanProduct,
            final CreditBureauReadConfigurationService readPlatformServiceCreditBureauConfiguration,
            final DefaultToApiJsonSerializer<CreditBureauLoanProductMappingData> toApiJsonSerializerCreditBureauLoanProduct,
            final OrganisationCreditBureauReadPlatformService readPlatformServiceOrganisationCreditBureau,
            final DefaultToApiJsonSerializer<OrganisationCreditBureauData> toApiJsonSerializerOrganisationCreditBureau,
            final ApiRequestParameterHelper apiRequestParameterHelper,
            final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService,
            final DefaultToApiJsonSerializer<CreditBureauConfigurationData> toApiJsonSerializerReport,
            final CreditBureauReadConfigurationService creditBureauConfiguration,
            final TransUnionCrbConsumerVerificationReadPlatformService transUnionCrbClientVerificationReadPlatformService,
            final MetropolCrbReadPlatformService metropolCrbReadPlatformService, final LoanReadPlatformService loanReadPlatformService,
            final LoanRepositoryWrapper loanRepository, final CrbVerificationAttempts verificationAttempts) {
        this.context = context;
        this.readPlatformService = readPlatformService;
        this.apiRequestParameterHelper = apiRequestParameterHelper;
        this.readPlatformServiceCreditBureauLoanProduct = readPlatformServiceCreditBureauLoanProduct;
        this.toApiJsonSerializerCreditBureauLoanProduct = toApiJsonSerializerCreditBureauLoanProduct;
        this.readPlatformServiceOrganisationCreditBureau = readPlatformServiceOrganisationCreditBureau;
        this.toApiJsonSerializerOrganisationCreditBureau = toApiJsonSerializerOrganisationCreditBureau;
        this.toApiJsonSerializer = toApiJsonSerializer;
        this.commandsSourceWritePlatformService = commandsSourceWritePlatformService;
        this.toApiJsonSerializerReport = toApiJsonSerializerReport;
        this.creditBureauConfiguration = creditBureauConfiguration;
        this.transUnionCrbClientVerificationReadPlatformService = transUnionCrbClientVerificationReadPlatformService;
        this.metropolCrbReadPlatformService = metropolCrbReadPlatformService;
        this.loanReadPlatformService = loanReadPlatformService;
        this.loanRepository = loanRepository;
        this.verificationAttempts = verificationAttempts;

    }

    @GET
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String getCreditBureau(@Context final UriInfo uriInfo) {
        this.context.authenticatedUser().validateHasReadPermission(this.resourceNameForPermissions);

        final Collection<CreditBureauData> creditBureau = this.readPlatformService.retrieveCreditBureau();

        final ApiRequestJsonSerializationSettings settings = this.apiRequestParameterHelper.process(uriInfo.getQueryParameters());
        return this.toApiJsonSerializer.serialize(settings, creditBureau, this.responseDataParameters);

    }

    @GET
    @Path("/mappings")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String getCreditBureauLoanProductMapping(@Context final UriInfo uriInfo) {
        this.context.authenticatedUser().validateHasReadPermission(this.resourceNameForPermissions);

        final Collection<CreditBureauLoanProductMappingData> creditBureauLoanProductMapping = this.readPlatformServiceCreditBureauLoanProduct
                .readCreditBureauLoanProductMapping();

        final ApiRequestJsonSerializationSettings settings = this.apiRequestParameterHelper.process(uriInfo.getQueryParameters());
        return this.toApiJsonSerializerCreditBureauLoanProduct.serialize(settings, creditBureauLoanProductMapping,
                this.responseDataParameters);

    }

    @GET
    @Path("/organisationCreditBureau")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String getOrganisationCreditBureau(@Context final UriInfo uriInfo) {
        this.context.authenticatedUser().validateHasReadPermission(this.resourceNameForPermissions);

        final Collection<OrganisationCreditBureauData> organisationCreditBureau = this.readPlatformServiceOrganisationCreditBureau
                .retrieveOrgCreditBureau();

        final ApiRequestJsonSerializationSettings settings = this.apiRequestParameterHelper.process(uriInfo.getQueryParameters());
        return this.toApiJsonSerializerOrganisationCreditBureau.serialize(settings, organisationCreditBureau, this.responseDataParameters);

    }

    @GET
    @Path("/config/{organisationCreditBureauId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String getConfiguration(@PathParam("organisationCreditBureauId") final Long organisationCreditBureauId,
            @Context final UriInfo uriInfo) {

        this.context.authenticatedUser().validateHasReadPermission(this.resourceNameForPermissions);

        final Collection<CreditBureauConfigurationData> configurationData = this.creditBureauConfiguration
                .readConfigurationByOrganisationCreditBureauId(organisationCreditBureauId);

        return this.toApiJsonSerializerReport.serialize(configurationData);
    }

    @GET
    @Path("/loanProduct")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String fetchLoanProducts(@Context final UriInfo uriInfo) {
        this.context.authenticatedUser().validateHasReadPermission(this.resourceNameForPermissions);

        final Collection<CreditBureauLoanProductMappingData> creditBureauLoanProductMapping = this.readPlatformServiceCreditBureauLoanProduct
                .fetchLoanProducts();

        final ApiRequestJsonSerializationSettings settings = this.apiRequestParameterHelper.process(uriInfo.getQueryParameters());
        return this.toApiJsonSerializerCreditBureauLoanProduct.serialize(settings, creditBureauLoanProductMapping,
                this.responseDataParameters);
    }

    @GET
    @Path("/loanProduct/{loanProductId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String fetchMappingByLoanProductId(@Context final UriInfo uriInfo, @PathParam("loanProductId") final Long loanProductId) {
        this.context.authenticatedUser().validateHasReadPermission(this.resourceNameForPermissions);

        final CreditBureauLoanProductMappingData creditBureauLoanProductMapping = this.readPlatformServiceCreditBureauLoanProduct
                .readMappingByLoanId(loanProductId);

        final ApiRequestJsonSerializationSettings settings = this.apiRequestParameterHelper.process(uriInfo.getQueryParameters());
        return this.toApiJsonSerializerCreditBureauLoanProduct.serialize(settings, creditBureauLoanProductMapping,
                this.responseDataParameters);
    }

    @PUT
    @Path("/organisationCreditBureau")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String updateCreditBureau(final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().updateCreditBureau().withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @PUT
    @Path("/mappings")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String updateCreditBureauLoanProductMapping(final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().updateCreditBureauLoanProductMapping()
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("/organisationCreditBureau/{organisationCreditBureauId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String addOrganisationCreditBureau(@PathParam("organisationCreditBureauId") final Long organisationCreditBureauId,
            final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().addOrganisationCreditBureau(organisationCreditBureauId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("/mappings/{organisationCreditBureauId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String createCreditBureauLoanProductMapping(@PathParam("organisationCreditBureauId") final Long organisationCreditBureauId,
            final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().createCreditBureauLoanProductMapping(organisationCreditBureauId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("/configuration/{creditBureauId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String createCreditBureauConfiguration(@PathParam("creditBureauId") final Long creditBureauId,
            final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().addCreditBureauConfiguration(creditBureauId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @PUT
    @Path("/configuration/{configurationId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String updateCreditBureauConfiguration(@PathParam("configurationId") final Long configurationId,
            final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().updateCreditBureauConfiguration(configurationId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("/verifyLoanOnTransUnionRwanda/{loanId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String verifyLoanOnTransUnionRwanda(@PathParam("loanId") final Long loanId, final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().verifyLoanOnTransUnionRwanda(loanId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    /** Returns stored verification reports and attempt state for the authorized application. */
    @GET
    @Path("/savedCrbReports/{loanId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response savedCrbReports(@PathParam("loanId") final Long loanId) {
        try {
            final Loan loan = authorizeReportLoan(loanId);
            final boolean rwanda = "RWF".equals(loan.getCurrencyCode());
            final boolean kenya = "KES".equals(loan.getCurrencyCode());
            final SavedCrbReports saved;
            if (loan.getClientId() == null || (!rwanda && !kenya)) {
                saved = new SavedCrbReports(null, null, List.of());
            } else {
                final var attempts = verificationAttempts.latest(loanId, loan.getClientId(), loan.getOfficeId(), rwanda);
                final var transUnion = rwanda ? loadTransUnionReport(loan) : null;
                final var metropol = kenya ? loadMetropolReport(Math.toIntExact(loanId), false) : null;
                saved = new SavedCrbReports(transUnion, metropol, attempts);
            }
            return Response.ok(this.toApiJsonSerializerCreditBureauLoanProduct.serialize(saved))
                    .header("Cache-Control", "no-store").build();
        } catch (DataAccessException e) {
            final String reference = UUID.randomUUID().toString();
            LOG.warn("Could not load saved CRB reports for loan {} (reference {}, {})", loanId, reference,
                    e.getClass().getSimpleName());
            throw new PlatformServiceUnavailableException("error.msg.crb.saved.reports.unavailable",
                    "Saved CRB reports could not be loaded. Reference: " + reference);
        }
    }

    @GET
    @Path("/crbReportTransUnion/{loanId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String fetchCrbReportForTransUnion(@PathParam("loanId") final Integer loanId) {
        final Loan loan = authorizeReportLoan(loanId.longValue());
        return this.toApiJsonSerializerCreditBureauLoanProduct.serialize(
                "RWF".equals(loan.getCurrencyCode()) && loan.getClientId() != null ? loadTransUnionReport(loan) : null);
    }

    private Loan authorizeReportLoan(long loanId) {
        final var user = this.context.authenticatedUser();
        user.validateHasReadPermission(this.resourceNameForPermissions);
        user.validateHasReadPermission("LOAN");
        this.loanReadPlatformService.retrieveOne(loanId);
        return this.loanRepository.findOneWithNotFoundDetection(loanId);
    }

    private TransUnionRwandaCrbReportData loadTransUnionReport(Loan loan) {
        final var report = this.transUnionCrbClientVerificationReadPlatformService.fetchSavedReport(loan.getId(), loan.getClientId(),
                loan.getOfficeId());
        if (report != null) {
            report.setTransUnionRwandaCrbSummaryReportData(this.transUnionCrbClientVerificationReadPlatformService
                    .fetchCrbReportSummaryTransUnion(report.getId()));
            report.setAccountReportDataList(this.transUnionCrbClientVerificationReadPlatformService
                    .fetchCrbReportAccountTransUnion(report.getId()));
        }
        return report;
    }

    private record SavedCrbReports(TransUnionRwandaCrbReportData transUnion, CrbKenyaMetropolRequestData metropol,
            List<CrbVerificationAttempts.AttemptStatus> attempts) {}

    @POST
    @Path("/verifyLoanOnMetropolKenya/{loanId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String verifyLoanOnMetropolKenya(@PathParam("loanId") final Long loanId, final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().verifyLoanOnMetropolKenya(loanId).withJson(apiRequestBodyAsJson)
                .build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @GET
    @Path("/crbMetropolIdentityVerification/{loanId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String crbMetropolIdentityVerification(@PathParam("loanId") final Integer loanId) {
        final Loan loan = authorizeReportLoan(loanId.longValue());
        final var report = "KES".equals(loan.getCurrencyCode()) && loan.getClientId() != null
                ? loadMetropolReport(loanId, true) : new CrbKenyaMetropolRequestData();
        return this.toApiJsonSerializerCreditBureauLoanProduct.serialize(report);
    }

    private CrbKenyaMetropolRequestData loadMetropolReport(int loanId, boolean legacy) {
        final var identity = this.metropolCrbReadPlatformService.fetchIdentityVerificationDetails(loanId);
        final var enhanced = this.metropolCrbReadPlatformService.fetchCreditInfoEnhancedDetails(loanId);
        if (enhanced != null) {
            enhanced.setAccountInfoDataList(this.metropolCrbReadPlatformService.fetchAccountInfoDetails(enhanced.getId()));
            identity.setMetropolCrbCreditInfoEnchancedData(enhanced);
        }
        return legacy || identity.getId() != null || enhanced != null ? identity : null;
    }

    @POST
    @Path("/verifyLoanCreditInfoEnhancedOnMetropolKenya/{loanId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String verifyLoanCreditInfoEnhancedOnMetropolKenya(@PathParam("loanId") final Long loanId, final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().verifyLoanCreditInfoEnhancedOnMetropolKenya(loanId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }

    @POST
    @Path("/verifyLoanReportJsonOnMetropolKenya/{loanId}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    public String verifyLoanReportJsonOnMetropolKenya(@PathParam("loanId") final Long loanId, final String apiRequestBodyAsJson) {

        final CommandWrapper commandRequest = new CommandWrapperBuilder().verifyLoanReportJsonOnMetropolKenya(loanId)
                .withJson(apiRequestBodyAsJson).build();

        final CommandProcessingResult result = this.commandsSourceWritePlatformService.logCommandSource(commandRequest);

        return this.toApiJsonSerializer.serialize(result);
    }
}
