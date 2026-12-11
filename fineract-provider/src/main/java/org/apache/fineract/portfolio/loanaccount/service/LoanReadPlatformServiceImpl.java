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

import static org.apache.fineract.portfolio.loanaccount.service.DisbursementRequestServiceImpl.getDisbursementChargeAmount;
import static org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations.interestType;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.fineract.accounting.closure.domain.GLClosure;
import org.apache.fineract.accounting.closure.domain.GLClosureRepository;
import org.apache.fineract.accounting.common.AccountingRuleType;
import org.apache.fineract.infrastructure.codes.data.CodeValueData;
import org.apache.fineract.infrastructure.codes.service.CodeValueReadPlatformService;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.filters.FilterConstraint;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.infrastructure.core.service.PaginationHelper;
import org.apache.fineract.infrastructure.core.service.SearchParameters;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.infrastructure.dataqueries.service.ReadWriteNonCoreDataService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.infrastructure.security.utils.ColumnValidator;
import org.apache.fineract.infrastructure.security.utils.SQLInjectionValidator;
import org.apache.fineract.organisation.monetary.data.CurrencyData;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.monetary.service.CurrencyReadPlatformService;
import org.apache.fineract.organisation.office.domain.OfficeAccessPredicate;
import org.apache.fineract.organisation.office.domain.OfficeAccessScope;
import org.apache.fineract.organisation.staff.data.StaffData;
import org.apache.fineract.organisation.staff.service.StaffReadPlatformService;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.data.AccountTransferData;
import org.apache.fineract.portfolio.account.data.PortfolioAccountDTO;
import org.apache.fineract.portfolio.account.data.PortfolioAccountData;
import org.apache.fineract.portfolio.account.service.PortfolioAccountReadPlatformService;
import org.apache.fineract.portfolio.accountdetails.data.LoanAccountSummaryData;
import org.apache.fineract.portfolio.accountdetails.domain.AccountType;
import org.apache.fineract.portfolio.accountdetails.service.AccountDetailsReadPlatformService;
import org.apache.fineract.portfolio.accountdetails.service.AccountEnumerations;
import org.apache.fineract.portfolio.calendar.data.CalendarData;
import org.apache.fineract.portfolio.calendar.domain.CalendarEntityType;
import org.apache.fineract.portfolio.calendar.service.CalendarReadPlatformService;
import org.apache.fineract.portfolio.charge.data.ChargeData;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.charge.service.ChargeReadPlatformService;
import org.apache.fineract.portfolio.client.data.ClientData;
import org.apache.fineract.portfolio.client.domain.ClientEnumerations;
import org.apache.fineract.portfolio.client.service.ClientReadPlatformService;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.common.service.CommonEnumerations;
import org.apache.fineract.portfolio.floatingrates.data.InterestRatePeriodData;
import org.apache.fineract.portfolio.floatingrates.service.FloatingRatesReadPlatformService;
import org.apache.fineract.portfolio.fund.data.FundData;
import org.apache.fineract.portfolio.fund.service.FundReadPlatformService;
import org.apache.fineract.portfolio.group.data.GroupGeneralData;
import org.apache.fineract.portfolio.group.data.GroupRoleData;
import org.apache.fineract.portfolio.group.service.GroupReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.data.CollectionData;
import org.apache.fineract.portfolio.loanaccount.data.DisbursementData;
import org.apache.fineract.portfolio.loanaccount.data.EntityDisbursementDefaultsResult;
import org.apache.fineract.portfolio.loanaccount.data.LoanAccountData;
import org.apache.fineract.portfolio.loanaccount.data.LoanApplicationTimelineData;
import org.apache.fineract.portfolio.loanaccount.data.LoanApprovalData;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowData;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowProjectionData;
import org.apache.fineract.portfolio.loanaccount.data.LoanCashFlowReport;
import org.apache.fineract.portfolio.loanaccount.data.LoanDecisionData;
import org.apache.fineract.portfolio.loanaccount.data.LoanDecisionLevelData;
import org.apache.fineract.portfolio.loanaccount.data.LoanDueDiligenceData;
import org.apache.fineract.portfolio.loanaccount.data.LoanFinancialRatioData;
import org.apache.fineract.portfolio.loanaccount.data.LoanInterestRecalculationData;
import org.apache.fineract.portfolio.loanaccount.data.LoanNetCashFlowData;
import org.apache.fineract.portfolio.loanaccount.data.LoanRepaymentScheduleInstallmentData;
import org.apache.fineract.portfolio.loanaccount.data.LoanRepaymentTemplateData;
import org.apache.fineract.portfolio.loanaccount.data.LoanScheduleAccrualData;
import org.apache.fineract.portfolio.loanaccount.data.LoanStatusEnumData;
import org.apache.fineract.portfolio.loanaccount.data.LoanSummaryData;
import org.apache.fineract.portfolio.loanaccount.data.LoanTermVariationsData;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionData;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionEnumData;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionNotPostedToOdooInstanceData;
import org.apache.fineract.portfolio.loanaccount.data.PaidInAdvanceData;
import org.apache.fineract.portfolio.loanaccount.data.RepaymentScheduleRelatedLoanData;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrix;
import org.apache.fineract.portfolio.loanaccount.domain.LoanApprovalMatrixRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecision;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionLevelRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDecisionState;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDueDiligenceInfo;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDueDiligenceInfoRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleTransactionProcessorFactory;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanSubStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTermVariationType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidLoanTransactionTypeException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanTransactionNotFoundException;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanOverdueReminderData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanRepaymentConfirmationData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanRepaymentReminderData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanRepaymentScheduleData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanScheduleData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanSchedulePeriodData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.OverdueLoanScheduleData;
import org.apache.fineract.portfolio.loanproduct.data.LoanProductData;
import org.apache.fineract.portfolio.loanproduct.data.TransactionProcessingStrategyData;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.service.DisbursementProviderReadPlatformService;
import org.apache.fineract.portfolio.loanproduct.service.LoanDropdownReadPlatformService;
import org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations;
import org.apache.fineract.portfolio.loanproduct.service.LoanProductReadPlatformService;
import org.apache.fineract.portfolio.paymentdetail.data.PaymentDetailData;
import org.apache.fineract.portfolio.paymenttype.data.PaymentTypeData;
import org.apache.fineract.portfolio.paymenttype.service.PaymentTypeReadPlatformService;
import org.apache.fineract.portfolio.savings.exception.SavingsAccountSearchParameterNotProvidedException;
import org.apache.fineract.portfolio.savings.request.FilterSelection;
import org.apache.fineract.portfolio.search.service.SearchReadPlatformService;
import org.apache.fineract.useradministration.data.AppUserData;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.service.AppUserReadPlatformService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

@Service
@Transactional(readOnly = true)
public class LoanReadPlatformServiceImpl implements LoanReadPlatformService {

    private final JdbcTemplate jdbcTemplate;
    private final PlatformSecurityContext context;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository;
    private final LoanProductReadPlatformService loanProductReadPlatformService;
    private final ClientReadPlatformService clientReadPlatformService;
    private final GroupReadPlatformService groupReadPlatformService;
    private final LoanDropdownReadPlatformService loanDropdownReadPlatformService;
    private final FundReadPlatformService fundReadPlatformService;
    private final ChargeReadPlatformService chargeReadPlatformService;
    private final CodeValueReadPlatformService codeValueReadPlatformService;
    private final CalendarReadPlatformService calendarReadPlatformService;
    private final StaffReadPlatformService staffReadPlatformService;
    private final PaginationHelper paginationHelper;
    private final LoanMapper loanMapper;
    private final LoanGridMapper loanGridMapper;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final PaymentTypeReadPlatformService paymentTypeReadPlatformService;
    private final ReadWriteNonCoreDataService readWriteNonCoreDataService;
    private final LoanRepaymentScheduleTransactionProcessorFactory loanRepaymentScheduleTransactionProcessorFactory;
    private final FloatingRatesReadPlatformService floatingRatesReadPlatformService;
    private final LoanUtilService loanUtilService;
    private final ConfigurationDomainService configurationDomainService;
    private final AccountDetailsReadPlatformService accountDetailsReadPlatformService;
    private final ColumnValidator columnValidator;
    private final DatabaseSpecificSQLGenerator sqlGenerator;
    private final GLClosureRepository glClosureRepository;
    private final PortfolioAccountReadPlatformService portfolioAccountReadPlatformService;
    private final SearchReadPlatformService searchReadPlatformService;
    private final ConfigurationReadPlatformService configurationReadPlatformService;
    private final LoanDueDiligenceInfoRepository loanDueDiligenceInfoRepository;
    private final CurrencyReadPlatformService currencyReadPlatformService;
    private final LoanTransactionRepository loanTransactionRepository;
    private final AppUserReadPlatformService appUserReadPlatformService;
    private final DynamicIcReviewLevelHelper dynamicIcReviewLevelHelper;
    private final LoanDecisionStateUtilService loanDecisionStateUtilService;
    private final LoanApprovalMatrixRepository loanApprovalMatrixRepository;
    private final LoanDecisionRepository loanDecisionRepository;
    private final LoanDecisionLevelRepository loanDecisionLevelRepository;
    private final IcReviewPreviousAmountResolver icReviewPreviousAmountResolver;
    private final EntityDisbursementDefaultsService entityDisbursementDefaultsService;
    private final DisbursementProviderReadPlatformService disbursementProviderReadPlatformService;

    @Autowired
    public LoanReadPlatformServiceImpl(final PlatformSecurityContext context,
            final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository,
            final LoanProductReadPlatformService loanProductReadPlatformService, final ClientReadPlatformService clientReadPlatformService,
            final GroupReadPlatformService groupReadPlatformService, final LoanDropdownReadPlatformService loanDropdownReadPlatformService,
            final FundReadPlatformService fundReadPlatformService, final ChargeReadPlatformService chargeReadPlatformService,
            final CodeValueReadPlatformService codeValueReadPlatformService, final JdbcTemplate jdbcTemplate,
            final NamedParameterJdbcTemplate namedParameterJdbcTemplate, final CalendarReadPlatformService calendarReadPlatformService,
            final StaffReadPlatformService staffReadPlatformService, final PaymentTypeReadPlatformService paymentTypeReadPlatformService,
            final ReadWriteNonCoreDataService readWriteNonCoreDataService,
            final LoanRepaymentScheduleTransactionProcessorFactory loanRepaymentScheduleTransactionProcessorFactory,
            final FloatingRatesReadPlatformService floatingRatesReadPlatformService, final LoanUtilService loanUtilService,
            final ConfigurationDomainService configurationDomainService,
            final PortfolioAccountReadPlatformService portfolioAccountReadPlatformService,
            final AccountDetailsReadPlatformService accountDetailsReadPlatformService, final LoanRepositoryWrapper loanRepositoryWrapper,
            final ColumnValidator columnValidator, DatabaseSpecificSQLGenerator sqlGenerator, final GLClosureRepository glClosureRepository,
            PaginationHelper paginationHelper, SearchReadPlatformService searchReadPlatformService,
            final LoanDueDiligenceInfoRepository loanDueDiligenceInfoRepository,
            final ConfigurationReadPlatformService configurationReadPlatformService,
            final CurrencyReadPlatformService currencyReadPlatformService, final LoanTransactionRepository loanTransactionRepository,
            AppUserReadPlatformService appUserReadPlatformService, final DynamicIcReviewLevelHelper dynamicIcReviewLevelHelper,
            @Lazy final LoanDecisionStateUtilService loanDecisionStateUtilService,
            final LoanApprovalMatrixRepository loanApprovalMatrixRepository, final LoanDecisionRepository loanDecisionRepository,
            final LoanDecisionLevelRepository loanDecisionLevelRepository,
            final EntityDisbursementDefaultsService entityDisbursementDefaultsService,
            final DisbursementProviderReadPlatformService disbursementProviderReadPlatformService) {
        this.context = context;
        this.loanRepositoryWrapper = loanRepositoryWrapper;
        this.applicationCurrencyRepository = applicationCurrencyRepository;
        this.loanProductReadPlatformService = loanProductReadPlatformService;
        this.clientReadPlatformService = clientReadPlatformService;
        this.groupReadPlatformService = groupReadPlatformService;
        this.loanDropdownReadPlatformService = loanDropdownReadPlatformService;
        this.fundReadPlatformService = fundReadPlatformService;
        this.chargeReadPlatformService = chargeReadPlatformService;
        this.codeValueReadPlatformService = codeValueReadPlatformService;
        this.calendarReadPlatformService = calendarReadPlatformService;
        this.staffReadPlatformService = staffReadPlatformService;
        this.jdbcTemplate = jdbcTemplate;
        this.namedParameterJdbcTemplate = namedParameterJdbcTemplate;
        this.paymentTypeReadPlatformService = paymentTypeReadPlatformService;
        this.readWriteNonCoreDataService = readWriteNonCoreDataService;
        this.loanRepaymentScheduleTransactionProcessorFactory = loanRepaymentScheduleTransactionProcessorFactory;
        this.floatingRatesReadPlatformService = floatingRatesReadPlatformService;
        this.loanUtilService = loanUtilService;
        this.configurationDomainService = configurationDomainService;
        this.accountDetailsReadPlatformService = accountDetailsReadPlatformService;
        this.columnValidator = columnValidator;
        this.loanMapper = new LoanMapper(sqlGenerator);
        this.loanGridMapper = new LoanGridMapper();
        this.sqlGenerator = sqlGenerator;
        this.glClosureRepository = glClosureRepository;
        this.paginationHelper = paginationHelper;
        this.portfolioAccountReadPlatformService = portfolioAccountReadPlatformService;
        this.searchReadPlatformService = searchReadPlatformService;
        this.loanDueDiligenceInfoRepository = loanDueDiligenceInfoRepository;
        this.configurationReadPlatformService = configurationReadPlatformService;
        this.currencyReadPlatformService = currencyReadPlatformService;
        this.loanTransactionRepository = loanTransactionRepository;
        this.appUserReadPlatformService = appUserReadPlatformService;
        this.dynamicIcReviewLevelHelper = dynamicIcReviewLevelHelper;
        this.loanDecisionStateUtilService = loanDecisionStateUtilService;
        this.loanApprovalMatrixRepository = loanApprovalMatrixRepository;
        this.loanDecisionRepository = loanDecisionRepository;
        this.loanDecisionLevelRepository = loanDecisionLevelRepository;
        this.icReviewPreviousAmountResolver = new IcReviewPreviousAmountResolver(loanDecisionLevelRepository);
        this.entityDisbursementDefaultsService = entityDisbursementDefaultsService;
        this.disbursementProviderReadPlatformService = disbursementProviderReadPlatformService;
    }

    @Override
    public LoanAccountData retrieveOne(final Long loanId) {

        try {
            final OfficeAccessPredicate officeAccess = this.context.officeAccessScope().predicate("o.hierarchy",
                    "transferToOffice.hierarchy");

            final LoanMapper rm = new LoanMapper(sqlGenerator);

            final StringBuilder sqlBuilder = new StringBuilder();
            sqlBuilder.append("select ");
            sqlBuilder.append(rm.loanSchema());
            sqlBuilder.append(" join m_office o on (o.id = c.office_id or o.id = g.office_id) ");
            sqlBuilder.append(" left join m_office transferToOffice on transferToOffice.id = c.transfer_to_office_id ");
            sqlBuilder.append(" where l.id=? and ").append(officeAccess.getSql());

            final LoanAccountData loanAccountData = this.jdbcTemplate.queryForObject(sqlBuilder.toString(), rm,
                    officeAccess.argumentsPrecededBy(loanId));
            return enrichThirdPartyDisbursementFlag(loanAccountData);
        } catch (final EmptyResultDataAccessException e) {
            throw new LoanNotFoundException(loanId, e);
        }
    }

    private LoanAccountData enrichThirdPartyDisbursementFlag(final LoanAccountData loanAccountData) {
        // Flag + provider code are already selected in loanSchema()/mapRow; only load dropdown options when needed.
        if (loanAccountData != null && Boolean.TRUE.equals(loanAccountData.getEnableThirdPartyDisbursement())) {
            loanAccountData.setThirdPartyDisbursementProviderOptions(
                    this.disbursementProviderReadPlatformService.retrieveActiveProviderCodes());
        }
        return loanAccountData;
    }

    @Override
    public LoanAccountData retrieveLoanByLoanAccount(String loanAccountNumber) {

        // final AppUser currentUser = this.context.authenticatedUser();
        this.context.authenticatedUser();
        final LoanMapper rm = new LoanMapper(sqlGenerator);

        final String sql = "select " + rm.loanSchema() + " where l.account_no=?";

        return this.jdbcTemplate.queryForObject(sql, rm, loanAccountNumber); // NOSONAR

    }

    @Override
    public List<LoanAccountData> retrieveGLIMChildLoansByGLIMParentAccount(String parentloanAccountNumber) {
        this.context.authenticatedUser();
        final LoanMapper rm = new LoanMapper(sqlGenerator);

        final String sql = "select " + rm.loanSchema()
                + " left join glim_parent_child_mapping as glim on glim.glim_child_account_id=l.account_no "
                + "where glim.glim_parent_account_id=?";

        return this.jdbcTemplate.query(sql, rm, parentloanAccountNumber); // NOSONAR

    }

    @Override
    public List<LoanAccountData> retrieveOverDueLoansForClient(Long clientId, Long savingsAccountId) {
        this.context.authenticatedUser();
        PaymentTypeReadPlatformService p;
        final LoanMapper rm = new LoanMapper(sqlGenerator);

        final String sql = "select " + rm.loanSchema()
                + " where l.client_id=? and l.total_outstanding_derived > 0 and paa.linked_savings_account_id=? and paa.is_active=true and paa.association_type_enum=1";

        return this.jdbcTemplate.query(sql, rm, clientId, savingsAccountId); // NOSONAR

    }

    @Override
    public LoanScheduleData retrieveRepaymentSchedule(final Long loanId,
            final RepaymentScheduleRelatedLoanData repaymentScheduleRelatedLoanData, Collection<DisbursementData> disbursementData,
            boolean isInterestRecalculationEnabled, BigDecimal totalPaidFeeCharges) {

        try {
            this.context.authenticatedUser();

            final DisbursementChargeAmounts disbursementChargeAmounts = retrieveDisbursementChargeAmounts(loanId);
            final LoanScheduleResultSetExtractor fullResultsetExtractor = new LoanScheduleResultSetExtractor(
                    repaymentScheduleRelatedLoanData, disbursementData, isInterestRecalculationEnabled, totalPaidFeeCharges,
                    disbursementChargeAmounts);
            final String sql = "select " + fullResultsetExtractor.schema() + " where ls.loan_id = ? order by ls.loan_id, ls.installment";

            return this.jdbcTemplate.query(sql, fullResultsetExtractor, loanId); // NOSONAR
        } catch (final EmptyResultDataAccessException e) {
            throw new LoanNotFoundException(loanId, e);
        }
    }

    private DisbursementChargeAmounts retrieveDisbursementChargeAmounts(final Long loanId) {
        final String sql = "select count(lc.id) as chargeCount, coalesce(sum(lc.amount), 0) as amount, "
                + "coalesce(sum(lc.amount_paid_derived), 0) as amountPaid, "
                + "coalesce(sum(lc.amount_waived_derived), 0) as amountWaived, "
                + "coalesce(sum(lc.amount_writtenoff_derived), 0) as amountWrittenOff, "
                + "coalesce(sum(lc.amount_outstanding_derived), 0) as amountOutstanding "
                + "from m_loan_charge lc where lc.loan_id = ? and lc.is_active = true and lc.is_penalty = false "
                + "and lc.charge_time_enum in (?, ?)";
        return this.jdbcTemplate.queryForObject(sql,
                (rs, rowNum) -> new DisbursementChargeAmounts(rs.getInt("chargeCount"), rs.getBigDecimal("amount"),
                        rs.getBigDecimal("amountPaid"), rs.getBigDecimal("amountWaived"), rs.getBigDecimal("amountWrittenOff"),
                        rs.getBigDecimal("amountOutstanding")),
                loanId, ChargeTimeType.DISBURSEMENT.getValue(), ChargeTimeType.TRANCHE_DISBURSEMENT.getValue());
    }

    @Override
    public Collection<LoanTransactionData> retrieveLoanTransactions(final Long loanId) {
        try {
            this.context.authenticatedUser();

            final LoanTransactionsMapper rm = new LoanTransactionsMapper(sqlGenerator);

            // retrieve all loan transactions that are not invalid and have not
            // been 'contra'ed by another transaction
            // repayments at time of disbursement (e.g. charges)

            /***
             * TODO Vishwas: Remove references to "Contra" from the codebase
             ***/
            final String transactionDisplayOrder = " case tr.transaction_type_enum " + " when "
                    + LoanTransactionType.DISBURSEMENT.getValue() + " then 0 " + " when " + LoanTransactionType.INCOME_POSTING.getValue()
                    + " then 1 " + " when " + LoanTransactionType.REPAYMENT_AT_DISBURSEMENT.getValue() + " then 2 " + " when "
                    + LoanTransactionType.DISBURSEMENT_CHARGE_ADJUSTMENT.getValue() + " then 3 " + " else 4 end ";
            final String sql = "select " + rm.loanPaymentsSchema()
                    + " where tr.loan_id = ? and tr.transaction_type_enum not in (0, 3) order by tr.transaction_date ASC, "
                    + transactionDisplayOrder + ", tr.created_on_utc ASC, tr.id ";
            return this.jdbcTemplate.query(sql, rm, loanId); // NOSONAR
        } catch (final EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Override
    public Page<LoanAccountData> retrieveAll(final SearchParameters searchParameters) {
        return retrieveLoanAccountPage(searchParameters, false);
    }

    @Override
    public Page<LoanAccountData> retrieveAllActive(final SearchParameters searchParameters) {
        return retrieveLoanAccountPage(searchParameters, true);
    }

    @Override
    public List<LoanRepaymentTemplateData> retrieveActiveLoansForRepaymentTemplate(final String officeHierarchy) {
        this.context.authenticatedUser();
        final String officeHierarchySearch = officeHierarchy + "%";
        final String statusValue = LoanEnumerations.status(LoanStatus.ACTIVE).value();
        final String fromWhere = " from m_loan l " + " join m_product_loan lp on lp.id = l.product_id "
                + " left join m_client c on c.id = l.client_id " + " left join m_group g on g.id = l.group_id "
                + " left join m_office co on co.id = c.office_id " + " left join m_office go on go.id = g.office_id "
                + " where l.loan_status_id = ? "
                + " and (c.office_id in (select o.id from m_office o where o.hierarchy like ?) "
                + " or g.office_id in (select o.id from m_office o where o.hierarchy like ?) "
                + " or c.transfer_to_office_id in (select o.id from m_office o where o.hierarchy like ?)) ";
        final Object[] criteria = { LoanStatus.ACTIVE.getValue(), officeHierarchySearch, officeHierarchySearch, officeHierarchySearch };
        final String mfiCodeSql = "(select dd.mfi_code from m_loan_disbursement_detail dd where dd.loan_id = l.id "
                + " and dd.mfi_code is not null and trim(dd.mfi_code) <> '' order by dd.disbursedon_date desc, dd.id desc "
                + this.sqlGenerator.limit(1) + ")";
        final String sql = "select l.account_no as accountNo, c.id as clientId, c.display_name as clientName, "
                + " c.external_id as clientExternalId, lp.name as productName, l.principal_amount as principal, "
                + " l.total_outstanding_derived as totalOutstanding, l.disbursedon_date as disbursementDate, "
                + " coalesce(co.name, go.name) as officeName, " + mfiCodeSql + " as mfiCode " + fromWhere
                + " order by l.account_no, l.id ";
        return this.jdbcTemplate.query(sql, (rs, rowNum) -> new LoanRepaymentTemplateData(rs.getString("accountNo"), statusValue,
                JdbcSupport.getLong(rs, "clientId"), rs.getString("clientName"), rs.getString("clientExternalId"),
                rs.getString("productName"), rs.getBigDecimal("principal"), rs.getBigDecimal("totalOutstanding"),
                JdbcSupport.getLocalDate(rs, "disbursementDate"), rs.getString("officeName"), rs.getString("mfiCode")), criteria);
    }

    /**
     * Id-first loan list pagination. Counting/sorting against the full loanListSchema (dozens of joins + correlated
     * late-fee subqueries) with SQL_CALC_FOUND_ROWS was timing out on large tenants even for limit=10.
     * <p>
     * Office hierarchy is scoped with {@code office_id IN (SELECT … hierarchy LIKE ?)} rather than
     * {@code JOIN m_office ON (client OR group)} — the OR join prevented index use and dominated latency (~3s+ for 10
     * rows on ~45k loans). Page IDs and COUNT(*) separately, then hydrate only the page with a slim grid projection.
     */
    private Page<LoanAccountData> retrieveLoanAccountPage(final SearchParameters searchParameters, final boolean activeOnly) {

        final AppUser currentUser = this.context.authenticatedUser();
        final boolean isExtendLoanLifeCycleConfig = this.configurationReadPlatformService
                .retrieveGlobalConfiguration("Add-More-Stages-To-A-Loan-Life-Cycle").isEnabled();

        final OfficeAccessPredicate officeAccess = this.context.officeAccessScope().predicate("o.hierarchy");

        final StringBuilder fromWhere = new StringBuilder(320);
        fromWhere.append(" from m_loan l ");
        fromWhere.append(" left join m_client c on c.id = l.client_id ");
        fromWhere.append(" left join m_group g on g.id = l.group_id ");
        if (isExtendLoanLifeCycleConfig && !activeOnly) {
            fromWhere.append(" left join m_loan_decision ds on ds.loan_id = l.id ");
        }
        // Prefer IN-subquery office scoping (index-friendly) over JOIN … OR (full scan).
        final String officesInScope = "(select o.id from m_office o where " + officeAccess.getSql() + ")";
        fromWhere.append(" where (c.office_id in ").append(officesInScope);
        fromWhere.append(" or g.office_id in ").append(officesInScope);
        fromWhere.append(" or c.transfer_to_office_id in ").append(officesInScope).append(')');

        final List<Object> criteria = new ArrayList<>();
        criteria.addAll(officeAccess.getParameters());
        criteria.addAll(officeAccess.getParameters());
        criteria.addAll(officeAccess.getParameters());

        if (activeOnly) {
            fromWhere.append(" and l.loan_status_id = 300");
        } else if (isExtendLoanLifeCycleConfig) {
            fromWhere.append(" and (l.loan_decision_state = ")
                    .append(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue())
                    .append(" or l.loan_decision_state is null) ");
        }

        appendLoanListSearchCriteria(fromWhere, criteria, searchParameters);

        final String countSql = "select count(*)" + fromWhere;
        final Integer totalFilteredRecords = this.jdbcTemplate.queryForObject(countSql, Integer.class, criteria.toArray());
        final int total = totalFilteredRecords == null ? 0 : totalFilteredRecords;
        if (total == 0) {
            return new Page<>(Collections.emptyList(), 0);
        }

        final StringBuilder idSql = new StringBuilder(fromWhere.length() + 64);
        idSql.append("select l.id as id");
        idSql.append(fromWhere);
        appendLoanListOrderAndLimit(idSql, searchParameters);

        final List<Long> loanIds = this.jdbcTemplate.query(idSql.toString(), (rs, rowNum) -> rs.getLong("id"), criteria.toArray());
        if (loanIds == null || loanIds.isEmpty()) {
            return new Page<>(Collections.emptyList(), total);
        }

        final StringBuilder hydrateSql = new StringBuilder(512);
        hydrateSql.append("select ");
        hydrateSql.append(this.loanGridMapper.schema());
        hydrateSql.append(" where l.id in (");
        hydrateSql.append(String.join(",", Collections.nCopies(loanIds.size(), "?")));
        hydrateSql.append(")");

        final List<LoanAccountData> hydrated = this.jdbcTemplate.query(hydrateSql.toString(), this.loanGridMapper, loanIds.toArray());
        final Map<Long, LoanAccountData> byId = new HashMap<>(hydrated.size());
        for (final LoanAccountData item : hydrated) {
            byId.put(item.getId(), item);
        }
        final List<LoanAccountData> pageItems = new ArrayList<>(loanIds.size());
        for (final Long loanId : loanIds) {
            final LoanAccountData item = byId.get(loanId);
            if (item != null) {
                pageItems.add(item);
            }
        }
        return new Page<>(pageItems, total);
    }

    private void appendLoanListSearchCriteria(final StringBuilder sqlBuilder, final List<Object> criteria,
            final SearchParameters searchParameters) {
        if (searchParameters == null) {
            return;
        }

        String sqlQueryCriteria = searchParameters.getSqlSearch();
        if (StringUtils.isNotBlank(sqlQueryCriteria)) {
            SQLInjectionValidator.validateSQLInput(sqlQueryCriteria);
            sqlQueryCriteria = sqlQueryCriteria.replace("accountNo", "l.account_no");
            this.columnValidator.validateSqlInjection(sqlBuilder.toString(), sqlQueryCriteria);
            sqlBuilder.append(" and (").append(sqlQueryCriteria).append(")");
        }

        if (StringUtils.isNotBlank(searchParameters.getExternalId())) {
            sqlBuilder.append(" and l.external_id = ?");
            criteria.add(searchParameters.getExternalId());
        }
        if (searchParameters.getOfficeId() != null) {
            sqlBuilder.append(" and c.office_id = ?");
            criteria.add(searchParameters.getOfficeId());
        }
        if (StringUtils.isNotBlank(searchParameters.getAccountNo())) {
            sqlBuilder.append(" and l.account_no = ?");
            criteria.add(searchParameters.getAccountNo());
        }
    }

    private void appendLoanListOrderAndLimit(final StringBuilder sqlBuilder, final SearchParameters searchParameters) {
        if (searchParameters != null && searchParameters.isOrderByRequested()) {
            final String orderBy = qualifyLoanListOrderBy(searchParameters.getOrderBy());
            this.columnValidator.validateSqlInjection(sqlBuilder.toString(), orderBy);
            sqlBuilder.append(" order by ").append(orderBy);
            if (searchParameters.isSortOrderProvided()) {
                final String sortOrder = searchParameters.getSortOrder();
                this.columnValidator.validateSqlInjection(sqlBuilder.toString(), sortOrder);
                sqlBuilder.append(' ').append(sortOrder);
            }
        } else {
            sqlBuilder.append(" order by l.id");
        }

        if (searchParameters != null && searchParameters.isLimited()) {
            sqlBuilder.append(' ');
            if (searchParameters.isOffset()) {
                sqlBuilder.append(sqlGenerator.limit(searchParameters.getLimit(), searchParameters.getOffset()));
            } else {
                sqlBuilder.append(sqlGenerator.limit(searchParameters.getLimit()));
            }
        }
    }

    /** Map API orderBy aliases to qualified columns so MySQL can use indexes on the slim id query. */
    private static String qualifyLoanListOrderBy(final String orderBy) {
        if (StringUtils.isBlank(orderBy)) {
            return "l.id";
        }
        final String trimmed = orderBy.trim();
        return switch (trimmed) {
            case "id" -> "l.id";
            case "accountNo", "account_no" -> "l.account_no";
            case "externalId", "external_id" -> "l.external_id";
            case "submittedOnDate", "submittedon_date" -> "l.submittedon_date";
            case "clientName", "display_name" -> "c.display_name";
            default -> trimmed;
        };
    }

    @Override
    public LoanAccountData retrieveTemplateWithClientAndProductDetails(final Long clientId, final Long productId) {

        this.context.authenticatedUser();

        final ClientData clientAccount = this.clientReadPlatformService.retrieveOne(clientId);
        final LocalDate expectedDisbursementDate = DateUtils.getBusinessLocalDate();
        LoanAccountData loanTemplateDetails = LoanAccountData.clientDefaults(clientAccount.id(), clientAccount.accountNo(),
                clientAccount.displayName(), clientAccount.officeId(), expectedDisbursementDate);

        if (productId != null) {
            final LoanProductData selectedProduct = this.loanProductReadPlatformService.retrieveLoanProduct(productId);
            loanTemplateDetails = LoanAccountData.populateLoanProductDefaults(loanTemplateDetails, selectedProduct);
        }

        return loanTemplateDetails;
    }

    @Override
    public LoanAccountData retrieveTemplateWithGroupAndProductDetails(final Long groupId, final Long productId) {

        this.context.authenticatedUser();

        final GroupGeneralData groupAccount = this.groupReadPlatformService.retrieveOne(groupId);
        final LocalDate expectedDisbursementDate = DateUtils.getBusinessLocalDate();
        LoanAccountData loanDetails = LoanAccountData.groupDefaults(groupAccount, expectedDisbursementDate);

        if (productId != null) {
            final LoanProductData selectedProduct = this.loanProductReadPlatformService.retrieveLoanProduct(productId);
            loanDetails = LoanAccountData.populateLoanProductDefaults(loanDetails, selectedProduct);
        }

        return loanDetails;
    }

    @Override
    public LoanAccountData retrieveTemplateWithCompleteGroupAndProductDetails(final Long groupId, final Long productId) {

        this.context.authenticatedUser();

        GroupGeneralData groupAccount = this.groupReadPlatformService.retrieveOne(groupId);
        // get group associations
        final Collection<ClientData> membersOfGroup = this.clientReadPlatformService.retrieveClientMembersOfGroup(groupId);
        if (!CollectionUtils.isEmpty(membersOfGroup)) {
            final Collection<ClientData> activeClientMembers = null;
            final Collection<CalendarData> calendarsData = null;
            final CalendarData collectionMeetingCalendar = null;
            final Collection<GroupRoleData> groupRoles = null;
            groupAccount = GroupGeneralData.withAssocations(groupAccount, membersOfGroup, activeClientMembers, groupRoles, calendarsData,
                    collectionMeetingCalendar);
        }

        final LocalDate expectedDisbursementDate = DateUtils.getBusinessLocalDate();
        LoanAccountData loanDetails = LoanAccountData.groupDefaults(groupAccount, expectedDisbursementDate);

        if (productId != null) {
            final LoanProductData selectedProduct = this.loanProductReadPlatformService.retrieveLoanProduct(productId);
            loanDetails = LoanAccountData.populateLoanProductDefaults(loanDetails, selectedProduct);
        }

        return loanDetails;
    }

    @Override
    public LoanTransactionData retrieveLoanTransactionTemplate(final Long loanId) {

        this.context.authenticatedUser();

        // CGLT-652 / FINERACT-2421: do not require an incomplete schedule row. Overpaid or
        // fully-settled schedules previously returned 0 rows from queryForObject → 500 ISE,
        // so the repayment UI never received paymentTypeOptions.
        final RepaymentTransactionTemplateMapper mapper = new RepaymentTransactionTemplateMapper(sqlGenerator);
        final LoanTransactionData loanTransactionData;
        try {
            loanTransactionData = this.jdbcTemplate.queryForObject("select " + mapper.schema(), mapper, // NOSONAR
                    LoanTransactionType.REPAYMENT.getValue(), LoanTransactionType.REPAYMENT_AT_DISBURSEMENT.getValue(), loanId);
        } catch (final EmptyResultDataAccessException e) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.repayment.template.not.available",
                    "Unable to build a repayment template for loan {0}. The loan has no repayment schedule.", loanId);
        }
        final Collection<PaymentTypeData> paymentOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        return LoanTransactionData.templateOnTop(loanTransactionData, paymentOptions);
    }

    @Override
    public Map<Long, BigDecimal> retrieveLoanNextRepaymentAmounts(final Collection<Long> loanIds) {
        if (loanIds == null || loanIds.isEmpty()) {
            return new HashMap<>();
        }
        this.context.authenticatedUser();

        final String sql = "SELECT ranked.loanId AS loanId,"
                + " (ranked.principalDue + ranked.interestDue + ranked.feeDue + ranked.penaltyDue) AS amount" + " FROM ("
                + " SELECT l.id AS loanId," + " coalesce(ls.principal_amount, 0) - coalesce(ls.principal_writtenoff_derived, 0)"
                + " - coalesce(ls.principal_completed_derived, 0) AS principalDue,"
                + " coalesce(ls.interest_amount, 0) - coalesce(ls.interest_completed_derived, 0)"
                + " - coalesce(ls.interest_waived_derived, 0) - coalesce(ls.interest_writtenoff_derived, 0)"
                + " - coalesce(ls.interest_cancelled_derived, 0) AS interestDue,"
                + " coalesce(ls.fee_charges_amount, 0) - coalesce(ls.fee_charges_completed_derived, 0)"
                + " - coalesce(ls.fee_charges_writtenoff_derived, 0) - coalesce(ls.fee_charges_waived_derived, 0) AS feeDue,"
                + " coalesce(ls.penalty_charges_amount, 0) - coalesce(ls.penalty_charges_completed_derived, 0)"
                + " - coalesce(ls.penalty_charges_writtenoff_derived, 0)"
                + " - coalesce(ls.penalty_charges_waived_derived, 0) AS penaltyDue,"
                + " ROW_NUMBER() OVER (PARTITION BY l.id ORDER BY ls.completed_derived ASC, ls.duedate ASC, ls.installment ASC) AS rn"
                + " FROM m_loan l" + " JOIN m_loan_repayment_schedule ls ON ls.loan_id = l.id"
                + " WHERE l.id IN (:loanIds)" + " ) ranked WHERE ranked.rn = 1";

        final Map<String, Object> params = new HashMap<>();
        params.put("loanIds", loanIds);

        final Map<Long, BigDecimal> amounts = new HashMap<>();
        this.namedParameterJdbcTemplate.query(sql, params, rs -> {
            amounts.put(rs.getLong("loanId"), rs.getBigDecimal("amount"));
        });
        return amounts;
    }

    @Override
    public LoanTransactionData retrieveLoanPrePaymentTemplate(final LoanTransactionType repaymentTransactionType, final Long loanId,
            LocalDate onDate) {

        this.context.authenticatedUser();
        this.loanUtilService.validateRepaymentTransactionType(repaymentTransactionType, repaymentTransactionType.isPayOff());

        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        loan.setHelpers(null, null, loanRepaymentScheduleTransactionProcessorFactory);

        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);

        final CurrencyData currencyData = applicationCurrency.toData();

        final LocalDate earliestUnpaidInstallmentDate = DateUtils.getBusinessLocalDate();
        final LocalDateTime createdDate = DateUtils.getLocalDateTimeOfSystem();
        final LocalDate recalculateFrom = null;
        final ScheduleGeneratorDTO scheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
        final LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment = loan.fetchPrepaymentDetail(scheduleGeneratorDTO, onDate);
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(repaymentTransactionType);
        final Collection<PaymentTypeData> paymentOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        final BigDecimal outstandingLoanBalance = loanRepaymentScheduleInstallment.getPrincipalOutstanding(currency).getAmount();
        final BigDecimal unrecognizedIncomePortion = null;
        BigDecimal adjustedChargeAmount = adjustPrepayInstallmentCharge(loan, onDate);
        return new LoanTransactionData(null, null, null, transactionType, null, currencyData, earliestUnpaidInstallmentDate,
                loanRepaymentScheduleInstallment.getTotalOutstanding(currency).getAmount().subtract(adjustedChargeAmount),
                loan.getNetDisbursalAmount(), loanRepaymentScheduleInstallment.getPrincipalOutstanding(currency).getAmount(),
                loanRepaymentScheduleInstallment.getInterestOutstanding(currency).getAmount(),
                loanRepaymentScheduleInstallment.getFeeChargesOutstanding(currency).getAmount().subtract(adjustedChargeAmount),
                loanRepaymentScheduleInstallment.getPenaltyChargesOutstanding(currency).getAmount(), null, unrecognizedIncomePortion,
                paymentOptions, null, null, null, outstandingLoanBalance, false, createdDate);
    }

    private BigDecimal adjustPrepayInstallmentCharge(Loan loan, final LocalDate onDate) {
        BigDecimal chargeAmount = BigDecimal.ZERO;
        /*
         * for(LoanCharge loanCharge: loan.charges()){ if(loanCharge.isInstalmentFee() &&
         * loanCharge.getCharge().getChargeCalculation()==ChargeCalculationType. FLAT.getValue()){ for
         * (LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
         * if(onDate.isBefore(installment.getDueDate())){ LoanInstallmentCharge loanInstallmentCharge =
         * loanCharge.getInstallmentLoanCharge(installment.getInstallmentNumber( )); if(loanInstallmentCharge != null){
         * chargeAmount = chargeAmount.add(loanInstallmentCharge.getAmountOutstanding()); }
         *
         * break; } } } }
         */
        return chargeAmount;
    }

    @Override
    public LoanTransactionData retrieveWaiveInterestDetails(final Long loanId) {

        AppUser currentUser = this.context.authenticatedUser();

        // TODO - KW -OPTIMIZE - write simple sql query to fetch back overdue
        // interest that can be waived along with the date of repayment period
        // interest is overdue.
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);
        final CurrencyData currencyData = applicationCurrency.toData();

        final LoanTransaction waiveOfInterest = loan.deriveDefaultInterestWaiverTransaction();

        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.WAIVE_INTEREST);

        final BigDecimal amount = waiveOfInterest.getAmount(currency).getAmount();

        final BigDecimal outstandingLoanBalance = null;
        final BigDecimal unrecognizedIncomePortion = null;
        return new LoanTransactionData(null, null, null, transactionType, null, currencyData, waiveOfInterest.getTransactionDate(), amount,
                loan.getNetDisbursalAmount(), null, null, null, null, null, null, null, null, outstandingLoanBalance,
                unrecognizedIncomePortion, false, null);
    }

    @Override
    public LoanTransactionData retrieveNewClosureDetails() {

        this.context.authenticatedUser();
        final BigDecimal outstandingLoanBalance = null;
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.WRITEOFF);
        final BigDecimal unrecognizedIncomePortion = null;
        return new LoanTransactionData(null, null, null, transactionType, null, null, DateUtils.getBusinessLocalDate(), null, null, null,
                null, null, null, null, null, null, null, outstandingLoanBalance, unrecognizedIncomePortion, false, null);

    }

    @Override
    public LoanApprovalData retrieveApprovalTemplate(final Long loanId, boolean paymentDetailsRequired) {
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        return retrieveApprovalTemplate(loanId, paymentDetailsRequired, loan.getExpectedDisbursedOnLocalDate());
    }

    @Override
    public LoanApprovalData retrieveApprovalTemplate(final Long loanId, boolean paymentDetailsRequired, final LocalDate disbursementDate) {
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        final LoanDecisionData loanDecisionData = this.retrieveLoanDecisionByLoanId(loan.getId());
        BigDecimal approvedAmount;
        if (loanDecisionData != null
                && loanDecisionData.getLoanDecisionState().equals(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue())
                && loan.getApprovedICReview() != null) {
            approvedAmount = loan.getApprovedICReview();
        } else if (loan.getProposedPrincipal() != null) {
            approvedAmount = loan.getProposedPrincipal();
        } else {
            approvedAmount = loan.getApprovedPrincipal();
        }
        if (approvedAmount == null) {
            approvedAmount = BigDecimal.ZERO;
        }
        Collection<PaymentTypeData> paymentOptions = null;

        if (paymentDetailsRequired) {
            paymentOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        }

        BigDecimal totalDisbursementCharge = getDisbursementChargeAmount(loan);
        BigDecimal netDisbursementAmount = approvedAmount.subtract(totalDisbursementCharge);

        BigDecimal fxRate = null;
        LocalDateTime fxTimestamp = null;
        String fxSource = null;
        if ("SSP".equalsIgnoreCase(loan.getCurrencyCode())) {
            final LocalDate fxLookupDate = disbursementDate != null ? disbursementDate : loan.getExpectedDisbursedOnLocalDate();
            fxRate = this.readWriteNonCoreDataService.getFxRateForDate("Fx_rate", loan.getOfficeId(), fxLookupDate);
            fxTimestamp = this.readWriteNonCoreDataService.getFxTimestampForDate("Fx_rate", loan.getOfficeId(), fxLookupDate);
            fxSource = "CBS_DAILY_RATE";
        }

        return new LoanApprovalData(approvedAmount, DateUtils.getBusinessLocalDate(), netDisbursementAmount, paymentOptions, fxRate,
                fxTimestamp, fxSource);
    }

    @Override
    public LoanApprovalData retrieveICReviewTemplate(final Long loanId) {
        return retrieveICReviewTemplate(loanId, null);
    }

    @Override
    public LoanApprovalData retrieveICReviewTemplate(final Long loanId, final Integer approvingLevelNumber) {
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        final String currencyCode = loan.getCurrencyCode();
        final CurrencyData currency = currencyReadPlatformService.retrieveCurrency(currencyCode);
        final Collection<EnumOptionData> termFrequencyTypeOptions = this.loanDropdownReadPlatformService
                .retrieveLoanTermFrequencyTypeOptions();
        final LoanDecisionData loanDecisionData = this.retrieveLoanDecisionByLoanId(loan.getId());

        Collection<AppUserData> approverOptions = Collections.emptyList();
        boolean nextApproverRequired = false;
        Integer predictedNextStage = null;

        if (approvingLevelNumber != null) {
            final LoanDecision loanDecision = this.loanDecisionRepository.findLoanDecisionByLoanId(loan.getId());
            final LoanApprovalMatrix approvalMatrix = this.loanApprovalMatrixRepository
                    .findLoanApprovalMatrixByCurrency(loan.getCurrencyCode());

            if (loanDecision != null && approvalMatrix != null) {
                final List<Loan> loanIndividualCounter = loanDecisionStateUtilService.getLoanCounter(loan);
                final Boolean isLoanFirstCycle = loanDecisionStateUtilService.isLoanFirstCycle(loanIndividualCounter);
                final Boolean isLoanUnsecure = loanDecisionStateUtilService.isLoanUnSecure(loan);
                final BigDecimal dueDiligenceRecommendedAmount = loanDecision.getDueDiligenceRecommendedAmount();
                final Integer originalNextStage = loanDecision.getNextLoanIcReviewDecisionState();

                loanDecisionStateUtilService.determineTheNextDecisionStage(loan, loanDecision, approvalMatrix, isLoanFirstCycle,
                        isLoanUnsecure, approvingLevelNumber, dueDiligenceRecommendedAmount);

                predictedNextStage = loanDecision.getNextLoanIcReviewDecisionState();
                loanDecision.setNextLoanIcReviewDecisionState(originalNextStage);
                if (predictedNextStage != null && predictedNextStage.equals(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue())) {
                    nextApproverRequired = false;
                    approverOptions = Collections.emptyList();
                } else if (predictedNextStage != null && dynamicIcReviewLevelHelper.isIcReviewLevel(predictedNextStage)) {
                    nextApproverRequired = true;
                    final Integer nextLevelNumber = dynamicIcReviewLevelHelper.getIcReviewLevelNumber(predictedNextStage);
                    final String permission = nextLevelNumber != null
                            ? dynamicIcReviewLevelHelper.getAcceptPermissionForLevel(nextLevelNumber)
                            : null;
                    if (permission != null) {
                        approverOptions = this.appUserReadPlatformService.retrieveUsersByOfficeAndPermission(loan.getOfficeId(),
                                permission);
                    } else {
                        approverOptions = Collections.emptyList();
                    }
                }
            }
        } else {
            final String nextStagePermission = getNextStageApproverPermission(loanDecisionData.getLoanDecisionState());
            if (nextStagePermission != null) {
                approverOptions = this.appUserReadPlatformService.retrieveUsersByOfficeAndPermission(loan.getOfficeId(),
                        nextStagePermission);
                nextApproverRequired = true;
            }
        }

        final LoanApprovalData template = new LoanApprovalData(loan.getProposedPrincipal(), DateUtils.getBusinessLocalDate(),
                loan.getNetDisbursalAmount(), termFrequencyTypeOptions, currency, loanDecisionData, approverOptions);
        template.setNextApproverRequired(nextApproverRequired);
        template.setPredictedNextStage(predictedNextStage);

        final LoanDecision loanDecisionEntity = this.loanDecisionRepository.findLoanDecisionByLoanId(loan.getId());
        if (loanDecisionEntity != null) {
            template.setDueDiligenceRecommendedAmount(loanDecisionEntity.getDueDiligenceRecommendedAmount());
            template.setDueDiligenceTermFrequency(loanDecisionEntity.getDueDiligenceTermFrequency());
            template.setDueDiligenceTermFrequencyType(loanDecisionEntity.getDueDiligenceTermFrequencyType());
            template.setIdeaClient(loanDecisionEntity.getIdeaClient());
            if (!Boolean.TRUE.equals(loanDecisionEntity.getIdeaClient())) {
                // Display stays honest (cashflow-computed, may be 0). IC submit validation falls back to the DD
                // recommended amount when cashflow capacity is missing/≤0 (CGLT-876 kill-switch → IC Level 1).
                template.setMaxRecommendedAmount(loanDecisionStateUtilService.getMaxLoanAmountFromCashFlow(loan));
            }

            // CGLT-772: default the recommended amount from the latest completed (signed and not
            // rejected) IC review level below the level being approved, instead of always reverting to
            // the Due Diligence recommendation. The UI falls back to Due Diligence when this is null.
            final IcReviewPreviousAmountResolver.PreviousSignedIcReviewLevel previousSignedLevel = this.icReviewPreviousAmountResolver
                    .resolve(loan.getId(), loanDecisionEntity, approvingLevelNumber);
            if (previousSignedLevel != null) {
                template.setPreviousIcReviewRecommendedAmount(previousSignedLevel.getRecommendedAmount());
                template.setPreviousIcReviewLevelNumber(previousSignedLevel.getLevelNumber());
            }
        }

        return template;
    }

    /**
     * Gets the permission required for the next stage approver based on the current loan decision state. This method
     * supports dynamic IC review levels (unlimited levels beyond the hardcoded 5).
     *
     * @param loanDecisionState
     *            The current loan decision state value
     * @return The permission code for the next stage approver, or null if no next stage exists
     */
    private String getNextStageApproverPermission(Integer loanDecisionState) {
        if (loanDecisionState == null) {
            return null;
        }

        // Use the dynamic helper to get the next stage permission
        // This supports unlimited IC review levels (1, 2, 3, 4, 5, 6, 7, ...)
        String nextStagePermission = dynamicIcReviewLevelHelper.getNextStagePermission(loanDecisionState);

        return nextStagePermission;
    }

    @Override
    public LoanTransactionData retrieveDisbursalTemplate(final Long loanId, boolean paymentDetailsRequired) {
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.DISBURSEMENT);
        Collection<PaymentTypeData> paymentOptions = null;
        if (paymentDetailsRequired) {
            paymentOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        }

        final LoanDisbursementDetails disbursementDetail = loan.getNextUndisbursedDisbursementDetail();

        Long paymentTypeId = null;
        String accountNumber = null;
        Integer checkNumber = null;
        Integer routingCode = null;
        Integer receiptNumber = null;
        Integer bankNumber = null;
        String clientAccountNumber = null;
        String clientBankName = null;
        String clientPhoneNumber = null;
        String mfiCode = null;

        if (disbursementDetail != null) {
            if (disbursementDetail.getPaymentType() != null) {
                paymentTypeId = disbursementDetail.getPaymentType().getId();
            }
            accountNumber = disbursementDetail.getAccountNumber();
            clientPhoneNumber = disbursementDetail.getClientPhoneNumber();
            clientAccountNumber = disbursementDetail.getClientAccountNumber();
            clientBankName = disbursementDetail.getClientBankName();
            mfiCode = disbursementDetail.getMfiCode();
            // optional fields if added in entity
            if (disbursementDetail.getCheckNumber() != null) {
                checkNumber = Integer.valueOf(disbursementDetail.getCheckNumber());
            }
            if (disbursementDetail.getRoutingCode() != null) {
                routingCode = Integer.valueOf(disbursementDetail.getRoutingCode());
            }
            if (disbursementDetail.getReceiptNumber() != null) {
                receiptNumber = Integer.valueOf(disbursementDetail.getReceiptNumber());
            }
            if (disbursementDetail.getBankNumber() != null) {
                bankNumber = Integer.valueOf(disbursementDetail.getBankNumber());
            }
        }
        final int trancheNumber = loan.getDisbursementTrancheNumber(disbursementDetail);
        final BigDecimal totalDisbursementCharge = trancheNumber == 1 ? getDisbursementChargeAmount(loan) : BigDecimal.ZERO;
        final BigDecimal disbursementPrincipal = resolveDisbursementPrincipalForTemplate(loan, disbursementDetail);
        final BigDecimal netDisbursalAmount = disbursementPrincipal.subtract(totalDisbursementCharge);
        LoanTransactionData loanTransactionData = LoanTransactionData.loanTransactionDataForDisbursalTemplate(transactionType,
                loan.getExpectedDisbursedOnLocalDateForTemplate(), disbursementPrincipal, netDisbursalAmount, paymentOptions,
                loan.retriveLastEmiAmount(), loan.getNextPossibleRepaymentDateForRescheduling(), null, loan.getApprovedPrincipal(),
                loan.getInterestRateDifferential(), totalDisbursementCharge);

        // Do not load the full repayment schedule here — disbursement UIs only need amounts,
        // payment types, and optional recipient fields. Schedule fetch was a major latency cost.
        final GlobalConfigurationPropertyData enableLoanDisbursementRequest = this.configurationReadPlatformService
                .retrieveGlobalConfiguration("Enable-loan-disbursement-request");
        loanTransactionData.setLoanDisbursementRequestEnabled(enableLoanDisbursementRequest.isEnabled());
        loanTransactionData.setDisbursementDetailId(disbursementDetail == null ? null : disbursementDetail.getId());
        loanTransactionData.setTrancheNumber(trancheNumber);
        loanTransactionData.setRemainingUndisbursedAmount(loan.getRemainingUndisbursedPrincipal());

        loanTransactionData.setPaymentTypeId(paymentTypeId);
        loanTransactionData.setClientAccountNumber(accountNumber);
        loanTransactionData.setCheckNumber(checkNumber);
        loanTransactionData.setRoutingCode(routingCode);
        loanTransactionData.setReceiptNumber(receiptNumber);
        loanTransactionData.setBankNumber(bankNumber);
        loanTransactionData.setClientAccountNumber(clientAccountNumber);
        loanTransactionData.setClientBankName(clientBankName);
        loanTransactionData.setClientPhoneNumber(clientPhoneNumber);
        if (disbursementDetail != null) {
            loanTransactionData.setBeneficiaryName(disbursementDetail.getBeneficiaryName());
            loanTransactionData.setPaymentTo(disbursementDetail.getPaymentTo());
            loanTransactionData.setDisbursementType(disbursementDetail.getDisbursementType());
            loanTransactionData.setFxRate(disbursementDetail.getFxRate());
            loanTransactionData.setUsdAmount(disbursementDetail.getUsdAmount());
            loanTransactionData.setFxSource(disbursementDetail.getFxSource());
            loanTransactionData.setFxTimestamp(disbursementDetail.getFxTimestamp());
            loanTransactionData.setMfiCode(mfiCode);
            if (disbursementDetail.getPaymentType() != null) {
                loanTransactionData.setPaymentTypeName(disbursementDetail.getPaymentType().getPaymentName());
            }
            if (disbursementDetail.getSupplier() != null) {
                loanTransactionData.setSupplierId(disbursementDetail.getSupplier().getId());
                loanTransactionData.setSupplierExternalId(disbursementDetail.getSupplier().getExternalId());
                loanTransactionData.setSupplierName(disbursementDetail.getSupplier().getName());
                loanTransactionData.setSupplierSourceSystem(disbursementDetail.getSupplier().getSourceSystem());
            }
        }

        final LocalDate templateDisbursementDate = loan.getExpectedDisbursedOnLocalDateForTemplate();
        final EntityDisbursementDefaultsResult entityDefaults = this.entityDisbursementDefaultsService.resolve(loan,
                templateDisbursementDate);
        if (entityDefaults.isApplicable()) {
            // Field name kept for API compatibility but now represents any entity-specific disbursement defaults
            loanTransactionData.setKenyaCapitalDisbursementDefaults(true);
            loanTransactionData.setDefaultDepartmentId(entityDefaults.getDepartmentId());
            loanTransactionData.setDefaultDepartmentName(entityDefaults.getDepartmentName());
            loanTransactionData.setDefaultBudgetLocation(entityDefaults.getBudgetLocation());
            loanTransactionData.setBudgetReviewRequired(entityDefaults.isBudgetReviewRequired());
            loanTransactionData.setBudgetLocation(entityDefaults.getBudgetLocation());
        }

        return loanTransactionData;

    }

    /**
     * Prefer approved principal when a single-tranche loan's disbursement detail is still at the applied amount after
     * Final IC reduced principal (stale m_loan_disbursement_detail rows). Multi-tranche loans keep the selected detail
     * amount (do not gate on remaining-undisbursed count — that would mis-substitute full approvedPrincipal onto the
     * last remaining tranche after earlier ones were disbursed).
     */
    BigDecimal resolveDisbursementPrincipalForTemplate(final Loan loan, final LoanDisbursementDetails disbursementDetail) {
        if (disbursementDetail == null) {
            return loan.getDisburseAmountForTemplate();
        }
        final BigDecimal remainingApproved = loan.getRemainingUndisbursedPrincipal();
        if (disbursementDetail.actualDisbursementDate() == null && remainingApproved != null && disbursementDetail.principal() != null
                && disbursementDetail.principal().compareTo(remainingApproved) > 0) {
            return remainingApproved;
        }
        final BigDecimal approvedPrincipal = loan.getApprovedPrincipal();
        if (approvedPrincipal != null && disbursementDetail.principal() != null
                && disbursementDetail.principal().compareTo(approvedPrincipal) != 0) {
            final List<LoanDisbursementDetails> details = loan.getDisbursementDetails();
            if (details != null && details.size() == 1 && disbursementDetail.actualDisbursementDate() == null) {
                return approvedPrincipal;
            }
        }
        return disbursementDetail.principal();
    }

    @Override
    public Integer retrieveNumberOfRepayments(final Long loanId) {
        this.context.authenticatedUser();
        return this.loanRepositoryWrapper.getNumberOfRepayments(loanId);
    }

    @Override
    public List<LoanRepaymentScheduleInstallmentData> getRepaymentDataResponse(final Long loanId) {
        this.context.authenticatedUser();
        final List<LoanRepaymentScheduleInstallment> loanRepaymentScheduleInstallments = this.loanRepositoryWrapper
                .getLoanRepaymentScheduleInstallments(loanId);
        List<LoanRepaymentScheduleInstallmentData> loanRepaymentScheduleInstallmentData = new ArrayList<>();

        for (LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment : loanRepaymentScheduleInstallments) {
            loanRepaymentScheduleInstallmentData.add(LoanRepaymentScheduleInstallmentData.instanceOf(
                    loanRepaymentScheduleInstallment.getId(), loanRepaymentScheduleInstallment.getInstallmentNumber(),
                    loanRepaymentScheduleInstallment.getDueDate(), loanRepaymentScheduleInstallment
                            .getTotalOutstanding(loanRepaymentScheduleInstallment.getLoan().getCurrency()).getAmount()));
        }
        return loanRepaymentScheduleInstallmentData;
    }

    @Override
    public LoanTransactionData retrieveLoanTransaction(final Long loanId, final Long transactionId) {
        this.context.authenticatedUser();
        try {
            final LoanTransactionsMapper rm = new LoanTransactionsMapper(sqlGenerator);
            final String sql = "select " + rm.loanPaymentsSchema() + " where l.id = ? and tr.id = ? ";
            final LoanTransactionData loanTransactionData = this.jdbcTemplate.queryForObject(sql, rm, loanId, transactionId); // NOSONAR
            final LoanTransaction loanTransaction = this.loanTransactionRepository.findById(transactionId)
                    .orElseThrow(() -> new LoanTransactionNotFoundException(transactionId));
            if (loanTransaction.isRecoveryRepaymentType() || loanTransaction.isRepaymentAtDisbursement()
                    || loanTransaction.isDisbursementChargeAdjustment()) {
                // Expose the closed-accounting-period correction window so the "Edit Insurance Payment" screen can warn
                // when corrections are disallowed and knows the open-period date range. Mirrors the recovery flow.
                populateClosedPeriodCorrectionMetadata(loanTransactionData, loanTransaction.getLoan(),
                        loanTransaction.getTransactionDate());
            }
            return loanTransactionData;
        } catch (final EmptyResultDataAccessException e) {
            throw new LoanTransactionNotFoundException(transactionId, e);
        }
    }

    /**
     * Slim projection for GET /loans list (and task inbox). Avoids late-fee subqueries and the full detail join tree;
     * fields cover the loans grid and pending-loan cards without changing write-path business logic.
     */
    private static final class LoanGridMapper implements RowMapper<LoanAccountData> {

        public String schema() {
            return "l.id as id, l.account_no as accountNo, l.external_id as externalId,"
                    + " c.id as clientId, c.display_name as clientName, c.office_id as clientOfficeId,"
                    + " lp.id as loanProductId, lp.name as loanProductName,"
                    + " l.loan_status_id as lifeCycleStatusId, l.loan_sub_status_id as loanSubStatusId,"
                    + " case when l.multi_disburse_loan = 1 and lp.allow_multiple_disbursals = 1 then 1 else 0 end as multiDisburseLoan,"
                    + " (select case when exists (select 1 from m_loan_disbursement_detail waiting where waiting.loan_id = l.id and waiting.disbursedon_date is null)"
                    + " then (select count(*) + 1 from m_loan_disbursement_detail disbursed where disbursed.loan_id = l.id and disbursed.disbursedon_date is not null)"
                    + " else null end) as nextTrancheNumber,"
                    + " l.principal_amount as principal, l.approved_principal as approvedPrincipal,"
                    + " l.net_disbursal_amount as netDisbursalAmount,"
                    + " l.currency_code as currencyCode, l.currency_digits as currencyDigits,"
                    + " l.submittedon_date as submittedOnDate, l.approvedon_date as approvedOnDate,"
                    + " l.expected_disbursedon_date as expectedDisbursementDate,"
                    + " l.loan_officer_id as loanOfficerId, s.display_name as loanOfficerName,"
                    + " la.overdue_since_date_derived as overdueSinceDate,"
                    + " ds.loan_decision_state as loanDecisionState"
                    + " from m_loan l"
                    + " join m_product_loan lp on lp.id = l.product_id"
                    + " left join m_client c on c.id = l.client_id"
                    + " left join m_staff s on s.id = l.loan_officer_id"
                    + " left join m_loan_arrears_aging la on la.loan_id = l.id"
                    + " left join m_loan_decision ds on ds.loan_id = l.id";
        }

        @Override
        public LoanAccountData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long id = rs.getLong("id");
            final String accountNo = rs.getString("accountNo");
            final String externalId = rs.getString("externalId");
            final Long clientId = JdbcSupport.getLong(rs, "clientId");
            final String clientName = rs.getString("clientName");
            final Long clientOfficeId = JdbcSupport.getLong(rs, "clientOfficeId");
            final Long loanProductId = JdbcSupport.getLong(rs, "loanProductId");
            final String loanProductName = rs.getString("loanProductName");
            final Integer lifeCycleStatusId = JdbcSupport.getInteger(rs, "lifeCycleStatusId");
            final LoanStatusEnumData status = LoanEnumerations.status(lifeCycleStatusId);
            final Integer loanSubStatusId = JdbcSupport.getInteger(rs, "loanSubStatusId");
            EnumOptionData loanSubStatus = null;
            if (loanSubStatusId != null) {
                loanSubStatus = LoanSubStatus.loanSubStatus(loanSubStatusId);
            }
            final BigDecimal principal = rs.getBigDecimal("principal");
            final BigDecimal approvedPrincipal = rs.getBigDecimal("approvedPrincipal");
            final BigDecimal netDisbursalAmount = rs.getBigDecimal("netDisbursalAmount");
            final String currencyCode = rs.getString("currencyCode");
            final Integer currencyDigits = JdbcSupport.getInteger(rs, "currencyDigits");
            final CurrencyData currencyData = new CurrencyData(currencyCode, currencyDigits == null ? 0 : currencyDigits, null);
            final LocalDate submittedOnDate = JdbcSupport.getLocalDate(rs, "submittedOnDate");
            final LocalDate approvedOnDate = JdbcSupport.getLocalDate(rs, "approvedOnDate");
            final LocalDate expectedDisbursementDate = JdbcSupport.getLocalDate(rs, "expectedDisbursementDate");
            final LoanApplicationTimelineData timeline = new LoanApplicationTimelineData(null, submittedOnDate, null, null, null, null,
                    null, null, null, null, null, null, null, approvedOnDate, null, null, null, expectedDisbursementDate, null, null, null,
                    null, null, null, null, null, null, null, null, null, null);
            final Long loanOfficerId = JdbcSupport.getLong(rs, "loanOfficerId");
            final String loanOfficerName = rs.getString("loanOfficerName");
            final LocalDate overdueSinceDate = JdbcSupport.getLocalDate(rs, "overdueSinceDate");
            final Boolean inArrears = overdueSinceDate != null;

            final LoanAccountData loanAccountData = LoanAccountData.basicLoanDetails(id, accountNo, status, externalId, clientId, null,
                    clientName, clientOfficeId, null, null, loanProductId, loanProductName, null, false, null, null, null, null,
                    loanOfficerId, loanOfficerName, currencyData, principal, principal, approvedPrincipal, netDisbursalAmount, null, null,
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, false, null, null, null, null, null,
                    null, null, null, null, timeline, null, null, null, null, null, false, null, null, null, inArrears, null, null, null,
                    null, false, null, null, null, null, null, loanSubStatus, false, false, null, null, null, false, null, null, null, false,
                    null);

            final Long loanDecisionStateId = JdbcSupport.getLong(rs, "loanDecisionState");
            if (loanDecisionStateId != null) {
                loanAccountData.setLoanDecisionState(LoanEnumerations.loanDecisionState(loanDecisionStateId.intValue()));
            }
            final Integer nextTrancheNumber = JdbcSupport.getInteger(rs, "nextTrancheNumber");
            loanAccountData.setTrancheListing(rs.getBoolean("multiDisburseLoan"), nextTrancheNumber);
            return loanAccountData;
        }
    }

    private static final class LoanMapper implements RowMapper<LoanAccountData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String loanSchema() {
            // Detail path: correlated late-fee subqueries scoped to l.id (never full-table aggregates).
            // List pages use LoanGridMapper (slim projection) instead of this schema.
            final String centerNameSelect = " (select mg.display_name from m_group mg where mg.id = g.parent_id) as centerName, ";
            final String lateFeeSelect = " coalesce((select sum(dlf.penalty_amount) from m_loan_daily_late_fee dlf where dlf.loan_id = l.id and dlf.is_active = true), 0) as dailyLateFeeChargedToDate,"
                    + " coalesce((select sum(lc2.amount_outstanding_derived) from m_loan_daily_late_fee dlf2 join m_loan_charge lc2 on lc2.id = dlf2.loan_charge_id where dlf2.loan_id = l.id and dlf2.is_active = true and lc2.is_active = true), 0) as dailyLateFeeOutstanding,"
                    + " coalesce(l.principal_disbursed_derived, 0) as dailyLateFeeCapAmount,"
                    + " case when coalesce(l.principal_disbursed_derived, 0) > 0 and coalesce((select sum(lc3.amount) from m_loan_charge lc3 where lc3.loan_id = l.id and lc3.is_penalty = true and lc3.is_active = true), 0) >= coalesce(l.principal_disbursed_derived, 0) then true else false end as dailyLateFeeCapReached,";

            return "l.id as id, l.account_no as accountNo, l.external_id as externalId, l.fund_id as fundId, f.name as fundName,"
                    + " l.loan_type_enum as loanType, l.loanpurpose_cv_id as loanPurposeId, cv.code_value as loanPurposeName,"
                    + " lp.id as loanProductId, lp.name as loanProductName, lp.description as loanProductDescription,"
                    + " lp.is_linked_to_floating_interest_rates as isLoanProductLinkedToFloatingRate, "
                    + " lp.allow_variabe_installments as isvariableInstallmentsAllowed, "
                    + " case when l.multi_disburse_loan = 1 and lp.allow_multiple_disbursals = 1 then 1 else 0 end as multiDisburseLoan,"
                    + " lp.can_define_fixed_emi_amount as canDefineInstallmentAmount,"
                    + " c.id as clientId, c.account_no as clientAccountNo, c.display_name as clientName, c.office_id as clientOfficeId,"
                    + " g.id as groupId, g.account_no as groupAccountNo, g.display_name as groupName,"
                    + " g.office_id as groupOfficeId, g.staff_id As groupStaffId , g.parent_id as groupParentId, "
                    + centerNameSelect
                    + " g.hierarchy As groupHierarchy , g.level_id as groupLevel, g.external_id As groupExternalId, "
                    + " g.status_enum as statusEnum, g.activation_date as activationDate,l.application_date as applicationDate, "
                    + " l.submittedon_date as submittedOnDate, sbu.username as submittedByUsername, sbu.firstname as submittedByFirstname, sbu.lastname as submittedByLastname,"
                    + " l.rejectedon_date as rejectedOnDate, rbu.username as rejectedByUsername, rbu.firstname as rejectedByFirstname, rbu.lastname as rejectedByLastname,"
                    + " l.withdrawnon_date as withdrawnOnDate, wbu.username as withdrawnByUsername, wbu.firstname as withdrawnByFirstname, wbu.lastname as withdrawnByLastname,"
                    + " l.approvedon_date as approvedOnDate, abu.username as approvedByUsername, abu.firstname as approvedByFirstname, abu.lastname as approvedByLastname,"
                    + " l.expected_disbursedon_date as expectedDisbursementDate, l.disbursedon_date as actualDisbursementDate, dbu.username as disbursedByUsername, dbu.firstname as disbursedByFirstname, dbu.lastname as disbursedByLastname,"
                    + " l.closedon_date as closedOnDate, cbu.username as closedByUsername, cbu.firstname as closedByFirstname, cbu.lastname as closedByLastname, l.writtenoffon_date as writtenOffOnDate, "
                    + " l.expected_firstrepaymenton_date as expectedFirstRepaymentOnDate, l.interest_calculated_from_date as interestChargedFromDate, l.expected_maturedon_date as expectedMaturityDate, "
                    + " l.principal_amount_proposed as proposedPrincipal, l.principal_amount as principal, l.approved_icreview as approvedICReview, l.approved_principal as approvedPrincipal, l.net_disbursal_amount as netDisbursalAmount, l.arrearstolerance_amount as inArrearsTolerance, l.number_of_repayments as numberOfRepayments, l.repay_every as repaymentEvery,"
                    + " l.grace_on_principal_periods as graceOnPrincipalPayment, l.recurring_moratorium_principal_periods as recurringMoratoriumOnPrincipalPeriods, l.grace_on_interest_periods as graceOnInterestPayment, l.grace_interest_free_periods as graceOnInterestCharged,l.grace_on_arrears_ageing as graceOnArrearsAgeing,"
                    + " l.nominal_interest_rate_per_period as interestRatePerPeriod, l.annual_nominal_interest_rate as annualInterestRate, "
                    + " l.repayment_period_frequency_enum as repaymentFrequencyType, l.interest_period_frequency_enum as interestRateFrequencyType, "
                    + " l.term_frequency as termFrequency, l.term_period_frequency_enum as termPeriodFrequencyType, "
                    + " l.amortization_method_enum as amortizationType, l.interest_method_enum as interestType, l.is_equal_amortization as isEqualAmortization, l.interest_calculated_in_period_enum as interestCalculationPeriodType,"
                    + " l.fixed_principal_percentage_per_installment fixedPrincipalPercentagePerInstallment, "
                    + " l.allow_partial_period_interest_calcualtion as allowPartialPeriodInterestCalcualtion,"
                    + " l.loan_status_id as lifeCycleStatusId, l.loan_transaction_strategy_id as transactionStrategyId, "
                    + " lps.name as transactionStrategyName, "
                    + " l.currency_code as currencyCode, l.currency_digits as currencyDigits, l.currency_multiplesof as inMultiplesOf, rc."
                    + sqlGenerator.escape("name")
                    + " as currencyName, rc.display_symbol as currencyDisplaySymbol, rc.internationalized_name_code as currencyNameCode, "
                    + " l.loan_officer_id as loanOfficerId, s.display_name as loanOfficerName, "
                    + " l.principal_disbursed_derived as principalDisbursed," + " l.principal_repaid_derived as principalPaid,"
                    + " l.principal_writtenoff_derived as principalWrittenOff,"
                    + " l.principal_outstanding_derived as principalOutstanding," + " l.interest_charged_derived as interestCharged,"
                    + " l.interest_repaid_derived as interestPaid," + " l.interest_waived_derived as interestWaived,"
                    + " l.interest_writtenoff_derived as interestWrittenOff," + " l.interest_cancelled_derived as interestCancelled,"
                    + " l.interest_outstanding_derived as interestOutstanding," + " l.fee_charges_charged_derived as feeChargesCharged,"
                    + " l.total_charges_due_at_disbursement_derived as feeChargesDueAtDisbursementCharged,"
                    + " l.fee_charges_repaid_derived as feeChargesPaid," + " l.fee_charges_waived_derived as feeChargesWaived,"
                    + " l.fee_charges_writtenoff_derived as feeChargesWrittenOff,"
                    + " l.fee_charges_outstanding_derived as feeChargesOutstanding,"
                    + " l.penalty_charges_charged_derived as penaltyChargesCharged,"
                    + " l.penalty_charges_repaid_derived as penaltyChargesPaid,"
                    + " l.penalty_charges_waived_derived as penaltyChargesWaived,"
                    + " l.penalty_charges_writtenoff_derived as penaltyChargesWrittenOff,"
                    + " l.penalty_charges_outstanding_derived as penaltyChargesOutstanding,"
                    + " l.total_expected_repayment_derived as totalExpectedRepayment," + " l.total_repayment_derived as totalRepayment,"
                    + " l.total_expected_costofloan_derived as totalExpectedCostOfLoan," + " l.total_costofloan_derived as totalCostOfLoan,"
                    + " l.total_waived_derived as totalWaived," + " l.total_writtenoff_derived as totalWrittenOff,"
                    + " l.writeoff_reason_cv_id as writeoffReasonId," + " codev.code_value as writeoffReason,"
                    + " l.total_outstanding_derived as totalOutstanding," + " l.total_overpaid_derived as totalOverpaid,"
                    + " l.fixed_emi_amount as fixedEmiAmount," + " l.max_outstanding_loan_balance as outstandingLoanBalance,"
                    + " l.loan_sub_status_id as loanSubStatusId," + " la.principal_overdue_derived as principalOverdue,"
                    + " la.interest_overdue_derived as interestOverdue," + " la.fee_charges_overdue_derived as feeChargesOverdue,"
                    + " la.penalty_charges_overdue_derived as penaltyChargesOverdue,"
                    + lateFeeSelect
                    + " la.total_overdue_derived as totalOverdue," + " la.overdue_since_date_derived as overdueSinceDate,"
                    + " l.sync_disbursement_with_meeting as syncDisbursementWithMeeting,"
                    + " l.loan_counter as loanCounter, l.loan_product_counter as loanProductCounter,"
                    + " l.is_npa as isNPA, l.days_in_month_enum as daysInMonth, l.days_in_year_enum as daysInYear, "
                    + " l.interest_recalculation_enabled as isInterestRecalculationEnabled, "
                    + " lir.id as lirId, lir.loan_id as loanId, lir.compound_type_enum as compoundType, lir.reschedule_strategy_enum as rescheduleStrategy, "
                    + " lir.rest_frequency_type_enum as restFrequencyEnum, lir.rest_frequency_interval as restFrequencyInterval, "
                    + " lir.rest_frequency_nth_day_enum as restFrequencyNthDayEnum, "
                    + " lir.rest_frequency_weekday_enum as restFrequencyWeekDayEnum, "
                    + " lir.rest_frequency_on_day as restFrequencyOnDay, "
                    + " lir.compounding_frequency_type_enum as compoundingFrequencyEnum, lir.compounding_frequency_interval as compoundingInterval, "
                    + " lir.compounding_frequency_nth_day_enum as compoundingFrequencyNthDayEnum, "
                    + " lir.compounding_frequency_weekday_enum as compoundingFrequencyWeekDayEnum, "
                    + " lir.compounding_frequency_on_day as compoundingFrequencyOnDay, "
                    + " lir.is_compounding_to_be_posted_as_transaction as isCompoundingToBePostedAsTransaction, "
                    + " lir.allow_compounding_on_eod as allowCompoundingOnEod, "
                    + " lir.advance_payment_interest_for_exact_days_in_period as advancePaymentInterestForExactDaysInPeriod,"
                    + " l.is_floating_interest_rate as isFloatingInterestRate, "
                    + " l.interest_rate_differential as interestRateDifferential, "
                    + " l.create_standing_instruction_at_disbursement as createStandingInstructionAtDisbursement, "
                    + " lpvi.minimum_gap as minimuminstallmentgap, lpvi.maximum_gap as maximuminstallmentgap, "
                    + " l.is_bnpl_loan as isBnplLoan, lp.residual_auto_close_enabled as residualAutoCloseEnabled, "
                    + " lp.residual_closure_threshold as residualClosureThreshold, "
                    + " l.requires_equity_contribution as requiresEquityContribution, l.equity_contribution_loan_percentage as equityContributionLoanPercentage, "
                    + " l.first_installment_principal as firstInstallmentPrincipal, l.first_installment_as_percentage as firstInstallmentAsPercentage, l.tranche_principal_percentages as tranchePrincipalPercentages, "
                    + " l.previous_tranche_repaid_percentage as previousTrancheRepaidPercentage, "
                    + " l.previous_tranche_threshold_as_percentage as previousTrancheThresholdAsPercentage, "
                    + " lp.can_use_for_topup as canUseForTopup, " + " l.is_topup as isTopup, " + " topup.closure_loan_id as closureLoanId, "
                    + " l.total_recovered_derived as totalRecovered" + ", topuploan.account_no as closureLoanAccountNo, "
                    + " topup.topup_amount as topupAmount ,l.department_cv_id as departmentId,departmentV.code_value as departmentCode, "
                    + " ds.loan_decision_state as loanDecisionState , ds.next_loan_ic_review_decision_state as nextLoanIcReviewDecisionState, "
                    + " l.description as description , l.kiva_id as kivaId , l.kiva_uuid as kivaUUId , lp.allowable_dscr as allowableDscr, "
                    + " l.loan_with_another_institution_amount as loanWithAnotherInstitutionAmount ,c.legal_form_enum as clientLegalForm, c.external_id as clientUid, "
                    + " l.third_party_disbursement_provider as thirdPartyDisbursementProvider, "
                    + " lp.enable_third_party_disbursement as enableThirdPartyDisbursement, "
                    + " lds.expected_disburse_date AS expectedDisburseDate, lds.net_disbursal_amount AS expectedNetDisbursalAmount, lds.payment_type_id AS paymentType, "
                    + " pt_lds.value as paymentTypeName, pt_lds.description as paymentTypeDescription, "
                    + " pt_lds.is_cash_payment as paymentTypeIsCashPayment, pt_lds.is_mobile_money as paymentTypeIsMobileMoney, "
                    + " pt_lds.order_position as paymentTypePosition, "
                    + " l.is_migrated as loanMigrated, l.migrated_on_date as loanMigratedOnDate, "
                    + " l.migrated_from_office_id as loanMigratedFromOfficeId, lmfo.name as loanMigratedFromOfficeName "
                    + " from m_loan l" //
                    + " join m_product_loan lp on lp.id = l.product_id" //
                    + " left join m_loan_recalculation_details lir on lir.loan_id = l.id " + " join m_currency rc on rc."
                    + sqlGenerator.escape("code") + " = l.currency_code" //
                    + " left join m_client c on c.id = l.client_id" //
                    + " left join m_group g on g.id = l.group_id" //
                    + " left join m_loan_arrears_aging la on la.loan_id = l.id" //
                    + " left join m_fund f on f.id = l.fund_id" //
                    + " left join m_staff s on s.id = l.loan_officer_id" //
                    + " left join m_appuser sbu on sbu.id = l.created_by" + " left join m_appuser rbu on rbu.id = l.rejectedon_userid"
                    + " left join m_appuser wbu on wbu.id = l.withdrawnon_userid"
                    + " left join m_appuser abu on abu.id = l.approvedon_userid"
                    + " left join m_appuser dbu on dbu.id = l.disbursedon_userid" + " left join m_appuser cbu on cbu.id = l.closedon_userid"
                    + " left join m_code_value cv on cv.id = l.loanpurpose_cv_id"
                    + " left join m_office lmfo on lmfo.id = l.migrated_from_office_id"
                    + " left join m_code_value codev on codev.id = l.writeoff_reason_cv_id"
                    + " left join m_code_value departmentV on departmentV.id = l.department_cv_id"
                    + " left join ref_loan_transaction_processing_strategy lps on lps.id = l.loan_transaction_strategy_id"
                    + " left join m_product_loan_variable_installment_config lpvi on lpvi.loan_product_id = l.product_id"
                    + " left join m_loan_topup as topup on l.id = topup.loan_id"
                    + " left join m_loan as topuploan on topuploan.id = topup.closure_loan_id"
                    + " left join m_loan_decision as ds on l.id = ds.loan_id"
                    // LoanAccountData contains singular legacy fields for the currently applicable disbursement. A
                    // direct
                    // join duplicates the loan row for multi-disbursement loans and breaks retrieveOne(), which uses
                    // queryForObject. Select one deterministic detail here; the complete collection is loaded
                    // separately
                    // by retrieveLoanDisbursementDetails().
                    + " left join m_loan_disbursement_detail as lds on lds.id = ("
                    + " select lds2.id from m_loan_disbursement_detail lds2 where lds2.loan_id = l.id"
                    + " order by case when lds2.disbursedon_date is null then 0 else 1 end,"
                    + " case when lds2.disbursedon_date is null then lds2.expected_disburse_date end asc,"
                    + " case when lds2.disbursedon_date is not null then lds2.disbursedon_date end desc, lds2.id desc limit 1)"
                    + " left join m_payment_type pt_lds on pt_lds.id = lds.payment_type_id";
        }

        @Override
        public LoanAccountData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {

            final String currencyCode = rs.getString("currencyCode");
            final String currencyName = rs.getString("currencyName");
            final String currencyNameCode = rs.getString("currencyNameCode");
            final String currencyDisplaySymbol = rs.getString("currencyDisplaySymbol");
            final Integer currencyDigits = JdbcSupport.getInteger(rs, "currencyDigits");
            final Integer inMultiplesOf = JdbcSupport.getInteger(rs, "inMultiplesOf");
            final CurrencyData currencyData = new CurrencyData(currencyCode, currencyName, currencyDigits, inMultiplesOf,
                    currencyDisplaySymbol, currencyNameCode);

            final Long id = rs.getLong("id");
            final String accountNo = rs.getString("accountNo");
            final String externalId = rs.getString("externalId");
            final String description = rs.getString("description");
            final String kivaId = rs.getString("kivaId");
            final String kivaUUId = rs.getString("kivaUUId");
            final Double allowableDscr = rs.getDouble("allowableDscr");
            final BigDecimal loanWithAnotherInstitutionAmount = rs.getBigDecimal("loanWithAnotherInstitutionAmount");

            final Long clientId = JdbcSupport.getLong(rs, "clientId");
            final String clientAccountNo = rs.getString("clientAccountNo");
            final Long clientOfficeId = JdbcSupport.getLong(rs, "clientOfficeId");
            final String clientName = rs.getString("clientName");

            final Long groupId = JdbcSupport.getLong(rs, "groupId");
            final String groupName = rs.getString("groupName");
            final String groupAccountNo = rs.getString("groupAccountNo");
            final String groupExternalId = rs.getString("groupExternalId");
            final Long groupOfficeId = JdbcSupport.getLong(rs, "groupOfficeId");
            final Long groupStaffId = JdbcSupport.getLong(rs, "groupStaffId");
            final Long groupParentId = JdbcSupport.getLong(rs, "groupParentId");
            final String centerName = rs.getString("centerName");
            final String groupHierarchy = rs.getString("groupHierarchy");
            final String groupLevel = rs.getString("groupLevel");

            final Integer loanTypeId = JdbcSupport.getInteger(rs, "loanType");
            final EnumOptionData loanType = AccountEnumerations.loanType(loanTypeId);

            final Long fundId = JdbcSupport.getLong(rs, "fundId");
            final String fundName = rs.getString("fundName");

            final Long loanOfficerId = JdbcSupport.getLong(rs, "loanOfficerId");
            final String loanOfficerName = rs.getString("loanOfficerName");

            final Long loanPurposeId = JdbcSupport.getLong(rs, "loanPurposeId");
            final String loanPurposeName = rs.getString("loanPurposeName");

            final Long loanProductId = JdbcSupport.getLong(rs, "loanProductId");
            final String loanProductName = rs.getString("loanProductName");
            final String loanProductDescription = rs.getString("loanProductDescription");
            final boolean isLoanProductLinkedToFloatingRate = rs.getBoolean("isLoanProductLinkedToFloatingRate");
            final Boolean multiDisburseLoan = rs.getBoolean("multiDisburseLoan");
            final Boolean canDefineInstallmentAmount = rs.getBoolean("canDefineInstallmentAmount");
            final BigDecimal outstandingLoanBalance = rs.getBigDecimal("outstandingLoanBalance");

            final LocalDate applicationDate = JdbcSupport.getLocalDate(rs, "applicationDate");
            final LocalDate submittedOnDate = JdbcSupport.getLocalDate(rs, "submittedOnDate");
            final String submittedByUsername = rs.getString("submittedByUsername");
            final String submittedByFirstname = rs.getString("submittedByFirstname");
            final String submittedByLastname = rs.getString("submittedByLastname");

            final LocalDate rejectedOnDate = JdbcSupport.getLocalDate(rs, "rejectedOnDate");
            final String rejectedByUsername = rs.getString("rejectedByUsername");
            final String rejectedByFirstname = rs.getString("rejectedByFirstname");
            final String rejectedByLastname = rs.getString("rejectedByLastname");

            final LocalDate withdrawnOnDate = JdbcSupport.getLocalDate(rs, "withdrawnOnDate");
            final String withdrawnByUsername = rs.getString("withdrawnByUsername");
            final String withdrawnByFirstname = rs.getString("withdrawnByFirstname");
            final String withdrawnByLastname = rs.getString("withdrawnByLastname");

            final LocalDate approvedOnDate = JdbcSupport.getLocalDate(rs, "approvedOnDate");
            final String approvedByUsername = rs.getString("approvedByUsername");
            final String approvedByFirstname = rs.getString("approvedByFirstname");
            final String approvedByLastname = rs.getString("approvedByLastname");

            final LocalDate expectedDisbursementDate = JdbcSupport.getLocalDate(rs, "expectedDisbursementDate");
            final LocalDate actualDisbursementDate = JdbcSupport.getLocalDate(rs, "actualDisbursementDate");
            final String disbursedByUsername = rs.getString("disbursedByUsername");
            final String disbursedByFirstname = rs.getString("disbursedByFirstname");
            final String disbursedByLastname = rs.getString("disbursedByLastname");

            final LocalDate closedOnDate = JdbcSupport.getLocalDate(rs, "closedOnDate");
            final String closedByUsername = rs.getString("closedByUsername");
            final String closedByFirstname = rs.getString("closedByFirstname");
            final String closedByLastname = rs.getString("closedByLastname");

            final LocalDate writtenOffOnDate = JdbcSupport.getLocalDate(rs, "writtenOffOnDate");
            final Long writeoffReasonId = JdbcSupport.getLong(rs, "writeoffReasonId");
            final String writeoffReason = rs.getString("writeoffReason");
            final LocalDate expectedMaturityDate = JdbcSupport.getLocalDate(rs, "expectedMaturityDate");

            final Boolean isvariableInstallmentsAllowed = rs.getBoolean("isvariableInstallmentsAllowed");
            final Integer minimumGap = rs.getInt("minimuminstallmentgap");
            final Integer maximumGap = rs.getInt("maximuminstallmentgap");

            final Long departmentId = JdbcSupport.getLong(rs, "departmentId");
            final String departmentCode = rs.getString("departmentCode");
            final CodeValueData department = CodeValueData.instance(departmentId, departmentCode);
            final Integer clientLegalForm = JdbcSupport.getInteger(rs, "clientLegalForm");
            final String clientUid = rs.getString("clientUid");

            final LoanApplicationTimelineData timeline = new LoanApplicationTimelineData(applicationDate, submittedOnDate,
                    submittedByUsername, submittedByFirstname, submittedByLastname, rejectedOnDate, rejectedByUsername, rejectedByFirstname,
                    rejectedByLastname, withdrawnOnDate, withdrawnByUsername, withdrawnByFirstname, withdrawnByLastname, approvedOnDate,
                    approvedByUsername, approvedByFirstname, approvedByLastname, expectedDisbursementDate, actualDisbursementDate,
                    disbursedByUsername, disbursedByFirstname, disbursedByLastname, closedOnDate, closedByUsername, closedByFirstname,
                    closedByLastname, expectedMaturityDate, writtenOffOnDate, closedByUsername, closedByFirstname, closedByLastname);

            final BigDecimal principal = rs.getBigDecimal("principal");
            final BigDecimal approvedPrincipal = rs.getBigDecimal("approvedPrincipal");
            final BigDecimal proposedPrincipal = rs.getBigDecimal("proposedPrincipal");
            final BigDecimal approvedICReview = rs.getBigDecimal("approvedICReview");
            final BigDecimal netDisbursalAmount = rs.getBigDecimal("netDisbursalAmount");
            final BigDecimal totalOverpaid = rs.getBigDecimal("totalOverpaid");
            final BigDecimal inArrearsTolerance = rs.getBigDecimal("inArrearsTolerance");

            final Integer numberOfRepayments = JdbcSupport.getInteger(rs, "numberOfRepayments");
            final Integer repaymentEvery = JdbcSupport.getInteger(rs, "repaymentEvery");
            final BigDecimal interestRatePerPeriod = rs.getBigDecimal("interestRatePerPeriod");
            final BigDecimal annualInterestRate = rs.getBigDecimal("annualInterestRate");
            final BigDecimal interestRateDifferential = rs.getBigDecimal("interestRateDifferential");
            final boolean isFloatingInterestRate = rs.getBoolean("isFloatingInterestRate");

            final Integer graceOnPrincipalPayment = JdbcSupport.getIntegerDefaultToNullIfZero(rs, "graceOnPrincipalPayment");
            final Integer recurringMoratoriumOnPrincipalPeriods = JdbcSupport.getIntegerDefaultToNullIfZero(rs,
                    "recurringMoratoriumOnPrincipalPeriods");
            final Integer graceOnInterestPayment = JdbcSupport.getIntegerDefaultToNullIfZero(rs, "graceOnInterestPayment");
            final Integer graceOnInterestCharged = JdbcSupport.getIntegerDefaultToNullIfZero(rs, "graceOnInterestCharged");
            final Integer graceOnArrearsAgeing = JdbcSupport.getIntegerDefaultToNullIfZero(rs, "graceOnArrearsAgeing");

            final Integer termFrequency = JdbcSupport.getInteger(rs, "termFrequency");
            final Integer termPeriodFrequencyTypeInt = JdbcSupport.getInteger(rs, "termPeriodFrequencyType");
            final EnumOptionData termPeriodFrequencyType = LoanEnumerations.termFrequencyType(termPeriodFrequencyTypeInt);

            final int repaymentFrequencyTypeInt = JdbcSupport.getInteger(rs, "repaymentFrequencyType");
            final EnumOptionData repaymentFrequencyType = LoanEnumerations.repaymentFrequencyType(repaymentFrequencyTypeInt);

            final int interestRateFrequencyTypeInt = JdbcSupport.getInteger(rs, "interestRateFrequencyType");
            final EnumOptionData interestRateFrequencyType = LoanEnumerations.interestRateFrequencyType(interestRateFrequencyTypeInt);

            final Long transactionStrategyId = JdbcSupport.getLong(rs, "transactionStrategyId");
            final String transactionStrategyName = rs.getString("transactionStrategyName");

            final int amortizationTypeInt = JdbcSupport.getInteger(rs, "amortizationType");
            final int interestTypeInt = JdbcSupport.getInteger(rs, "interestType");
            final int interestCalculationPeriodTypeInt = JdbcSupport.getInteger(rs, "interestCalculationPeriodType");
            final boolean isEqualAmortization = rs.getBoolean("isEqualAmortization");
            final EnumOptionData amortizationType = LoanEnumerations.amortizationType(amortizationTypeInt);
            final BigDecimal fixedPrincipalPercentagePerInstallment = rs.getBigDecimal("fixedPrincipalPercentagePerInstallment");
            final EnumOptionData interestType = interestType(interestTypeInt);
            final EnumOptionData interestCalculationPeriodType = LoanEnumerations
                    .interestCalculationPeriodType(interestCalculationPeriodTypeInt);
            final Boolean allowPartialPeriodInterestCalcualtion = rs.getBoolean("allowPartialPeriodInterestCalcualtion");

            final Integer lifeCycleStatusId = JdbcSupport.getInteger(rs, "lifeCycleStatusId");
            final LoanStatusEnumData status = LoanEnumerations.status(lifeCycleStatusId);

            final Integer loanSubStatusId = JdbcSupport.getInteger(rs, "loanSubStatusId");
            EnumOptionData loanSubStatus = null;
            if (loanSubStatusId != null) {
                loanSubStatus = LoanSubStatus.loanSubStatus(loanSubStatusId);
            }

            // settings
            final LocalDate expectedFirstRepaymentOnDate = JdbcSupport.getLocalDate(rs, "expectedFirstRepaymentOnDate");
            final LocalDate interestChargedFromDate = JdbcSupport.getLocalDate(rs, "interestChargedFromDate");

            final Boolean syncDisbursementWithMeeting = rs.getBoolean("syncDisbursementWithMeeting");

            final BigDecimal feeChargesDueAtDisbursementCharged = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs,
                    "feeChargesDueAtDisbursementCharged");
            LoanSummaryData loanSummary = null;
            Boolean inArrears = false;
            if (status.id().intValue() >= 300) {

                // loan summary
                final BigDecimal principalDisbursed = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalDisbursed");
                final BigDecimal principalPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalPaid");
                final BigDecimal principalWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalWrittenOff");
                final BigDecimal principalOutstanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalOutstanding");
                final BigDecimal principalOverdue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalOverdue");

                final BigDecimal interestCharged = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestCharged");
                final BigDecimal interestPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestPaid");
                final BigDecimal interestWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWaived");
                final BigDecimal interestWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWrittenOff");
                final BigDecimal interestCancelled = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestCancelled");
                final BigDecimal interestOutstanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestOutstanding");
                final BigDecimal interestOverdue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestOverdue");

                final BigDecimal feeChargesCharged = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesCharged");
                final BigDecimal feeChargesPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesPaid");
                final BigDecimal feeChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWaived");
                final BigDecimal feeChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWrittenOff");
                final BigDecimal feeChargesOutstanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesOutstanding");
                final BigDecimal feeChargesOverdue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesOverdue");

                final BigDecimal penaltyChargesCharged = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesCharged");
                final BigDecimal penaltyChargesPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesPaid");
                final BigDecimal penaltyChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWaived");
                final BigDecimal penaltyChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWrittenOff");
                final BigDecimal penaltyChargesOutstanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesOutstanding");
                final BigDecimal penaltyChargesOverdue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesOverdue");
                final BigDecimal dailyLateFeeChargedToDate = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "dailyLateFeeChargedToDate");
                final BigDecimal dailyLateFeeOutstanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "dailyLateFeeOutstanding");
                final BigDecimal dailyLateFeeCapAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "dailyLateFeeCapAmount");
                final boolean dailyLateFeeCapReached = rs.getBoolean("dailyLateFeeCapReached");

                final BigDecimal totalExpectedRepayment = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalExpectedRepayment");
                final BigDecimal totalRepayment = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalRepayment");
                final BigDecimal totalExpectedCostOfLoan = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalExpectedCostOfLoan");
                final BigDecimal totalCostOfLoan = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalCostOfLoan");
                final BigDecimal totalWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalWaived");
                final BigDecimal totalWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalWrittenOff");
                final BigDecimal totalOutstanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalOutstanding");
                final BigDecimal totalOverdue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalOverdue");
                final BigDecimal totalRecovered = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalRecovered");

                final LocalDate overdueSinceDate = JdbcSupport.getLocalDate(rs, "overdueSinceDate");
                if (overdueSinceDate != null) {
                    inArrears = true;
                }

                loanSummary = new LoanSummaryData(currencyData, principalDisbursed, principalPaid, principalWrittenOff,
                        principalOutstanding, principalOverdue, interestCharged, interestPaid, interestWaived, interestWrittenOff,
                        interestCancelled, interestOutstanding, interestOverdue, feeChargesCharged, feeChargesDueAtDisbursementCharged,
                        feeChargesPaid, feeChargesWaived, feeChargesWrittenOff, feeChargesOutstanding, feeChargesOverdue,
                        penaltyChargesCharged, penaltyChargesPaid, penaltyChargesWaived, penaltyChargesWrittenOff,
                        penaltyChargesOutstanding, penaltyChargesOverdue, dailyLateFeeChargedToDate, dailyLateFeeOutstanding,
                        dailyLateFeeCapAmount, dailyLateFeeCapReached, totalExpectedRepayment, totalRepayment, totalExpectedCostOfLoan,
                        totalCostOfLoan, totalWaived, totalWrittenOff, totalOutstanding, totalOverdue, overdueSinceDate, writeoffReasonId,
                        writeoffReason, totalRecovered);
            }

            GroupGeneralData groupData = null;
            if (groupId != null) {
                final Integer groupStatusEnum = JdbcSupport.getInteger(rs, "statusEnum");
                final EnumOptionData groupStatus = ClientEnumerations.status(groupStatusEnum);
                final LocalDate activationDate = JdbcSupport.getLocalDate(rs, "activationDate");
                groupData = GroupGeneralData.instance(groupId, groupAccountNo, groupName, groupExternalId, groupStatus, activationDate,
                        groupOfficeId, null, groupParentId, centerName, groupStaffId, null, groupHierarchy, groupLevel, null, null, null);
            }

            final Integer loanCounter = JdbcSupport.getInteger(rs, "loanCounter");
            final Integer loanProductCounter = JdbcSupport.getInteger(rs, "loanProductCounter");
            final BigDecimal fixedEmiAmount = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "fixedEmiAmount");
            final Boolean isNPA = rs.getBoolean("isNPA");

            final int daysInMonth = JdbcSupport.getInteger(rs, "daysInMonth");
            final EnumOptionData daysInMonthType = CommonEnumerations.daysInMonthType(daysInMonth);
            final int daysInYear = JdbcSupport.getInteger(rs, "daysInYear");
            final EnumOptionData daysInYearType = CommonEnumerations.daysInYearType(daysInYear);
            final boolean isInterestRecalculationEnabled = rs.getBoolean("isInterestRecalculationEnabled");
            final Boolean createStandingInstructionAtDisbursement = rs.getBoolean("createStandingInstructionAtDisbursement");

            LoanInterestRecalculationData interestRecalculationData = null;
            if (isInterestRecalculationEnabled) {

                final Long lprId = JdbcSupport.getLong(rs, "lirId");
                final Long productId = JdbcSupport.getLong(rs, "loanId");
                final int compoundTypeEnumValue = JdbcSupport.getInteger(rs, "compoundType");
                final EnumOptionData interestRecalculationCompoundingType = LoanEnumerations
                        .interestRecalculationCompoundingType(compoundTypeEnumValue);
                final int rescheduleStrategyEnumValue = JdbcSupport.getInteger(rs, "rescheduleStrategy");
                final EnumOptionData rescheduleStrategyType = LoanEnumerations.rescheduleStrategyType(rescheduleStrategyEnumValue);
                final CalendarData calendarData = null;
                final int restFrequencyEnumValue = JdbcSupport.getInteger(rs, "restFrequencyEnum");
                final EnumOptionData restFrequencyType = LoanEnumerations.interestRecalculationFrequencyType(restFrequencyEnumValue);
                final int restFrequencyInterval = JdbcSupport.getInteger(rs, "restFrequencyInterval");
                final Integer restFrequencyNthDayEnumValue = JdbcSupport.getInteger(rs, "restFrequencyNthDayEnum");
                final boolean advancePaymentInterestForExactDaysInPeriod = rs.getBoolean("advancePaymentInterestForExactDaysInPeriod");
                EnumOptionData restFrequencyNthDayEnum = null;
                if (restFrequencyNthDayEnumValue != null) {
                    restFrequencyNthDayEnum = LoanEnumerations.interestRecalculationCompoundingNthDayType(restFrequencyNthDayEnumValue);
                }
                final Integer restFrequencyWeekDayEnumValue = JdbcSupport.getInteger(rs, "restFrequencyWeekDayEnum");
                EnumOptionData restFrequencyWeekDayEnum = null;
                if (restFrequencyWeekDayEnumValue != null) {
                    restFrequencyWeekDayEnum = LoanEnumerations
                            .interestRecalculationCompoundingDayOfWeekType(restFrequencyWeekDayEnumValue);
                }
                final Integer restFrequencyOnDay = JdbcSupport.getInteger(rs, "restFrequencyOnDay");
                final CalendarData compoundingCalendarData = null;
                final Integer compoundingFrequencyEnumValue = JdbcSupport.getInteger(rs, "compoundingFrequencyEnum");
                EnumOptionData compoundingFrequencyType = null;
                if (compoundingFrequencyEnumValue != null) {
                    compoundingFrequencyType = LoanEnumerations.interestRecalculationFrequencyType(compoundingFrequencyEnumValue);
                }
                final Integer compoundingInterval = JdbcSupport.getInteger(rs, "compoundingInterval");
                final Integer compoundingFrequencyNthDayEnumValue = JdbcSupport.getInteger(rs, "compoundingFrequencyNthDayEnum");
                EnumOptionData compoundingFrequencyNthDayEnum = null;
                if (compoundingFrequencyNthDayEnumValue != null) {
                    compoundingFrequencyNthDayEnum = LoanEnumerations
                            .interestRecalculationCompoundingNthDayType(compoundingFrequencyNthDayEnumValue);
                }
                final Integer compoundingFrequencyWeekDayEnumValue = JdbcSupport.getInteger(rs, "compoundingFrequencyWeekDayEnum");
                EnumOptionData compoundingFrequencyWeekDayEnum = null;
                if (compoundingFrequencyWeekDayEnumValue != null) {
                    compoundingFrequencyWeekDayEnum = LoanEnumerations
                            .interestRecalculationCompoundingDayOfWeekType(compoundingFrequencyWeekDayEnumValue);
                }
                final Integer compoundingFrequencyOnDay = JdbcSupport.getInteger(rs, "compoundingFrequencyOnDay");

                final Boolean isCompoundingToBePostedAsTransaction = rs.getBoolean("isCompoundingToBePostedAsTransaction");
                final Boolean allowCompoundingOnEod = rs.getBoolean("allowCompoundingOnEod");
                interestRecalculationData = new LoanInterestRecalculationData(lprId, productId, interestRecalculationCompoundingType,
                        rescheduleStrategyType, calendarData, restFrequencyType, restFrequencyInterval, restFrequencyNthDayEnum,
                        restFrequencyWeekDayEnum, restFrequencyOnDay, compoundingCalendarData, compoundingFrequencyType,
                        compoundingInterval, compoundingFrequencyNthDayEnum, compoundingFrequencyWeekDayEnum, compoundingFrequencyOnDay,
                        isCompoundingToBePostedAsTransaction, allowCompoundingOnEod, advancePaymentInterestForExactDaysInPeriod);
            }

            final boolean canUseForTopup = rs.getBoolean("canUseForTopup");
            final boolean isTopup = rs.getBoolean("isTopup");
            final Long closureLoanId = rs.getLong("closureLoanId");
            final String closureLoanAccountNo = rs.getString("closureLoanAccountNo");
            final BigDecimal topupAmount = rs.getBigDecimal("topupAmount");

            final Boolean isBnplLoan = rs.getBoolean("isBnplLoan");
            final Boolean residualAutoCloseEnabled = rs.getBoolean("residualAutoCloseEnabled");
            final BigDecimal residualClosureThreshold = rs.getBigDecimal("residualClosureThreshold");
            final Boolean requiresEquityContribution = rs.getBoolean("requiresEquityContribution");
            final BigDecimal equityContributionLoanPercentage = rs.getBigDecimal("equityContributionLoanPercentage");
            final Long loanDecisionStateId = JdbcSupport.getLong(rs, "loanDecisionState");
            final Long nextLoanIcReviewDecisionStateId = JdbcSupport.getLong(rs, "nextLoanIcReviewDecisionState");
            EnumOptionData loanDecisionStateEnumData = null;
            if (loanDecisionStateId != null) {
                loanDecisionStateEnumData = LoanEnumerations.loanDecisionState(loanDecisionStateId.intValue());
            }

            EnumOptionData nextLoanIcReviewDecisionStateEnumData = null;
            if (nextLoanIcReviewDecisionStateId != null) {
                nextLoanIcReviewDecisionStateEnumData = LoanEnumerations.loanDecisionState(nextLoanIcReviewDecisionStateId.intValue());
            }

            final LocalDate expectedDisburseDate = JdbcSupport.getLocalDate(rs, "expectedDisburseDate");
            final BigDecimal expectedNetDisbursalAmount = rs.getBigDecimal("expectedNetDisbursalAmount");
            final Long paymentTypeId = JdbcSupport.getLong(rs, "paymentType");

            PaymentTypeData paymentType = null;
            if (paymentTypeId != null && paymentTypeId != 0L) {
                paymentType = PaymentTypeData.instance(paymentTypeId, rs.getString("paymentTypeName"),
                        rs.getString("paymentTypeDescription"), rs.getBoolean("paymentTypeIsCashPayment"),
                        rs.getBoolean("paymentTypeIsMobileMoney"), rs.getLong("paymentTypePosition"));
            }

            LoanAccountData loanAccountData = LoanAccountData.basicLoanDetails(id, accountNo, status, externalId, clientId, clientAccountNo,
                    clientName, clientOfficeId, groupData, loanType, loanProductId, loanProductName, loanProductDescription,
                    isLoanProductLinkedToFloatingRate, fundId, fundName, loanPurposeId, loanPurposeName, loanOfficerId, loanOfficerName,
                    currencyData, proposedPrincipal, principal, approvedPrincipal, netDisbursalAmount, totalOverpaid, inArrearsTolerance,
                    termFrequency, termPeriodFrequencyType, numberOfRepayments, repaymentEvery, repaymentFrequencyType, null, null,
                    transactionStrategyId, transactionStrategyName, amortizationType, interestRatePerPeriod, interestRateFrequencyType,
                    annualInterestRate, interestType, isFloatingInterestRate, interestRateDifferential, interestCalculationPeriodType,
                    allowPartialPeriodInterestCalcualtion, expectedFirstRepaymentOnDate, graceOnPrincipalPayment,
                    recurringMoratoriumOnPrincipalPeriods, graceOnInterestPayment, graceOnInterestCharged, interestChargedFromDate,
                    timeline, loanSummary, feeChargesDueAtDisbursementCharged, syncDisbursementWithMeeting, loanCounter, loanProductCounter,
                    multiDisburseLoan, canDefineInstallmentAmount, fixedEmiAmount, outstandingLoanBalance, inArrears, graceOnArrearsAgeing,
                    isNPA, daysInMonthType, daysInYearType, isInterestRecalculationEnabled, interestRecalculationData,
                    createStandingInstructionAtDisbursement, isvariableInstallmentsAllowed, minimumGap, maximumGap, loanSubStatus,
                    canUseForTopup, isTopup, closureLoanId, closureLoanAccountNo, topupAmount, isEqualAmortization, null,
                    rs.getBoolean("enableThirdPartyDisbursement"), null, false, fixedPrincipalPercentagePerInstallment);
            loanAccountData.setBnplLoan(isBnplLoan);
            loanAccountData.setResidualClosureConfiguration(residualAutoCloseEnabled, residualClosureThreshold);
            loanAccountData.setThirdPartyDisbursementProvider(rs.getString("thirdPartyDisbursementProvider"));
            loanAccountData.setRequiresEquityContribution(requiresEquityContribution);
            loanAccountData.setEquityContributionLoanPercentage(equityContributionLoanPercentage);
            loanAccountData.setFirstInstallmentPrincipal(rs.getBigDecimal("firstInstallmentPrincipal"));
            loanAccountData.setFirstInstallmentAsPercentage(
                    rs.getObject("firstInstallmentAsPercentage") == null ? null : rs.getBoolean("firstInstallmentAsPercentage"));
            loanAccountData.setTranchePrincipalPercentages(rs.getString("tranchePrincipalPercentages"));
            loanAccountData.setPreviousTrancheRepaidPercentage(rs.getBigDecimal("previousTrancheRepaidPercentage"));
            loanAccountData.setPreviousTrancheThresholdAsPercentage(
                    rs.getObject("previousTrancheThresholdAsPercentage") == null ? null
                            : rs.getBoolean("previousTrancheThresholdAsPercentage"));
            loanAccountData.setDepartment(department);
            loanAccountData.setLoanDecisionState(loanDecisionStateEnumData);
            loanAccountData.setNextLoanIcReviewDecisionState(nextLoanIcReviewDecisionStateEnumData);
            loanAccountData.setDescription(description);
            loanAccountData.setKivaId(kivaId);
            loanAccountData.setKivaUUId(kivaUUId);
            loanAccountData.setApprovedICReview(approvedICReview);
            loanAccountData.setAllowableDscr(allowableDscr);
            loanAccountData.setLoanWithAnotherInstitutionAmount(loanWithAnotherInstitutionAmount);
            loanAccountData.setClientLegalForm(clientLegalForm);
            loanAccountData.setClientUid(clientUid);
            loanAccountData.setPaymentType(paymentType);
            loanAccountData.setExpectedDisburseDate(expectedDisburseDate);
            loanAccountData.setExpectedNetDisbursalAmount(expectedNetDisbursalAmount);
            loanAccountData.setThirdPartyDisbursementProvider(rs.getString("thirdPartyDisbursementProvider"));
            loanAccountData.setEnableThirdPartyDisbursement(rs.getBoolean("enableThirdPartyDisbursement"));
            loanAccountData.setMigrated(rs.getBoolean("loanMigrated"));
            loanAccountData.setMigratedOnDate(JdbcSupport.getLocalDate(rs, "loanMigratedOnDate"));
            loanAccountData.setMigratedFromOfficeId(JdbcSupport.getLong(rs, "loanMigratedFromOfficeId"));
            loanAccountData.setMigratedFromOfficeName(rs.getString("loanMigratedFromOfficeName"));
            return loanAccountData;
        }
    }

    private static final class MusoniOverdueLoanScheduleMapper implements RowMapper<OverdueLoanScheduleData> {

        public String schema() {
            return " ls.loan_id as loanId, ls.installment as period, ls.fromdate as fromDate, ls.duedate as dueDate, ls.obligations_met_on_date as obligationsMetOnDate, ls.completed_derived as complete,"
                    + " ls.principal_amount as principalDue, ls.principal_completed_derived as principalPaid, ls.principal_writtenoff_derived as principalWrittenOff, "
                    + " ls.interest_amount as interestDue, ls.interest_completed_derived as interestPaid, ls.interest_waived_derived as interestWaived, ls.interest_writtenoff_derived as interestWrittenOff, ls.interest_cancelled_derived as interestCancelled, "
                    + " ls.fee_charges_amount as feeChargesDue, ls.fee_charges_completed_derived as feeChargesPaid, ls.fee_charges_waived_derived as feeChargesWaived, ls.fee_charges_writtenoff_derived as feeChargesWrittenOff, "
                    + " ls.penalty_charges_amount as penaltyChargesDue, ls.penalty_charges_completed_derived as penaltyChargesPaid, ls.penalty_charges_waived_derived as penaltyChargesWaived, ls.penalty_charges_writtenoff_derived as penaltyChargesWrittenOff, "
                    + " ls.total_paid_in_advance_derived as totalPaidInAdvanceForPeriod, ls.total_paid_late_derived as totalPaidLateForPeriod, "
                    + " mc.amount,mc.id as chargeId, mc.max_occurrence as maxOccurrence" + " from m_loan_repayment_schedule ls "
                    + " inner join m_loan ml on ml.id = ls.loan_id "
                    + " join m_product_loan_charge plc on plc.product_loan_id = ml.product_id "
                    + " join m_charge mc on mc.id = plc.charge_id ";

        }

        @Override
        public OverdueLoanScheduleData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long chargeId = rs.getLong("chargeId");
            final Long loanId = rs.getLong("loanId");
            final BigDecimal amount = rs.getBigDecimal("amount");
            final String dateFormat = "yyyy-MM-dd";
            final String dueDate = rs.getString("dueDate");
            final String locale = "en_GB";

            final BigDecimal principalDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalDue");
            final BigDecimal principalPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalPaid");
            final BigDecimal principalWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalWrittenOff");

            final BigDecimal principalOutstanding = principalDue.subtract(principalPaid).subtract(principalWrittenOff);

            final BigDecimal interestExpectedDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestDue");
            final BigDecimal interestPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestPaid");
            final BigDecimal interestWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWaived");
            final BigDecimal interestWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWrittenOff");
            final BigDecimal interestCancelled = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestCancelled");

            final BigDecimal interestActualDue = interestExpectedDue.subtract(interestWaived).subtract(interestWrittenOff)
                    .subtract(interestCancelled);
            final BigDecimal interestOutstanding = interestActualDue.subtract(interestPaid);

            final Integer installmentNumber = JdbcSupport.getIntegerDefaultToNullIfZero(rs, "period");
            final Integer maxOccurrenceTillChargeApplies = JdbcSupport.getIntegerDefaultToNullIfZero(rs, "maxOccurrence");

            return new OverdueLoanScheduleData(loanId, chargeId, dueDate, amount, dateFormat, locale, principalOutstanding,
                    interestOutstanding, installmentNumber, maxOccurrenceTillChargeApplies);
        }
    }

    private static final class DisbursementChargeAmounts {

        private final int chargeCount;
        private final BigDecimal amount;
        private final BigDecimal amountPaid;
        private final BigDecimal amountWaived;
        private final BigDecimal amountWrittenOff;
        private final BigDecimal amountOutstanding;

        private DisbursementChargeAmounts(final int chargeCount, final BigDecimal amount, final BigDecimal amountPaid,
                final BigDecimal amountWaived, final BigDecimal amountWrittenOff, final BigDecimal amountOutstanding) {
            this.chargeCount = chargeCount;
            this.amount = defaultToZero(amount);
            this.amountPaid = defaultToZero(amountPaid);
            this.amountWaived = defaultToZero(amountWaived);
            this.amountWrittenOff = defaultToZero(amountWrittenOff);
            this.amountOutstanding = defaultToZero(amountOutstanding);
        }

        static DisbursementChargeAmounts empty() {
            return new DisbursementChargeAmounts(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        }

        boolean matches(final BigDecimal chargeAmount) {
            return this.chargeCount > 0 && this.amount.compareTo(defaultToZero(chargeAmount)) == 0;
        }

        private static BigDecimal defaultToZero(final BigDecimal value) {
            return value == null ? BigDecimal.ZERO : value;
        }
    }

    private static final class LoanScheduleResultSetExtractor implements ResultSetExtractor<LoanScheduleData> {

        private final CurrencyData currency;
        private final DisbursementData disbursement;
        private final BigDecimal totalFeeChargesDueAtDisbursement;
        private final Collection<DisbursementData> disbursementData;
        private LocalDate lastDueDate;
        private BigDecimal outstandingLoanPrincipalBalance;
        private boolean excludePastUndisbursed;
        private final BigDecimal totalPaidFeeCharges;
        private final DisbursementChargeAmounts disbursementChargeAmounts;

        LoanScheduleResultSetExtractor(final RepaymentScheduleRelatedLoanData repaymentScheduleRelatedLoanData,
                Collection<DisbursementData> disbursementData, boolean isInterestRecalculationEnabled, BigDecimal totalPaidFeeCharges,
                DisbursementChargeAmounts disbursementChargeAmounts) {
            this.currency = repaymentScheduleRelatedLoanData.getCurrency();
            this.disbursement = repaymentScheduleRelatedLoanData.disbursementData();
            this.totalFeeChargesDueAtDisbursement = repaymentScheduleRelatedLoanData.getTotalFeeChargesAtDisbursement();
            this.lastDueDate = this.disbursement.disbursementDate();
            this.outstandingLoanPrincipalBalance = this.disbursement.amount();
            this.disbursementData = disbursementData;
            this.excludePastUndisbursed = isInterestRecalculationEnabled;
            this.totalPaidFeeCharges = totalPaidFeeCharges;
            this.disbursementChargeAmounts = disbursementChargeAmounts == null ? DisbursementChargeAmounts.empty()
                    : disbursementChargeAmounts;
        }

        private LoanSchedulePeriodData disbursementOnlyPeriod(final LocalDate disbursementDate, final BigDecimal principalDisbursed,
                final BigDecimal feeChargesDueAtTimeOfDisbursement, final boolean isDisbursed) {
            if (isDisbursed && this.disbursementChargeAmounts.matches(feeChargesDueAtTimeOfDisbursement)) {
                return LoanSchedulePeriodData.disbursementOnlyPeriod(disbursementDate, principalDisbursed,
                        feeChargesDueAtTimeOfDisbursement, this.disbursementChargeAmounts.amountPaid,
                        this.disbursementChargeAmounts.amountWaived, this.disbursementChargeAmounts.amountWrittenOff,
                        this.disbursementChargeAmounts.amountOutstanding);
            }
            return LoanSchedulePeriodData.disbursementOnlyPeriod(disbursementDate, principalDisbursed, feeChargesDueAtTimeOfDisbursement,
                    isDisbursed);
        }

        /**
         * Disbursement detail rows can store net disbursal, zero, or null principal (common after
         * insurance-at-disbursement adjustments / schedule repairs) while the repayment schedule still amortizes
         * approved principal. For single-disbursement loans, prefer the schedule principal whenever the detail
         * principal is missing or understated so the running loan-balance column does not go negative.
         */
        private BigDecimal principalForLoanBalanceTracking(final DisbursementData data) {
            final BigDecimal schedulePrincipal = this.disbursement.amount() == null ? BigDecimal.ZERO : this.disbursement.amount();
            if (this.disbursementData.size() != 1) {
                return data == null || data.amount() == null ? BigDecimal.ZERO : data.amount();
            }
            if (data == null || data.amount() == null) {
                return schedulePrincipal;
            }
            final BigDecimal disbursementDetailPrincipal = data.amount();
            if (schedulePrincipal.compareTo(disbursementDetailPrincipal) > 0) {
                return schedulePrincipal;
            }
            return disbursementDetailPrincipal;
        }

        private void applySingleDisbursementPrincipalIfMissing(final Integer period, final Collection<LoanSchedulePeriodData> periods) {
            if (this.disbursementData.size() != 1 || this.outstandingLoanPrincipalBalance.compareTo(BigDecimal.ZERO) != 0) {
                return;
            }
            if (period != null && period > 1) {
                return;
            }
            final DisbursementData onlyDisbursement = this.disbursementData.iterator().next();
            if (!onlyDisbursement.isDisbursed()) {
                return;
            }
            final BigDecimal trackedPrincipal = principalForLoanBalanceTracking(onlyDisbursement);
            if (trackedPrincipal.compareTo(BigDecimal.ZERO) > 0) {
                this.outstandingLoanPrincipalBalance = trackedPrincipal;
                if (periods.isEmpty()) {
                    final LoanSchedulePeriodData disbursementPeriod = disbursementOnlyPeriod(onlyDisbursement.disbursementDate(),
                            trackedPrincipal, this.totalFeeChargesDueAtDisbursement, onlyDisbursement.isDisbursed());
                    periods.add(disbursementPeriod);
                }
            }
        }

        public String schema() {

            return " ls.loan_id as loanId, ls.installment as period, ls.fromdate as fromDate, ls.duedate as dueDate, ls.obligations_met_on_date as obligationsMetOnDate, ls.completed_derived as complete,"
                    + " ls.principal_amount as principalDue, ls.principal_completed_derived as principalPaid, ls.principal_writtenoff_derived as principalWrittenOff, "
                    + " ls.interest_amount as interestDue, ls.interest_completed_derived as interestPaid, ls.interest_waived_derived as interestWaived, ls.interest_writtenoff_derived as interestWrittenOff, ls.interest_cancelled_derived as interestCancelled, "
                    + " ls.fee_charges_amount as feeChargesDue, ls.fee_charges_completed_derived as feeChargesPaid, ls.fee_charges_waived_derived as feeChargesWaived, ls.fee_charges_writtenoff_derived as feeChargesWrittenOff, "
                    + " ls.penalty_charges_amount as penaltyChargesDue, ls.penalty_charges_completed_derived as penaltyChargesPaid, ls.penalty_charges_waived_derived as penaltyChargesWaived, ls.penalty_charges_writtenoff_derived as penaltyChargesWrittenOff, "
                    + " ls.total_paid_in_advance_derived as totalPaidInAdvanceForPeriod, ls.total_paid_late_derived as totalPaidLateForPeriod "
                    + " from m_loan_repayment_schedule ls ";
        }

        @Override
        public LoanScheduleData extractData(final ResultSet rs) throws SQLException, DataAccessException {
            BigDecimal waivedChargeAmount = BigDecimal.ZERO;
            for (DisbursementData disbursementDetail : disbursementData) {
                waivedChargeAmount = waivedChargeAmount.add(disbursementDetail.getWaivedChargeAmount());
            }
            final LoanSchedulePeriodData disbursementPeriod = disbursementOnlyPeriod(this.disbursement.disbursementDate(),
                    this.disbursement.amount(), this.totalFeeChargesDueAtDisbursement, this.disbursement.isDisbursed());

            final Collection<LoanSchedulePeriodData> periods = new ArrayList<>();
            final MonetaryCurrency monCurrency = new MonetaryCurrency(this.currency.code(), this.currency.decimalPlaces(),
                    this.currency.currencyInMultiplesOf());
            BigDecimal totalPrincipalDisbursed = BigDecimal.ZERO;
            BigDecimal disbursementChargeAmount = this.totalFeeChargesDueAtDisbursement;
            if (disbursementData.isEmpty()) {
                periods.add(disbursementPeriod);
                totalPrincipalDisbursed = Money.of(monCurrency, this.disbursement.amount()).getAmount();
            } else {
                if (!this.disbursement.isDisbursed()) {
                    excludePastUndisbursed = false;
                }
                for (DisbursementData data : disbursementData) {
                    if (data.getChargeAmount() != null) {
                        disbursementChargeAmount = disbursementChargeAmount.subtract(data.getChargeAmount());
                    }
                }
                this.outstandingLoanPrincipalBalance = BigDecimal.ZERO;
            }

            Money totalPrincipalExpected = Money.zero(monCurrency);
            Money totalPrincipalPaid = Money.zero(monCurrency);
            Money totalInterestCharged = Money.zero(monCurrency);
            Money totalFeeChargesCharged = Money.zero(monCurrency);
            Money totalPenaltyChargesCharged = Money.zero(monCurrency);
            Money totalWaived = Money.zero(monCurrency);
            Money totalWrittenOff = Money.zero(monCurrency);
            Money totalRepaymentExpected = Money.zero(monCurrency);
            Money totalRepayment = Money.zero(monCurrency);
            Money totalPaidInAdvance = Money.zero(monCurrency);
            Money totalPaidLate = Money.zero(monCurrency);
            Money totalOutstanding = Money.zero(monCurrency);

            // update totals with details of fees charged during disbursement
            totalFeeChargesCharged = totalFeeChargesCharged.plus(disbursementPeriod.feeChargesDue());
            totalWaived = totalWaived.plus(disbursementPeriod.feeChargesWaived());
            totalWrittenOff = totalWrittenOff.plus(disbursementPeriod.feeChargesWrittenOff());
            totalRepaymentExpected = totalRepaymentExpected.plus(disbursementPeriod.totalDueForPeriod());
            totalRepayment = totalRepayment.plus(disbursementPeriod.feeChargesPaid());
            totalOutstanding = totalOutstanding.plus(disbursementPeriod.feeChargesOutstanding());

            Integer loanTermInDays = 0;
            while (rs.next()) {

                final Long loanId = rs.getLong("loanId");
                final Integer period = JdbcSupport.getInteger(rs, "period");
                LocalDate fromDate = JdbcSupport.getLocalDate(rs, "fromDate");
                final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "dueDate");
                final LocalDate obligationsMetOnDate = JdbcSupport.getLocalDate(rs, "obligationsMetOnDate");
                final boolean complete = rs.getBoolean("complete");
                BigDecimal principal = BigDecimal.ZERO;
                for (final DisbursementData data : disbursementData) {
                    if (fromDate.equals(this.disbursement.disbursementDate()) && data.disbursementDate().equals(fromDate)) {
                        principal = principal.add(data.amount());
                        LoanSchedulePeriodData periodData = null;
                        if (data.getChargeAmount() == null) {
                            periodData = disbursementOnlyPeriod(data.disbursementDate(), data.amount(), disbursementChargeAmount,
                                    data.isDisbursed());
                        } else {
                            periodData = disbursementOnlyPeriod(data.disbursementDate(), data.amount(),
                                    disbursementChargeAmount.add(data.getChargeAmount()).subtract(waivedChargeAmount), data.isDisbursed());
                        }
                        periods.add(periodData);
                        this.outstandingLoanPrincipalBalance = this.outstandingLoanPrincipalBalance
                                .add(principalForLoanBalanceTracking(data));
                    } else if (data.isDueForDisbursement(fromDate, dueDate)) {
                        if (!excludePastUndisbursed || data.isDisbursed()
                                || !data.disbursementDate().isBefore(DateUtils.getBusinessLocalDate())) {
                            principal = principal.add(data.amount());
                            LoanSchedulePeriodData periodData;
                            if (data.getChargeAmount() == null) {
                                periodData = disbursementOnlyPeriod(data.disbursementDate(), data.amount(), BigDecimal.ZERO,
                                        data.isDisbursed());
                            } else {
                                periodData = disbursementOnlyPeriod(data.disbursementDate(), data.amount(), data.getChargeAmount(),
                                        data.isDisbursed());
                            }
                            periods.add(periodData);
                            this.outstandingLoanPrincipalBalance = this.outstandingLoanPrincipalBalance
                                    .add(principalForLoanBalanceTracking(data));
                        }
                    }
                }
                // Single-disburse loans can miss the date match after schedule repairs (or when
                // detail principal is zero), leaving Balance of Loan as a cumulative negative.
                applySingleDisbursementPrincipalIfMissing(period, periods);
                totalPrincipalDisbursed = totalPrincipalDisbursed.add(principal);

                Integer daysInPeriod = 0;
                if (fromDate != null) {
                    daysInPeriod = Math.toIntExact(ChronoUnit.DAYS.between(fromDate, dueDate));
                    loanTermInDays = loanTermInDays + daysInPeriod;
                }

                final BigDecimal principalDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalDue");
                totalPrincipalExpected = totalPrincipalExpected.plus(principalDue);
                final BigDecimal principalPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalPaid");
                totalPrincipalPaid = totalPrincipalPaid.plus(principalPaid);
                final BigDecimal principalWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalWrittenOff");

                final BigDecimal principalOutstanding = principalDue.subtract(principalPaid).subtract(principalWrittenOff);

                final BigDecimal interestExpectedDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestDue");
                totalInterestCharged = totalInterestCharged.plus(interestExpectedDue);
                final BigDecimal interestPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestPaid");
                final BigDecimal interestWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWaived");
                final BigDecimal interestWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWrittenOff");
                final BigDecimal interestCancelled = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestCancelled");
                final BigDecimal totalInstallmentAmount = totalPrincipalPaid.zero().plus(principalDue).plus(interestExpectedDue)
                        .getAmount();

                final BigDecimal interestActualDue = interestExpectedDue.subtract(interestWaived).subtract(interestWrittenOff)
                        .subtract(interestCancelled);
                final BigDecimal interestOutstanding = interestActualDue.subtract(interestPaid);

                final BigDecimal feeChargesExpectedDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesDue");
                totalFeeChargesCharged = totalFeeChargesCharged.plus(feeChargesExpectedDue);
                final BigDecimal feeChargesPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesPaid");
                final BigDecimal feeChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWaived");
                final BigDecimal feeChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWrittenOff");

                final BigDecimal feeChargesActualDue = feeChargesExpectedDue.subtract(feeChargesWaived).subtract(feeChargesWrittenOff);
                final BigDecimal feeChargesOutstanding = feeChargesActualDue.subtract(feeChargesPaid);

                final BigDecimal penaltyChargesExpectedDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesDue");
                totalPenaltyChargesCharged = totalPenaltyChargesCharged.plus(penaltyChargesExpectedDue);
                final BigDecimal penaltyChargesPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesPaid");
                final BigDecimal penaltyChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWaived");
                final BigDecimal penaltyChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWrittenOff");

                final BigDecimal totalPaidInAdvanceForPeriod = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs,
                        "totalPaidInAdvanceForPeriod");
                final BigDecimal totalPaidLateForPeriod = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalPaidLateForPeriod");

                final BigDecimal penaltyChargesActualDue = penaltyChargesExpectedDue.subtract(penaltyChargesWaived)
                        .subtract(penaltyChargesWrittenOff);
                final BigDecimal penaltyChargesOutstanding = penaltyChargesActualDue.subtract(penaltyChargesPaid);

                final BigDecimal totalExpectedCostOfLoanForPeriod = interestExpectedDue.add(feeChargesExpectedDue)
                        .add(penaltyChargesExpectedDue);

                final BigDecimal totalDueForPeriod = principalDue.add(totalExpectedCostOfLoanForPeriod);
                final BigDecimal totalPaidForPeriod = principalPaid.add(interestPaid).add(feeChargesPaid).add(penaltyChargesPaid);
                final BigDecimal totalWaivedForPeriod = interestWaived.add(feeChargesWaived).add(penaltyChargesWaived);
                totalWaived = totalWaived.plus(totalWaivedForPeriod);
                final BigDecimal totalWrittenOffForPeriod = principalWrittenOff.add(interestWrittenOff).add(feeChargesWrittenOff)
                        .add(penaltyChargesWrittenOff);
                totalWrittenOff = totalWrittenOff.plus(totalWrittenOffForPeriod);
                final BigDecimal totalOutstandingForPeriod = principalOutstanding.add(interestOutstanding).add(feeChargesOutstanding)
                        .add(penaltyChargesOutstanding);

                final BigDecimal totalActualCostOfLoanForPeriod = interestActualDue.add(feeChargesActualDue).add(penaltyChargesActualDue);

                totalRepaymentExpected = totalRepaymentExpected.plus(totalDueForPeriod);
                totalRepayment = totalRepayment.plus(totalPaidForPeriod);
                totalPaidInAdvance = totalPaidInAdvance.plus(totalPaidInAdvanceForPeriod);
                totalPaidLate = totalPaidLate.plus(totalPaidLateForPeriod);
                totalOutstanding = totalOutstanding.plus(totalOutstandingForPeriod);

                if (fromDate == null) {
                    fromDate = this.lastDueDate;
                }
                BigDecimal outstandingPrincipalBalanceOfLoan = this.outstandingLoanPrincipalBalance.subtract(principalDue);
                if (outstandingPrincipalBalanceOfLoan.compareTo(BigDecimal.ZERO) < 0) {
                    outstandingPrincipalBalanceOfLoan = BigDecimal.ZERO;
                }

                // update based on current period values
                this.lastDueDate = dueDate;
                this.outstandingLoanPrincipalBalance = this.outstandingLoanPrincipalBalance.subtract(principalDue);
                if (this.outstandingLoanPrincipalBalance.compareTo(BigDecimal.ZERO) < 0) {
                    this.outstandingLoanPrincipalBalance = BigDecimal.ZERO;
                }

                final LoanSchedulePeriodData periodData = LoanSchedulePeriodData.repaymentPeriodWithPayments(loanId, period, fromDate,
                        dueDate, obligationsMetOnDate, complete, principalDue, principalPaid, principalWrittenOff, principalOutstanding,
                        outstandingPrincipalBalanceOfLoan, interestExpectedDue, interestPaid, interestWaived, interestWrittenOff,
                        interestOutstanding, feeChargesExpectedDue, feeChargesPaid, feeChargesWaived, feeChargesWrittenOff,
                        feeChargesOutstanding, penaltyChargesExpectedDue, penaltyChargesPaid, penaltyChargesWaived,
                        penaltyChargesWrittenOff, penaltyChargesOutstanding, totalDueForPeriod, totalPaidForPeriod,
                        totalPaidInAdvanceForPeriod, totalPaidLateForPeriod, totalWaivedForPeriod, totalWrittenOffForPeriod,
                        totalOutstandingForPeriod, totalActualCostOfLoanForPeriod, totalInstallmentAmount);

                periods.add(periodData);
            }

            return new LoanScheduleData(this.currency, periods, loanTermInDays, totalPrincipalDisbursed, totalPrincipalExpected.getAmount(),
                    totalPrincipalPaid.getAmount(), totalInterestCharged.getAmount(), totalFeeChargesCharged.getAmount(),
                    totalPenaltyChargesCharged.getAmount(), totalWaived.getAmount(), totalWrittenOff.getAmount(),
                    totalRepaymentExpected.getAmount(), totalRepayment.getAmount(), totalPaidInAdvance.getAmount(),
                    totalPaidLate.getAmount(), totalOutstanding.getAmount());
        }

    }

    private static final class LoanTransactionsMapper implements RowMapper<LoanTransactionData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanTransactionsMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String loanPaymentsSchema() {

            return " tr.id as id, " + " CASE "
                    + "     WHEN mlt.id IS not null and tr.transaction_type_enum = 1 and mlt.topup_amount <> tr.amount " + "       then 25 "
                    + "    ELSE tr.transaction_type_enum " + " END as transactionType," + " tr.transaction_date as "
                    + sqlGenerator.escape("date") + ", tr.amount as total, "
                    + " tr.principal_portion_derived as principal, tr.loan_id as accountId, l.external_id as loanExternalId, tr.interest_portion_derived as interest, "
                    + " tr.fee_charges_portion_derived as fees, tr.penalty_charges_portion_derived as penalties, "
                    + " tr.overpayment_portion_derived as overpayment, tr.outstanding_loan_balance_derived as outstandingLoanBalance, "
                    + " tr.unrecognized_income_portion as unrecognizedIncome,"
                    + " tr.original_transaction_id as originalTransactionId, tr.is_reversal as reversalTransaction, tr.is_reversed as reversed, tr.correction_date as correctionDate, "
                    + " tr.submitted_on_date as submittedOnDate,tr.created_on_utc as createdDate, "
                    + " tr.manually_adjusted_or_reversed as manuallyReversed, mo.id officeId,au.id userId, au.username as createdByUsername, mc.id clientId,"
                    + " pd.payment_type_id as paymentType,pd.account_number as accountNumber,pd.check_number as checkNumber, "
                    + " pd.receipt_number as receiptNumber, pd.bank_number as bankNumber,pd.routing_code as routingCode, pd.mfi_code as mfiCode, l.net_disbursal_amount as netDisbursalAmount,"
                    + " l.currency_code as currencyCode, l.currency_digits as currencyDigits, l.currency_multiplesof as inMultiplesOf, rc."
                    + sqlGenerator.escape("name") + " as currencyName,lp.id productId,tr.office_id officeId, "
                    + " rc.display_symbol as currencyDisplaySymbol, rc.internationalized_name_code as currencyNameCode, "
                    + " pt.value as paymentTypeName, tr.external_id as externalId, tr.office_id as officeId, office.name as officeName, "
                    + " fromtran.id as fromTransferId, fromtran.is_reversed as fromTransferReversed,"
                    + " fromtran.transaction_date as fromTransferDate, fromtran.amount as fromTransferAmount,"
                    + " fromtran.description as fromTransferDescription,"
                    + " totran.id as toTransferId, totran.is_reversed as toTransferReversed,"
                    + " totran.transaction_date as toTransferDate, totran.amount as toTransferAmount,"
                    + " totran.description as toTransferDescription " + " from m_loan l join m_loan_transaction tr on tr.loan_id = l.id"
                    + "  left join m_product_loan lp on lp.id = l.product_id " + "  left join m_office mo on mo.id=tr.office_id "
                    + "  left join m_client mc on mc.id = l.client_id " + "  left join m_appuser au on au.id=tr.created_by"
                    + " left join m_currency rc on rc." + sqlGenerator.escape("code") + " = l.currency_code "
                    + " left JOIN m_payment_detail pd ON tr.payment_detail_id = pd.id"
                    + " left join m_payment_type pt on pd.payment_type_id = pt.id" + " left join m_office office on office.id=tr.office_id"
                    + " left join m_account_transfer_transaction fromtran on fromtran.from_loan_transaction_id = tr.id "
                    + " left join m_account_transfer_transaction totran on totran.to_loan_transaction_id = tr.id left join m_loan_topup mlt  on mlt.loan_id = tr.loan_id ";
        }

        @Override
        public LoanTransactionData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {

            final String currencyCode = rs.getString("currencyCode");
            final String currencyName = rs.getString("currencyName");
            final String currencyNameCode = rs.getString("currencyNameCode");
            final String currencyDisplaySymbol = rs.getString("currencyDisplaySymbol");
            final Integer currencyDigits = JdbcSupport.getInteger(rs, "currencyDigits");
            final Integer inMultiplesOf = JdbcSupport.getInteger(rs, "inMultiplesOf");
            final CurrencyData currencyData = new CurrencyData(currencyCode, currencyName, currencyDigits, inMultiplesOf,
                    currencyDisplaySymbol, currencyNameCode);

            final Long id = rs.getLong("id");
            final Long accountId = rs.getLong("accountId");
            final String loanExternalId = rs.getString("loanExternalId");
            final Long officeId = rs.getLong("officeId");
            final String officeName = rs.getString("officeName");
            final String createdByUsername = rs.getString("createdByUsername");
            final Integer transactionTypeInt = JdbcSupport.getInteger(rs, "transactionType");
            final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(transactionTypeInt);
            final boolean manuallyReversed = rs.getBoolean("manuallyReversed");

            PaymentDetailData paymentDetailData = null;

            if (transactionType.isPaymentOrReceipt()) {
                final Long paymentTypeId = JdbcSupport.getLong(rs, "paymentType");
                if (paymentTypeId != null) {
                    final String typeName = rs.getString("paymentTypeName");
                    final PaymentTypeData paymentType = PaymentTypeData.instance(paymentTypeId, typeName);
                    final String accountNumber = rs.getString("accountNumber");
                    final String checkNumber = rs.getString("checkNumber");
                    final String routingCode = rs.getString("routingCode");
                    final String receiptNumber = rs.getString("receiptNumber");
                    final String bankNumber = rs.getString("bankNumber");
                    final String mfiCode = rs.getString("mfiCode");
                    paymentDetailData = new PaymentDetailData(id, paymentType, accountNumber, checkNumber, routingCode, receiptNumber,
                            bankNumber, mfiCode);
                }
            }
            final LocalDate date = JdbcSupport.getLocalDate(rs, "date");
            final LocalDate submittedOnDate = JdbcSupport.getLocalDate(rs, "submittedOnDate");
            final LocalDateTime createDate = JdbcSupport.getLocalDateTime(rs, "createdDate");
            final BigDecimal totalAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "total");
            final BigDecimal principalPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principal");
            final BigDecimal interestPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interest");
            final BigDecimal feeChargesPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "fees");
            final BigDecimal penaltyChargesPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penalties");
            final BigDecimal overPaymentPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "overpayment");
            final BigDecimal unrecognizedIncomePortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "unrecognizedIncome");
            final BigDecimal outstandingLoanBalance = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "outstandingLoanBalance");
            final String externalId = rs.getString("externalId");
            final Long originalTransactionId = JdbcSupport.getLong(rs, "originalTransactionId");
            final boolean reversalTransaction = rs.getBoolean("reversalTransaction");
            final boolean reversed = rs.getBoolean("reversed");
            final LocalDate correctionDate = JdbcSupport.getLocalDate(rs, "correctionDate");

            final BigDecimal netDisbursalAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "netDisbursalAmount");

            AccountTransferData transfer = null;
            final Long fromTransferId = JdbcSupport.getLong(rs, "fromTransferId");
            final Long toTransferId = JdbcSupport.getLong(rs, "toTransferId");
            if (fromTransferId != null) {
                final LocalDate fromTransferDate = JdbcSupport.getLocalDate(rs, "fromTransferDate");
                final BigDecimal fromTransferAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "fromTransferAmount");
                final boolean fromTransferReversed = rs.getBoolean("fromTransferReversed");
                final String fromTransferDescription = rs.getString("fromTransferDescription");

                transfer = AccountTransferData.transferBasicDetails(fromTransferId, currencyData, fromTransferAmount, fromTransferDate,
                        fromTransferDescription, fromTransferReversed);
            } else if (toTransferId != null) {
                final LocalDate toTransferDate = JdbcSupport.getLocalDate(rs, "toTransferDate");
                final BigDecimal toTransferAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "toTransferAmount");
                final boolean toTransferReversed = rs.getBoolean("toTransferReversed");
                final String toTransferDescription = rs.getString("toTransferDescription");

                transfer = AccountTransferData.transferBasicDetails(toTransferId, currencyData, toTransferAmount, toTransferDate,
                        toTransferDescription, toTransferReversed);
            }
            LoanTransactionData loanTransactionData = new LoanTransactionData(id, officeId, officeName, transactionType, paymentDetailData,
                    currencyData, date, totalAmount, netDisbursalAmount, principalPortion, interestPortion, feeChargesPortion,
                    penaltyChargesPortion, overPaymentPortion, unrecognizedIncomePortion, externalId, transfer, null,
                    outstandingLoanBalance, submittedOnDate, manuallyReversed, createDate, accountId);
            loanTransactionData.setLoanExternalId(loanExternalId);
            loanTransactionData.setCreatedByUsername(createdByUsername);
            loanTransactionData.setOriginalTransactionId(originalTransactionId);
            loanTransactionData.setReversalTransaction(reversalTransaction);
            loanTransactionData.setReversed(reversed);
            loanTransactionData.setCorrectionDate(correctionDate);
            return loanTransactionData;
        }
    }

    @Override
    public LoanAccountData retrieveLoanProductDetailsTemplate(final Long productId, final Long clientId, final Long groupId) {

        this.context.authenticatedUser();

        final LoanProductData loanProduct = this.loanProductReadPlatformService.retrieveLoanProduct(productId);
        final Collection<EnumOptionData> loanTermFrequencyTypeOptions = this.loanDropdownReadPlatformService
                .retrieveLoanTermFrequencyTypeOptions();
        final Collection<EnumOptionData> repaymentFrequencyTypeOptions = this.loanDropdownReadPlatformService
                .retrieveRepaymentFrequencyTypeOptions();
        final Collection<EnumOptionData> repaymentFrequencyNthDayTypeOptions = this.loanDropdownReadPlatformService
                .retrieveRepaymentFrequencyOptionsForNthDayOfMonth();
        final Collection<EnumOptionData> repaymentFrequencyDaysOfWeekTypeOptions = this.loanDropdownReadPlatformService
                .retrieveRepaymentFrequencyOptionsForDaysOfWeek();
        final Collection<EnumOptionData> interestRateFrequencyTypeOptions = this.loanDropdownReadPlatformService
                .retrieveInterestRateFrequencyTypeOptions();
        final Collection<EnumOptionData> amortizationTypeOptions = this.loanDropdownReadPlatformService
                .retrieveLoanAmortizationTypeOptions();
        Collection<EnumOptionData> interestTypeOptions = null;
        if (loanProduct.isLinkedToFloatingInterestRates()) {
            interestTypeOptions = Arrays.asList(interestType(InterestMethod.DECLINING_BALANCE));
        } else {
            interestTypeOptions = this.loanDropdownReadPlatformService.retrieveLoanInterestTypeOptions();
        }
        final Collection<EnumOptionData> interestCalculationPeriodTypeOptions = this.loanDropdownReadPlatformService
                .retrieveLoanInterestRateCalculatedInPeriodOptions();
        final Collection<FundData> fundOptions = this.fundReadPlatformService.retrieveAllFunds();
        final Collection<TransactionProcessingStrategyData> repaymentStrategyOptions = this.loanDropdownReadPlatformService
                .retreiveTransactionProcessingStrategies();
        final Collection<CodeValueData> loanPurposeOptions = this.codeValueReadPlatformService.retrieveCodeValuesByCode("LoanPurpose");
        final Collection<CodeValueData> loanCollateralOptions = this.codeValueReadPlatformService
                .retrieveCodeValuesByCode("LoanCollateral");
        final Collection<CodeValueData> departmentOptions = this.codeValueReadPlatformService.retrieveCodeValuesByCode("Department");
        final Collection<CodeValueData> surveyLocationOptions = this.codeValueReadPlatformService
                .retrieveCodeValuesByCode("SurveyLocation");
        final Collection<CodeValueData> programOptions = this.codeValueReadPlatformService.retrieveCodeValuesByCode("Program");
        final Collection<CodeValueData> countryOptions = this.codeValueReadPlatformService.retrieveCodeValuesByCode("COUNTRY");
        final Collection<CodeValueData> cohortOptions = this.codeValueReadPlatformService.retrieveCodeValuesByCode("Cohort");
        Collection<ChargeData> chargeOptions = null;
        if (loanProduct.getMultiDisburseLoan()) {
            chargeOptions = this.chargeReadPlatformService.retrieveLoanProductApplicableCharges(productId,
                    new ChargeTimeType[] { ChargeTimeType.OVERDUE_INSTALLMENT });
        } else {
            chargeOptions = this.chargeReadPlatformService.retrieveLoanProductApplicableCharges(productId,
                    new ChargeTimeType[] { ChargeTimeType.OVERDUE_INSTALLMENT, ChargeTimeType.TRANCHE_DISBURSEMENT });
        }

        Integer loanCycleCounter = null;
        if (loanProduct.useBorrowerCycle()) {
            if (clientId == null) {
                loanCycleCounter = retriveLoanCounter(groupId, AccountType.GROUP.getValue(), loanProduct.getId());
            } else {
                loanCycleCounter = retriveLoanCounter(clientId, loanProduct.getId());
            }
        }

        Collection<LoanAccountSummaryData> activeLoanOptions = null;
        if (loanProduct.canUseForTopup() && clientId != null) {
            activeLoanOptions = this.accountDetailsReadPlatformService.retrieveClientActiveLoanAccountSummary(clientId);
        } else if (loanProduct.canUseForTopup() && groupId != null) {
            activeLoanOptions = this.accountDetailsReadPlatformService.retrieveGroupActiveLoanAccountSummary(groupId);
        }

        LoanAccountData loanAccountData = LoanAccountData.loanProductWithTemplateDefaults(loanProduct, loanTermFrequencyTypeOptions,
                repaymentFrequencyTypeOptions, repaymentFrequencyNthDayTypeOptions, repaymentFrequencyDaysOfWeekTypeOptions,
                repaymentStrategyOptions, interestRateFrequencyTypeOptions, amortizationTypeOptions, interestTypeOptions,
                interestCalculationPeriodTypeOptions, fundOptions, chargeOptions, loanPurposeOptions, loanCollateralOptions,
                loanCycleCounter, activeLoanOptions);
        loanAccountData.setBnplLoan(loanProduct.getBnplLoanProduct());
        loanAccountData.setEquityContributionLoanPercentage(loanProduct.getEquityContributionLoanPercentage());
        loanAccountData.setRequiresEquityContribution(loanProduct.getRequiresEquityContribution());
        loanAccountData.setDepartmentOptions(departmentOptions);
        loanAccountData.setSurveyLocationOptions(surveyLocationOptions);
        loanAccountData.setCohortOptions(cohortOptions);
        loanAccountData.setCountryOptions(countryOptions);
        loanAccountData.setProgramOptions(programOptions);
        loanAccountData.setEnableThirdPartyDisbursement(loanProduct.getEnableThirdPartyDisbursement());
        if (Boolean.TRUE.equals(loanProduct.getEnableThirdPartyDisbursement())) {
            loanAccountData
                    .setThirdPartyDisbursementProviderOptions(this.disbursementProviderReadPlatformService.retrieveActiveProviderCodes());
        }
        return loanAccountData;
    }

    @Override
    public LoanAccountData retrieveClientDetailsTemplate(final Long clientId) {

        this.context.authenticatedUser();

        final ClientData clientAccount = this.clientReadPlatformService.retrieveOne(clientId);
        final LocalDate expectedDisbursementDate = DateUtils.getBusinessLocalDate();

        LoanAccountData loanAccountData = LoanAccountData.clientDefaults(clientAccount.id(), clientAccount.accountNo(),
                clientAccount.displayName(), clientAccount.officeId(), expectedDisbursementDate);

        // Add third-party disbursement provider options if any product has it enabled
        final Collection<LoanProductData> loanProducts = this.loanProductReadPlatformService.retrieveAllLoanProductsForLookup(true);
        boolean hasThirdPartyDisbursement = loanProducts.stream()
                .anyMatch(product -> Boolean.TRUE.equals(product.getEnableThirdPartyDisbursement()));

        if (hasThirdPartyDisbursement) {
            loanAccountData
                    .setThirdPartyDisbursementProviderOptions(this.disbursementProviderReadPlatformService.retrieveActiveProviderCodes());
        }

        return loanAccountData;
    }

    @Override
    public LoanAccountData retrieveGroupDetailsTemplate(final Long groupId) {
        this.context.authenticatedUser();
        final GroupGeneralData groupAccount = this.groupReadPlatformService.retrieveOne(groupId);
        final LocalDate expectedDisbursementDate = DateUtils.getBusinessLocalDate();

        LoanAccountData loanAccountData = LoanAccountData.groupDefaults(groupAccount, expectedDisbursementDate);

        // Add third-party disbursement provider options if any product has it enabled
        final Collection<LoanProductData> loanProducts = this.loanProductReadPlatformService.retrieveAllLoanProductsForLookup(true);
        boolean hasThirdPartyDisbursement = loanProducts.stream()
                .anyMatch(product -> Boolean.TRUE.equals(product.getEnableThirdPartyDisbursement()));

        if (hasThirdPartyDisbursement) {
            loanAccountData
                    .setThirdPartyDisbursementProviderOptions(this.disbursementProviderReadPlatformService.retrieveActiveProviderCodes());
        }

        return loanAccountData;
    }

    @Override
    public LoanAccountData retrieveGroupAndMembersDetailsTemplate(final Long groupId) {
        GroupGeneralData groupAccount = this.groupReadPlatformService.retrieveOne(groupId);
        final LocalDate expectedDisbursementDate = DateUtils.getBusinessLocalDate();

        // get group associations
        final Collection<ClientData> membersOfGroup = this.clientReadPlatformService.retrieveActiveClientMembersOfGroup(groupId);
        if (!CollectionUtils.isEmpty(membersOfGroup)) {
            final Collection<ClientData> activeClientMembers = null;
            final Collection<CalendarData> calendarsData = null;
            final CalendarData collectionMeetingCalendar = null;
            final Collection<GroupRoleData> groupRoles = null;
            groupAccount = GroupGeneralData.withAssocations(groupAccount, membersOfGroup, activeClientMembers, groupRoles, calendarsData,
                    collectionMeetingCalendar);
        }

        LoanAccountData loanAccountData = LoanAccountData.groupDefaults(groupAccount, expectedDisbursementDate);

        // Add third-party disbursement provider options if any product has it enabled
        final Collection<LoanProductData> loanProducts = this.loanProductReadPlatformService.retrieveAllLoanProductsForLookup(true);
        boolean hasThirdPartyDisbursement = loanProducts.stream()
                .anyMatch(product -> Boolean.TRUE.equals(product.getEnableThirdPartyDisbursement()));

        if (hasThirdPartyDisbursement) {
            loanAccountData
                    .setThirdPartyDisbursementProviderOptions(this.disbursementProviderReadPlatformService.retrieveActiveProviderCodes());
        }

        return loanAccountData;
    }

    @Override
    public Collection<CalendarData> retrieveCalendars(final Long groupId) {
        Collection<CalendarData> calendarsData = new ArrayList<>();
        calendarsData.addAll(
                this.calendarReadPlatformService.retrieveParentCalendarsByEntity(groupId, CalendarEntityType.GROUPS.getValue(), null));
        calendarsData
                .addAll(this.calendarReadPlatformService.retrieveCalendarsByEntity(groupId, CalendarEntityType.GROUPS.getValue(), null));
        calendarsData = this.calendarReadPlatformService.updateWithRecurringDates(calendarsData);
        return calendarsData;
    }

    @Override
    public Collection<StaffData> retrieveAllowedLoanOfficers(final Long selectedOfficeId, final boolean staffInSelectedOfficeOnly) {
        if (selectedOfficeId == null) {
            return null;
        }

        Collection<StaffData> allowedLoanOfficers = null;

        if (staffInSelectedOfficeOnly) {
            // only bring back loan officers in selected branch/office
            allowedLoanOfficers = this.staffReadPlatformService.retrieveLoanOfficersServingOffice(selectedOfficeId);
        } else {
            // by default bring back all loan officers in selected
            // branch/office as well as loan officers in officer above
            // this office
            final boolean restrictToLoanOfficersOnly = true;
            allowedLoanOfficers = this.staffReadPlatformService.retrieveAllStaffInOfficeAndItsParentOfficeHierarchy(selectedOfficeId,
                    restrictToLoanOfficersOnly);
        }

        return allowedLoanOfficers;
    }

    @Override
    public Collection<OverdueLoanScheduleData> retrieveAllLoansWithOverdueInstallments(final Long penaltyWaitPeriod,
            final Boolean backdatePenalties, Long startLoanId, Long endLoanId) {
        final MusoniOverdueLoanScheduleMapper rm = new MusoniOverdueLoanScheduleMapper();

        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select ").append(rm.schema())
                .append(" where " + sqlGenerator.subDate(sqlGenerator.currentBusinessDate(), "?", "day") + " > ls.duedate ")
                .append(" and ls.completed_derived <> true and mc.charge_applies_to_enum =1 ")
                .append(" and ls.recalculated_interest_component <> true ")
                .append(" and mc.charge_time_enum = 9 and ml.loan_status_id = 300 ")
                .append(" and ml.id >= ? and ml.id <= ? order by ls.installment asc");

        if (backdatePenalties) {
            return this.jdbcTemplate.query(sqlBuilder.toString(), rm, penaltyWaitPeriod, startLoanId, endLoanId);
        }
        // Only apply for duedate = yesterday (so that we don't apply
        // penalties on the duedate itself)
        sqlBuilder.append(" and ls.duedate >= " + sqlGenerator.subDate(sqlGenerator.currentBusinessDate(), "(? + 1)", "day"));

        return this.jdbcTemplate.query(sqlBuilder.toString(), rm, penaltyWaitPeriod, penaltyWaitPeriod, startLoanId, endLoanId);
    }

    @Override
    public List<Long> retrieveAllLoanIdsWithOverdueInstallments(final Long penaltyWaitPeriod, final Boolean backdatePenalties,
            Long maxLoanIdInList, int pageSize) {
        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select distinct ml.id from m_loan_repayment_schedule ls ").append(" inner join m_loan ml on ml.id = ls.loan_id ")
                .append(" join m_product_loan_charge plc on plc.product_loan_id = ml.product_id ")
                .append(" join m_charge mc on mc.id = plc.charge_id ").append(" where ")
                .append(sqlGenerator.subDate(sqlGenerator.currentBusinessDate(), "?", "day")).append(" > ls.duedate ")
                .append(" and ml.id > ? ").append(" and ls.completed_derived <> true and mc.charge_applies_to_enum =1 ")
                .append(" and ls.recalculated_interest_component <> true ")
                .append(" and mc.charge_time_enum = 9 and ml.loan_status_id = 300 ").append(" order by ml.id asc limit ? ");

        try {
            return Collections.synchronizedList(this.jdbcTemplate.query(sqlBuilder.toString(), (rs, rowNum) -> rs.getLong("id"),
                    penaltyWaitPeriod, maxLoanIdInList, pageSize));
        } catch (final EmptyResultDataAccessException e) {
            return backdatePenalties ? new ArrayList<Long>() : null;
        }
    }

    @Override
    public Collection<OverdueLoanScheduleData> retrieveLoanAccountWithOverdueInstallments(final Long penaltyWaitPeriod,
            final Boolean backdatePenalties, final Long loanId) {
        final MusoniOverdueLoanScheduleMapper rm = new MusoniOverdueLoanScheduleMapper();

        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select ").append(rm.schema())
                .append(" where " + sqlGenerator.subDate(sqlGenerator.currentBusinessDate(), "?", "day") + " > ls.duedate ")
                .append(" and ls.completed_derived <> true and mc.charge_applies_to_enum =1 ")
                .append(" and ls.recalculated_interest_component <> true ").append(" and ls.loan_id = " + loanId)
                .append(" and mc.charge_time_enum = 9 and ml.loan_status_id = 300 order by ls.installment asc");

        if (backdatePenalties) {
            return this.jdbcTemplate.query(sqlBuilder.toString(), rm, penaltyWaitPeriod);
        }
        // Only apply for duedate = yesterday (so that we don't apply
        // penalties on the duedate itself)
        sqlBuilder.append(" and ls.duedate >= " + sqlGenerator.subDate(sqlGenerator.currentBusinessDate(), "(? + 1)", "day"));

        return this.jdbcTemplate.query(sqlBuilder.toString(), rm, penaltyWaitPeriod, penaltyWaitPeriod);
    }

    @SuppressWarnings("deprecation")
    @Override
    public Integer retriveLoanCounter(final Long groupId, final Integer loanType, Long productId) {
        final String sql = "Select MAX(l.loan_product_counter) from m_loan l where l.group_id = ?  and l.loan_type_enum = ? and l.product_id=?";
        return this.jdbcTemplate.queryForObject(sql, new Object[] { groupId, loanType, productId }, Integer.class);
    }

    @SuppressWarnings("deprecation")
    @Override
    public Integer retriveLoanCounter(final Long clientId, Long productId) {
        final String sql = "Select MAX(l.loan_product_counter) from m_loan l where l.client_id = ? and l.product_id=?";
        return this.jdbcTemplate.queryForObject(sql, new Object[] { clientId, productId }, Integer.class);
    }

    @Override
    public Map<Long, Integer> retriveLoanCounters(final Collection<Long> clientIds, final Long productId) {
        if (clientIds == null || clientIds.isEmpty() || productId == null) {
            return new HashMap<>();
        }
        final String sql = "SELECT l.client_id AS clientId, MAX(l.loan_product_counter) AS loanCounter"
                + " FROM m_loan l WHERE l.client_id IN (:clientIds) AND l.product_id = :productId GROUP BY l.client_id";
        final Map<String, Object> params = new HashMap<>();
        params.put("clientIds", clientIds);
        params.put("productId", productId);

        final Map<Long, Integer> counters = new HashMap<>();
        this.namedParameterJdbcTemplate.query(sql, params, rs -> {
            final Integer counter = JdbcSupport.getInteger(rs, "loanCounter");
            counters.put(rs.getLong("clientId"), counter);
        });
        return counters;
    }

    @Override
    public Collection<DisbursementData> retrieveLoanDisbursementDetails(final Long loanId) {
        final LoanDisbursementDetailMapper rm = new LoanDisbursementDetailMapper(sqlGenerator);
        final String sql = "select " + rm.schema()
                + " where dd.loan_id=? group by dd.id, lc.amount_waived_derived order by dd.expected_disburse_date";
        return this.jdbcTemplate.query(sql, rm, loanId); // NOSONAR
    }

    private static final class LoanDisbursementDetailMapper implements RowMapper<DisbursementData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanDisbursementDetailMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {
            return "dd.id as id,dd.expected_disburse_date as expectedDisbursementdate, dd.disbursedon_date as actualDisbursementdate,dd.principal as principal,dd.net_disbursal_amount as netDisbursalAmount,sum(lc.amount) chargeAmount, lc.amount_waived_derived waivedAmount, "
                    + sqlGenerator.groupConcat("lc.id") + " loanChargeId, "
                    + " dd.payment_to as paymentTo, dd.disbursement_type as disbursementType, dd.beneficiary_name as beneficiaryName, "
                    + " dd.client_phone_number as clientPhoneNumber, dd.client_account_number as clientAccountNumber, "
                    + " dd.client_bank_name as clientBankName, dd.payment_type_id as paymentTypeId, pt.value as paymentTypeName, "
                    + " dd.supplier_id as supplierId, s.external_id as supplierExternalId, s.name as supplierName, s.source_system as supplierSourceSystem, "
                    + " dd.previous_tranche_repaid_minimum as previousTrancheRepaidMinimum, "
                    + " dd.previous_tranche_repaid_as_percentage as previousTrancheRepaidAsPercentage, "
                    + " dd.principal_as_percentage as principalAsPercentage, dd.principal_percentage as principalPercentage "
                    + "from m_loan l inner join m_loan_disbursement_detail dd on dd.loan_id = l.id "
                    + "left join m_payment_type pt on pt.id = dd.payment_type_id " + "left join m_supplier s on s.id = dd.supplier_id "
                    + "left join m_loan_tranche_disbursement_charge tdc on tdc.disbursement_detail_id=dd.id "
                    + "left join m_loan_charge lc on  lc.id=tdc.loan_charge_id and lc.is_active=true";
        }

        @Override
        public DisbursementData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long id = rs.getLong("id");
            final LocalDate expectedDisbursementdate = JdbcSupport.getLocalDate(rs, "expectedDisbursementdate");
            final LocalDate actualDisbursementdate = JdbcSupport.getLocalDate(rs, "actualDisbursementdate");
            final BigDecimal principal = rs.getBigDecimal("principal");
            final String loanChargeId = rs.getString("loanChargeId");
            final BigDecimal netDisbursalAmount = rs.getBigDecimal("netDisbursalAmount");
            BigDecimal chargeAmount = rs.getBigDecimal("chargeAmount");
            final BigDecimal waivedAmount = rs.getBigDecimal("waivedAmount");
            if (chargeAmount != null && waivedAmount != null) {
                chargeAmount = chargeAmount.subtract(waivedAmount);
            }
            final DisbursementData data = new DisbursementData(id, expectedDisbursementdate, actualDisbursementdate, principal,
                    netDisbursalAmount, loanChargeId, chargeAmount, waivedAmount, JdbcSupport.getInteger(rs, "paymentTo"),
                    rs.getString("disbursementType"), rs.getString("beneficiaryName"), rs.getString("clientPhoneNumber"),
                    rs.getString("clientAccountNumber"), rs.getString("clientBankName"), JdbcSupport.getLong(rs, "paymentTypeId"),
                    rs.getString("paymentTypeName"), JdbcSupport.getLong(rs, "supplierId"), rs.getString("supplierExternalId"),
                    rs.getString("supplierName"), rs.getString("supplierSourceSystem"));
            data.setPreviousTrancheRepaidMinimum(rs.getBigDecimal("previousTrancheRepaidMinimum"));
            data.setPreviousTrancheRepaidAsPercentage(rs.getObject("previousTrancheRepaidAsPercentage") == null ? null
                    : rs.getBoolean("previousTrancheRepaidAsPercentage"));
            data.setPrincipalAsPercentage(
                    rs.getObject("principalAsPercentage") == null ? null : rs.getBoolean("principalAsPercentage"));
            data.setPrincipalPercentage(rs.getBigDecimal("principalPercentage"));
            return data;
        }

    }

    @Override
    public DisbursementData retrieveLoanDisbursementDetail(Long loanId, Long disbursementId) {
        final LoanDisbursementDetailMapper rm = new LoanDisbursementDetailMapper(sqlGenerator);
        final String sql = "select " + rm.schema() + " where dd.loan_id=? and dd.id=? group by dd.id, lc.amount_waived_derived";
        return this.jdbcTemplate.queryForObject(sql, rm, loanId, disbursementId); // NOSONAR
    }

    @Override
    public Collection<LoanTermVariationsData> retrieveLoanTermVariations(Long loanId, Integer termType) {
        final LoanTermVariationsMapper rm = new LoanTermVariationsMapper();
        final String sql = "select " + rm.schema() + " where tv.loan_id=? and tv.term_type=?";
        return this.jdbcTemplate.query(sql, rm, loanId, termType); // NOSONAR
    }

    private static final class LoanTermVariationsMapper implements RowMapper<LoanTermVariationsData> {

        public String schema() {
            return "tv.id as id,tv.applicable_date as variationApplicableFrom,tv.decimal_value as decimalValue, tv.date_value as dateValue, tv.is_specific_to_installment as isSpecificToInstallment "
                    + "from m_loan_term_variations tv";
        }

        @Override
        public LoanTermVariationsData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long id = rs.getLong("id");
            final LocalDate variationApplicableFrom = JdbcSupport.getLocalDate(rs, "variationApplicableFrom");
            final BigDecimal decimalValue = rs.getBigDecimal("decimalValue");
            final LocalDate dateValue = JdbcSupport.getLocalDate(rs, "dateValue");
            final boolean isSpecificToInstallment = rs.getBoolean("isSpecificToInstallment");

            return new LoanTermVariationsData(id, LoanEnumerations.loanvariationType(LoanTermVariationType.EMI_AMOUNT),
                    variationApplicableFrom, decimalValue, dateValue, isSpecificToInstallment);
        }

    }

    private static final int ACCRUAL_LOAN_BATCH_SIZE = 500;

    private static String loanScheduleAccrualFromAndJoins() {
        return " from m_loan_repayment_schedule ls " + " left join m_loan loan on loan.id=ls.loan_id "
                + " left join m_product_loan mpl on mpl.id = loan.product_id" + " left join m_client mc on mc.id = loan.client_id "
                + " left join m_group mg on mg.id = loan.group_id" + " left join m_currency curr on curr.code = loan.currency_code"
                + " left join m_loan_recalculation_details as recaldet on loan.id = recaldet.loan_id ";
    }

    private static void appendScheduleAccrualCandidateFilters(final StringBuilder sqlBuilder) {
        sqlBuilder.append(
                " where (recaldet.is_compounding_to_be_posted_as_transaction is null or recaldet.is_compounding_to_be_posted_as_transaction = false) ")
                .append(" and (((ls.fee_charges_amount <> COALESCE(ls.accrual_fee_charges_derived, 0))")
                .append(" or ( ls.penalty_charges_amount <> COALESCE(ls.accrual_penalty_charges_derived, 0))")
                .append(" or ((ls.interest_amount - COALESCE(ls.interest_cancelled_derived, 0) - COALESCE(ls.interest_waived_derived, 0)")
                .append(" - COALESCE(ls.interest_writtenoff_derived, 0)) <> COALESCE(ls.accrual_interest_derived, 0)))")
                .append(" and loan.loan_status_id=:active and mpl.accounting_type=:type and loan.is_npa=false and ls.duedate <= :currentDate) ");
    }

    private static void appendPeriodicAccrualCandidateFilters(final StringBuilder sqlBuilder) {
        sqlBuilder.append(
                " where  (recaldet.is_compounding_to_be_posted_as_transaction is null or recaldet.is_compounding_to_be_posted_as_transaction = false) ")
                .append(" and (((ls.fee_charges_amount <> COALESCE(ls.accrual_fee_charges_derived, 0))")
                .append(" or (ls.penalty_charges_amount <> COALESCE(ls.accrual_penalty_charges_derived, 0))")
                .append(" or ((ls.interest_amount - COALESCE(ls.interest_cancelled_derived, 0) - COALESCE(ls.interest_waived_derived, 0)")
                .append(" - COALESCE(ls.interest_writtenoff_derived, 0)) <> COALESCE(ls.accrual_interest_derived, 0)))")
                .append(" and loan.loan_status_id=:active and mpl.accounting_type=:type and (loan.closedon_date <= :tillDate or loan.closedon_date is null)")
                .append(" and loan.is_npa=false and (ls.duedate <= :tillDate or (ls.duedate > :tillDate and ls.fromdate < :tillDate))) ");
    }

    private void appendOrganisationStartDateFilter(final StringBuilder sqlBuilder, final Map<String, Object> paramMap,
            final LocalDate organisationStartDate) {
        if (organisationStartDate != null) {
            sqlBuilder.append(" and ls.duedate > :organisationStartDate ");
            paramMap.put("organisationStartDate", organisationStartDate);
        }
    }

    private List<Long> retrieveScheduleAccrualCandidateLoanIds(final long maxLoanId, final int pageSize,
            final LocalDate organisationStartDate) {
        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select distinct loan.id as loanId ").append(loanScheduleAccrualFromAndJoins());
        appendScheduleAccrualCandidateFilters(sqlBuilder);
        final Map<String, Object> paramMap = new HashMap<>(6);
        appendOrganisationStartDateFilter(sqlBuilder, paramMap, organisationStartDate);
        sqlBuilder.append(" and loan.id > :maxLoanId order by loan.id limit :pageSize ");
        paramMap.put("active", LoanStatus.ACTIVE.getValue());
        paramMap.put("type", AccountingRuleType.ACCRUAL_PERIODIC.getValue());
        paramMap.put("currentDate", DateUtils.getBusinessLocalDate());
        paramMap.put("maxLoanId", maxLoanId);
        paramMap.put("pageSize", pageSize);

        return this.namedParameterJdbcTemplate.query(sqlBuilder.toString(), paramMap, (rs, rowNum) -> rs.getLong("loanId"));
    }

    private List<Long> retrievePeriodicAccrualCandidateLoanIds(final LocalDate tillDate, final long maxLoanId, final int pageSize,
            final LocalDate organisationStartDate) {
        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select distinct loan.id as loanId ").append(loanScheduleAccrualFromAndJoins());
        appendPeriodicAccrualCandidateFilters(sqlBuilder);
        final Map<String, Object> paramMap = new HashMap<>(6);
        appendOrganisationStartDateFilter(sqlBuilder, paramMap, organisationStartDate);
        sqlBuilder.append(" and loan.id > :maxLoanId order by loan.id limit :pageSize ");
        paramMap.put("active", LoanStatus.ACTIVE.getValue());
        paramMap.put("type", AccountingRuleType.ACCRUAL_PERIODIC.getValue());
        paramMap.put("tillDate", tillDate);
        paramMap.put("maxLoanId", maxLoanId);
        paramMap.put("pageSize", pageSize);

        return this.namedParameterJdbcTemplate.query(sqlBuilder.toString(), paramMap, (rs, rowNum) -> rs.getLong("loanId"));
    }

    @Override
    public Collection<LoanScheduleAccrualData> retriveScheduleAccrualData() {
        final List<LoanScheduleAccrualData> allScheduleAccrualData = new ArrayList<>();
        long maxLoanId = 0L;
        while (true) {
            final Collection<LoanScheduleAccrualData> batch = retriveScheduleAccrualData(maxLoanId, ACCRUAL_LOAN_BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            allScheduleAccrualData.addAll(batch);
            maxLoanId = batch.stream().mapToLong(LoanScheduleAccrualData::getLoanId).max().orElse(maxLoanId);
        }
        return allScheduleAccrualData;
    }

    @Override
    public Collection<LoanScheduleAccrualData> retriveScheduleAccrualData(final long maxLoanId, final int pageSize) {
        final LocalDate organisationStartDate = this.configurationDomainService.retrieveOrganisationStartDate();
        final List<Long> loanIds = retrieveScheduleAccrualCandidateLoanIds(maxLoanId, pageSize, organisationStartDate);
        if (loanIds.isEmpty()) {
            return Collections.emptyList();
        }

        final LoanScheduleAccrualMapper mapper = new LoanScheduleAccrualMapper();
        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select ").append(mapper.schema());
        appendScheduleAccrualCandidateFilters(sqlBuilder);
        final Map<String, Object> paramMap = new HashMap<>(6);
        appendOrganisationStartDateFilter(sqlBuilder, paramMap, organisationStartDate);
        sqlBuilder.append(" and loan.id in (:loanIds) order by loan.id,ls.duedate ");
        paramMap.put("active", LoanStatus.ACTIVE.getValue());
        paramMap.put("type", AccountingRuleType.ACCRUAL_PERIODIC.getValue());
        paramMap.put("currentDate", DateUtils.getBusinessLocalDate());
        paramMap.put("loanIds", loanIds);

        return this.namedParameterJdbcTemplate.query(sqlBuilder.toString(), paramMap, mapper);
    }

    @Override
    public Collection<LoanScheduleAccrualData> retrivePeriodicAccrualData(final LocalDate tillDate) {
        final List<LoanScheduleAccrualData> allPeriodicAccrualData = new ArrayList<>();
        long maxLoanId = 0L;
        while (true) {
            final Collection<LoanScheduleAccrualData> batch = retrivePeriodicAccrualData(tillDate, maxLoanId, ACCRUAL_LOAN_BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            allPeriodicAccrualData.addAll(batch);
            maxLoanId = batch.stream().mapToLong(LoanScheduleAccrualData::getLoanId).max().orElse(maxLoanId);
        }
        return allPeriodicAccrualData;
    }

    @Override
    public Collection<LoanScheduleAccrualData> retrivePeriodicAccrualData(final LocalDate tillDate, final long maxLoanId,
            final int pageSize) {
        final LocalDate organisationStartDate = this.configurationDomainService.retrieveOrganisationStartDate();
        final List<Long> loanIds = retrievePeriodicAccrualCandidateLoanIds(tillDate, maxLoanId, pageSize, organisationStartDate);
        if (loanIds.isEmpty()) {
            return Collections.emptyList();
        }

        final LoanSchedulePeriodicAccrualMapper mapper = new LoanSchedulePeriodicAccrualMapper();
        final StringBuilder sqlBuilder = new StringBuilder(400);
        sqlBuilder.append("select ").append(mapper.schema());
        appendPeriodicAccrualCandidateFilters(sqlBuilder);
        final Map<String, Object> paramMap = new HashMap<>(6);
        appendOrganisationStartDateFilter(sqlBuilder, paramMap, organisationStartDate);
        sqlBuilder.append(" and loan.id in (:loanIds) order by loan.id,ls.duedate ");
        paramMap.put("active", LoanStatus.ACTIVE.getValue());
        paramMap.put("type", AccountingRuleType.ACCRUAL_PERIODIC.getValue());
        paramMap.put("tillDate", tillDate);
        paramMap.put("loanIds", loanIds);

        return this.namedParameterJdbcTemplate.query(sqlBuilder.toString(), paramMap, mapper);
    }

    private static BigDecimal interestIncomeNetOfCancelledAndWrittenOff(final java.sql.ResultSet rs) throws SQLException {
        final BigDecimal interest = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interest");
        final BigDecimal cancelled = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestCancelled");
        final BigDecimal writtenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWrittenOff");
        final BigDecimal net = interest.subtract(cancelled).subtract(writtenOff);
        if (net.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return net;
    }

    private static final class LoanSchedulePeriodicAccrualMapper implements RowMapper<LoanScheduleAccrualData> {

        public String schema() {
            final StringBuilder sqlBuilder = new StringBuilder(400);
            sqlBuilder.append("loan.id as loanId , (CASE WHEN loan.client_id is null THEN mg.office_id ELSE mc.office_id END) as officeId,")
                    .append("loan.accrued_till as accruedTill, loan.repayment_period_frequency_enum as frequencyEnum, ")
                    .append("loan.interest_calculated_from_date as interestCalculatedFrom, ").append("loan.repay_every as repayEvery,")
                    .append("ls.installment as installmentNumber, ")
                    .append("ls.duedate as duedate,ls.fromdate as fromdate ,ls.id as scheduleId,loan.product_id as productId,")
                    .append("ls.interest_amount as interest, ls.interest_waived_derived as interestWaived,")
                    .append("ls.interest_cancelled_derived as interestCancelled, ls.interest_writtenoff_derived as interestWrittenOff,")
                    .append("ls.penalty_charges_amount as penalty, ").append("ls.fee_charges_amount as charges, ")
                    .append("ls.accrual_interest_derived as accinterest,ls.accrual_fee_charges_derived as accfeecharege,ls.accrual_penalty_charges_derived as accpenalty,")
                    .append(" loan.currency_code as currencyCode,loan.currency_digits as currencyDigits,loan.currency_multiplesof as inMultiplesOf,")
                    .append("curr.display_symbol as currencyDisplaySymbol,curr.name as currencyName,curr.internationalized_name_code as currencyNameCode")
                    .append(" from m_loan_repayment_schedule ls ").append(" left join m_loan loan on loan.id=ls.loan_id ")
                    .append(" left join m_product_loan mpl on mpl.id = loan.product_id")
                    .append(" left join m_client mc on mc.id = loan.client_id ").append(" left join m_group mg on mg.id = loan.group_id")
                    .append(" left join m_currency curr on curr.code = loan.currency_code")
                    .append(" left join m_loan_recalculation_details as recaldet on loan.id = recaldet.loan_id ");
            return sqlBuilder.toString();
        }

        @Override
        public LoanScheduleAccrualData mapRow(ResultSet rs, @SuppressWarnings("unused") int rowNum) throws SQLException {

            final Long loanId = rs.getLong("loanId");
            final Long officeId = rs.getLong("officeId");
            final LocalDate accruedTill = JdbcSupport.getLocalDate(rs, "accruedTill");
            final LocalDate interestCalculatedFrom = JdbcSupport.getLocalDate(rs, "interestCalculatedFrom");
            final Integer installmentNumber = JdbcSupport.getInteger(rs, "installmentNumber");

            final Integer frequencyEnum = JdbcSupport.getInteger(rs, "frequencyEnum");
            final Integer repayEvery = JdbcSupport.getInteger(rs, "repayEvery");
            final PeriodFrequencyType frequency = PeriodFrequencyType.fromInt(frequencyEnum);
            final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "duedate");
            final LocalDate fromDate = JdbcSupport.getLocalDate(rs, "fromdate");
            final Long repaymentScheduleId = rs.getLong("scheduleId");
            final Long loanProductId = rs.getLong("productId");
            final BigDecimal interestIncome = interestIncomeNetOfCancelledAndWrittenOff(rs);
            final BigDecimal feeIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "charges");
            final BigDecimal penaltyIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "penalty");
            final BigDecimal interestIncomeWaived = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "interestWaived");
            final BigDecimal accruedInterestIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "accinterest");
            final BigDecimal accruedFeeIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "accfeecharege");
            final BigDecimal accruedPenaltyIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "accpenalty");

            final String currencyCode = rs.getString("currencyCode");
            final String currencyName = rs.getString("currencyName");
            final String currencyNameCode = rs.getString("currencyNameCode");
            final String currencyDisplaySymbol = rs.getString("currencyDisplaySymbol");
            final Integer currencyDigits = JdbcSupport.getInteger(rs, "currencyDigits");
            final Integer inMultiplesOf = JdbcSupport.getInteger(rs, "inMultiplesOf");
            final CurrencyData currencyData = new CurrencyData(currencyCode, currencyName, currencyDigits, inMultiplesOf,
                    currencyDisplaySymbol, currencyNameCode);

            return new LoanScheduleAccrualData(loanId, officeId, installmentNumber, accruedTill, frequency, repayEvery, dueDate, fromDate,
                    repaymentScheduleId, loanProductId, interestIncome, feeIncome, penaltyIncome, accruedInterestIncome, accruedFeeIncome,
                    accruedPenaltyIncome, currencyData, interestCalculatedFrom, interestIncomeWaived);
        }

    }

    private static final class LoanScheduleAccrualMapper implements RowMapper<LoanScheduleAccrualData> {

        public String schema() {
            final StringBuilder sqlBuilder = new StringBuilder(400);
            sqlBuilder.append("loan.id as loanId, (CASE WHEN loan.client_id is null THEN mg.office_id ELSE mc.office_id END) as officeId,")
                    .append("ls.duedate as duedate,ls.fromdate as fromdate,ls.id as scheduleId,loan.product_id as productId,")
                    .append("ls.installment as installmentNumber, ")
                    .append("ls.interest_amount as interest, ls.interest_waived_derived as interestWaived,")
                    .append("ls.interest_cancelled_derived as interestCancelled, ls.interest_writtenoff_derived as interestWrittenOff,")
                    .append("ls.penalty_charges_amount as penalty, ").append("ls.fee_charges_amount as charges, ")
                    .append("ls.accrual_interest_derived as accinterest,ls.accrual_fee_charges_derived as accfeecharege,ls.accrual_penalty_charges_derived as accpenalty,")
                    .append(" loan.currency_code as currencyCode,loan.currency_digits as currencyDigits,loan.currency_multiplesof as inMultiplesOf,")
                    .append("curr.display_symbol as currencyDisplaySymbol,curr.name as currencyName,curr.internationalized_name_code as currencyNameCode")
                    .append(" from m_loan_repayment_schedule ls ").append(" left join m_loan loan on loan.id=ls.loan_id ")
                    .append(" left join m_product_loan mpl on mpl.id = loan.product_id")
                    .append(" left join m_client mc on mc.id = loan.client_id ").append(" left join m_group mg on mg.id = loan.group_id")
                    .append(" left join m_currency curr on curr.code = loan.currency_code")
                    .append(" left join m_loan_recalculation_details as recaldet on loan.id = recaldet.loan_id ");
            return sqlBuilder.toString();
        }

        @Override
        public LoanScheduleAccrualData mapRow(ResultSet rs, @SuppressWarnings("unused") int rowNum) throws SQLException {

            final Long loanId = rs.getLong("loanId");
            final Long officeId = rs.getLong("officeId");
            final Integer installmentNumber = JdbcSupport.getInteger(rs, "installmentNumber");
            final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "duedate");
            final LocalDate fromdate = JdbcSupport.getLocalDate(rs, "fromdate");
            final Long repaymentScheduleId = rs.getLong("scheduleId");
            final Long loanProductId = rs.getLong("productId");
            final BigDecimal interestIncome = interestIncomeNetOfCancelledAndWrittenOff(rs);
            final BigDecimal feeIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "charges");
            final BigDecimal penaltyIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "penalty");
            final BigDecimal interestIncomeWaived = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "interestWaived");
            final BigDecimal accruedInterestIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "accinterest");
            final BigDecimal accruedFeeIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "accfeecharege");
            final BigDecimal accruedPenaltyIncome = JdbcSupport.getBigDecimalDefaultToNullIfZero(rs, "accpenalty");

            final String currencyCode = rs.getString("currencyCode");
            final String currencyName = rs.getString("currencyName");
            final String currencyNameCode = rs.getString("currencyNameCode");
            final String currencyDisplaySymbol = rs.getString("currencyDisplaySymbol");
            final Integer currencyDigits = JdbcSupport.getInteger(rs, "currencyDigits");
            final Integer inMultiplesOf = JdbcSupport.getInteger(rs, "inMultiplesOf");
            final CurrencyData currencyData = new CurrencyData(currencyCode, currencyName, currencyDigits, inMultiplesOf,
                    currencyDisplaySymbol, currencyNameCode);
            final LocalDate accruedTill = null;
            final PeriodFrequencyType frequency = null;
            final Integer repayEvery = null;
            final LocalDate interestCalculatedFrom = null;
            return new LoanScheduleAccrualData(loanId, officeId, installmentNumber, accruedTill, frequency, repayEvery, dueDate, fromdate,
                    repaymentScheduleId, loanProductId, interestIncome, feeIncome, penaltyIncome, accruedInterestIncome, accruedFeeIncome,
                    accruedPenaltyIncome, currencyData, interestCalculatedFrom, interestIncomeWaived);
        }
    }

    @Override
    public LoanTransactionData retrieveRecoveryPaymentTemplate(Long loanId) {
        return retrieveRecoveryPaymentTemplate(loanId, null);
    }

    @Override
    public LoanTransactionData retrieveRecoveryPaymentTemplate(Long loanId, Long originalTransactionId) {
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.RECOVERY_REPAYMENT);
        final List<LoanTransaction> transaction = loanTransactionRepository.findTransactionsByLoanAndType(loanId,
                LoanTransactionType.RECOVERY_REPAYMENT);
        final LocalDate writeOffOnDate = loan.getWrittenOffDate();

        BigDecimal totalWrittenOff = loan.getTotalWrittenOff();

        if (!org.apache.commons.collections.CollectionUtils.isEmpty(transaction)) {

            BigDecimal totalRecoveredAmount = transaction.stream().map(t -> t.getAmount(loan.getCurrency()).getAmount())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            totalWrittenOff = loan.getTotalWrittenOff().subtract(totalRecoveredAmount);
        }

        final Collection<PaymentTypeData> paymentOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        BigDecimal outstandingLoanBalance = null;
        final BigDecimal unrecognizedIncomePortion = null;
        LoanTransactionData loanTransactionData = new LoanTransactionData(null, null, null, transactionType, null, null,
                DateUtils.getBusinessLocalDate(), totalWrittenOff, loan.getNetDisbursalAmount(), null, null, null, null, null,
                unrecognizedIncomePortion, paymentOptions, null, null, null, outstandingLoanBalance, false, null);
        loanTransactionData.setWriteOffOnDate(writeOffOnDate);
        if (originalTransactionId != null) {
            final LoanTransaction originalRecoveryTransaction = retrieveRecoveryCorrectionReference(loan, originalTransactionId);
            loanTransactionData.setOriginalTransactionId(originalTransactionId);
            populateClosedPeriodCorrectionMetadata(loanTransactionData, loan, originalRecoveryTransaction.getTransactionDate());
        }
        return loanTransactionData;

    }

    private LoanTransaction retrieveRecoveryCorrectionReference(final Loan loan, final Long originalTransactionId) {
        final LoanTransaction originalTransaction = this.loanTransactionRepository.findById(originalTransactionId)
                .orElseThrow(() -> new LoanTransactionNotFoundException(originalTransactionId));
        if (originalTransaction.isNotBelongingToLoanOf(loan)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.correction.loan.mismatch",
                    "The referenced original recovery payment does not belong to this loan.");
        }
        if (!originalTransaction.isRecoveryRepaymentType()) {
            throw new InvalidLoanTransactionTypeException("originalTransactionId",
                    "recovery.payment.correction.requires.recovery.transaction",
                    "Only recovery payment transactions can be reposted as corrections.");
        }
        if (originalTransaction.isNotReversed()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.recovery.payment.correction.requires.reversal",
                    "The original recovery payment must be reversed before a corrected recovery can be reposted.");
        }
        return originalTransaction;
    }

    private void populateClosedPeriodCorrectionMetadata(final LoanTransactionData loanTransactionData, final Loan loan,
            final LocalDate originalTransactionDate) {
        loanTransactionData.setCorrectionAllowed(Boolean.TRUE);
        loanTransactionData.setCorrectionDateRequired(Boolean.FALSE);

        final GLClosure latestGLClosure = this.glClosureRepository.getLatestGLClosureByBranch(loan.getOfficeId());
        if (latestGLClosure == null || originalTransactionDate.isAfter(latestGLClosure.getClosingDate())) {
            return;
        }

        loanTransactionData.setLatestClosedAccountingDate(latestGLClosure.getClosingDate());
        if (!this.configurationDomainService.isCorrectionsInClosedPeriodsAllowed()) {
            loanTransactionData.setCorrectionAllowed(Boolean.FALSE);
            return;
        }

        loanTransactionData.setEarliestCorrectionDate(latestGLClosure.getClosingDate().plusDays(1));
        loanTransactionData.setLatestCorrectionDate(DateUtils.getBusinessLocalDate());
    }

    @Override
    public LoanTransactionData retrieveLoanWriteoffTemplate(final Long loanId, final LocalDate writeOffDate) {

        final LoanAccountData loan = this.retrieveOne(loanId);
        final BigDecimal outstandingLoanBalance = null;
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.WRITEOFF);
        final BigDecimal unrecognizedIncomePortion = null;
        final List<CodeValueData> writeOffReasonOptions = new ArrayList<>(
                this.codeValueReadPlatformService.retrieveCodeValuesByCode(LoanApiConstants.WRITEOFFREASONS));

        // CGLT-632: break the write-off down as at the selected date so the user sees what will actually be written
        // off (principal + interest earned by then) versus cancelled (future unaccrued interest, no GL impact).
        final LocalDate effectiveDate = writeOffDate == null ? DateUtils.getBusinessLocalDate() : writeOffDate;
        final Loan loanAccount = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        final BigDecimal recognisedInterest = loanAccount.getInterestRecognisedAsOf(effectiveDate).getAmount();
        final BigDecimal futureInterestCancelled = loanAccount.getFutureInterestToCancelAsOf(effectiveDate).getAmount();
        final BigDecimal principalOutstanding = loanAccount.getSummary().getTotalPrincipalOutstanding();
        final BigDecimal feesOutstanding = loanAccount.getSummary().getTotalFeeChargesOutstanding();
        final BigDecimal penaltiesOutstanding = loanAccount.getSummary().getTotalPenaltyChargesOutstanding();
        final BigDecimal writeOffAmount = principalOutstanding.add(recognisedInterest).add(feesOutstanding).add(penaltiesOutstanding);

        LoanTransactionData loanTransactionData = new LoanTransactionData(null, null, null, transactionType, null, loan.currency(),
                effectiveDate, writeOffAmount, loan.getNetDisbursalAmount(), principalOutstanding, recognisedInterest, feesOutstanding,
                penaltiesOutstanding, null, null, null, null, outstandingLoanBalance, unrecognizedIncomePortion, false, null);
        loanTransactionData.setWriteOffReasonOptions(writeOffReasonOptions);
        loanTransactionData.setFutureInterestCancelled(futureInterestCancelled);
        loanTransactionData.setProductBasis(productBasisOf(loanAccount.loanProduct()));
        return loanTransactionData;
    }

    private String productBasisOf(final LoanProduct loanProduct) {
        if (loanProduct.isCashBasedAccountingEnabled()) {
            return "Cash";
        }
        if (loanProduct.isAccrualBasedAccountingEnabled()) {
            return "Accrual";
        }
        return "None";
    }

    @Override
    public LoanTransactionData retrieveLoanPartialWriteoffTemplate(final Long loanId) {
        final LoanAccountData loan = this.retrieveOne(loanId);
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.PARTIAL_WRITEOFF);
        final BigDecimal unrecognizedIncomePortion = null;

        LoanTransactionData loanTransactionData = new LoanTransactionData(null, null, null, transactionType, null, loan.currency(),
                DateUtils.getBusinessLocalDate(), loan.getTotalOutstandingAmount(), loan.getNetDisbursalAmount(), null, null, null, null,
                null, null, null, null, loan.getTotalOutstandingAmount(), unrecognizedIncomePortion, false, null);

        return loanTransactionData;
    }

    @Override
    public Collection<Long> fetchLoansForInterestRecalculation() {
        StringBuilder sqlBuilder = new StringBuilder();
        sqlBuilder.append("SELECT ml.id FROM m_loan ml ");
        sqlBuilder.append(" INNER JOIN m_loan_repayment_schedule mr on mr.loan_id = ml.id ");
        sqlBuilder.append(" LEFT JOIN m_loan_disbursement_detail dd on dd.loan_id=ml.id and dd.disbursedon_date is null ");
        // For Floating rate changes
        sqlBuilder.append(
                " left join m_product_loan_floating_rates pfr on ml.product_id = pfr.loan_product_id and ml.is_floating_interest_rate = true");
        sqlBuilder.append(" left join m_floating_rates fr on  pfr.floating_rates_id = fr.id");
        sqlBuilder.append(" left join m_floating_rates_periods frp on fr.id = frp.floating_rates_id ");
        sqlBuilder.append(" left join m_loan_reschedule_request lrr on lrr.loan_id = ml.id");
        // this is to identify the applicable rates when base rate is changed
        sqlBuilder.append(" left join  m_floating_rates bfr on  bfr.is_base_lending_rate = true");
        sqlBuilder.append(" left join  m_floating_rates_periods bfrp on  bfr.id = bfrp.floating_rates_id and bfrp.created_date >= ?");
        sqlBuilder.append(" WHERE ml.loan_status_id = ? ");
        sqlBuilder.append(" and ml.is_npa = false ");
        sqlBuilder.append(" and ((");
        sqlBuilder.append("ml.interest_recalculation_enabled = true ");
        sqlBuilder.append(" and (ml.interest_recalcualated_on is null or ml.interest_recalcualated_on <> ?)");
        sqlBuilder.append(" and ((");
        sqlBuilder.append(" mr.completed_derived is false ");
        sqlBuilder.append(" and mr.duedate < ? )");
        sqlBuilder.append(" or dd.expected_disburse_date < ? )) ");
        sqlBuilder.append(" or (");
        sqlBuilder.append(" fr.is_active = true and  frp.is_active = true");
        sqlBuilder.append(" and (frp.created_date >= ?  or ");
        sqlBuilder
                .append("(bfrp.id is not null and frp.is_differential_to_base_lending_rate = true and frp.from_date >= bfrp.from_date)) ");
        sqlBuilder.append("and lrr.loan_id is null");
        sqlBuilder.append(" ))");
        sqlBuilder.append(" group by ml.id");
        try {
            LocalDate currentdate = DateUtils.getBusinessLocalDate();
            // will look only for yesterday modified rates
            LocalDate yesterday = DateUtils.getBusinessLocalDate().minusDays(1);
            return this.jdbcTemplate.queryForList(sqlBuilder.toString(), Long.class, yesterday, LoanStatus.ACTIVE.getValue(), currentdate,
                    currentdate, currentdate, yesterday);
        } catch (final EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Override
    public List<Long> fetchLoansForInterestRecalculation(Integer pageSize, Long maxLoanIdInList, String officeHierarchy) {
        LocalDate currentdate = DateUtils.getBusinessLocalDate();
        // will look only for yesterday modified rates
        LocalDate yesterday = DateUtils.getBusinessLocalDate().minusDays(1);
        StringBuilder sqlBuilder = new StringBuilder();
        sqlBuilder.append("SELECT ml.id FROM m_loan ml ");
        sqlBuilder.append(" left join m_client mc on mc.id = ml.client_id ");
        sqlBuilder.append(" left join m_office o on mc.office_id = o.id  ");
        sqlBuilder.append(" INNER JOIN m_loan_repayment_schedule mr on mr.loan_id = ml.id ");
        sqlBuilder.append(" LEFT JOIN m_loan_disbursement_detail dd on dd.loan_id=ml.id and dd.disbursedon_date is null ");
        // For Floating rate changes
        sqlBuilder.append(
                " left join m_product_loan_floating_rates pfr on ml.product_id = pfr.loan_product_id and ml.is_floating_interest_rate = true");
        sqlBuilder.append(" left join m_floating_rates fr on  pfr.floating_rates_id = fr.id");
        sqlBuilder.append(" left join m_floating_rates_periods frp on fr.id = frp.floating_rates_id ");
        sqlBuilder.append(" left join m_loan_reschedule_request lrr on lrr.loan_id = ml.id");
        // this is to identify the applicable rates when base rate is changed
        sqlBuilder.append(" left join  m_floating_rates bfr on  bfr.is_base_lending_rate = true");
        sqlBuilder.append(" left join  m_floating_rates_periods bfrp on  bfr.id = bfrp.floating_rates_id and bfrp.created_date >= ?");
        sqlBuilder.append(" WHERE ml.loan_status_id = ? ");
        sqlBuilder.append(" and ml.is_npa = false ");
        sqlBuilder.append(" and ((");
        sqlBuilder.append("ml.interest_recalculation_enabled = true ");
        sqlBuilder.append(" and (ml.interest_recalcualated_on is null or ml.interest_recalcualated_on <> ? )");
        sqlBuilder.append(" and ((");
        sqlBuilder.append(" mr.completed_derived is false ");
        sqlBuilder.append(" and mr.duedate < ? )");
        sqlBuilder.append(" or dd.expected_disburse_date < ? )) ");
        sqlBuilder.append(" or (");
        sqlBuilder.append(" fr.is_active = true and  frp.is_active = true");
        sqlBuilder.append(" and (frp.created_date >=  ?  or ");
        sqlBuilder
                .append("(bfrp.id is not null and frp.is_differential_to_base_lending_rate = true and frp.from_date >= bfrp.from_date)) ");
        sqlBuilder.append("and lrr.loan_id is null");
        sqlBuilder.append(" ))");
        sqlBuilder.append(" and ml.id >= ?  and o.hierarchy like ? ");
        sqlBuilder.append(" group by ml.id ");
        sqlBuilder.append(" limit ? ");
        try {
            return Collections.synchronizedList(
                    this.jdbcTemplate.queryForList(sqlBuilder.toString(), Long.class, yesterday, LoanStatus.ACTIVE.getValue(), currentdate,
                            currentdate, currentdate, yesterday, maxLoanIdInList, officeHierarchy, pageSize));
        } catch (final EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Override
    public Collection<LoanTransactionData> retrieveWaiverLoanTransactions(final Long loanId) {
        try {

            final LoanTransactionDerivedComponentMapper rm = new LoanTransactionDerivedComponentMapper(sqlGenerator);

            final String sql = "select " + rm.schema()
                    + " where tr.loan_id = ? and tr.transaction_type_enum = ? and tr.is_reversed=false order by tr.transaction_date ASC,id ";
            return this.jdbcTemplate.query(sql, rm, loanId, LoanTransactionType.WAIVE_INTEREST.getValue()); // NOSONAR
        } catch (final EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Override
    public boolean isGuaranteeRequired(final Long loanId) {
        final String sql = "select pl.hold_guarantee_funds from m_loan ml inner join m_product_loan pl on pl.id = ml.product_id where ml.id=?";
        return this.jdbcTemplate.queryForObject(sql, Boolean.class, loanId);
    }

    private static final class LoanTransactionDerivedComponentMapper implements RowMapper<LoanTransactionData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanTransactionDerivedComponentMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {

            return " tr.id as id, tr.transaction_type_enum as transactionType,tr.transaction_date as " + sqlGenerator.escape("createdDate")
                    + " ,tr.transaction_date as " + sqlGenerator.escape("date") + ", tr.amount as total, "
                    + " tr.principal_portion_derived as principal, tr.interest_portion_derived as interest, "
                    + " tr.fee_charges_portion_derived as fees, tr.penalty_charges_portion_derived as penalties, "
                    + " tr.overpayment_portion_derived as overpayment, tr.outstanding_loan_balance_derived as outstandingLoanBalance, "
                    + " tr.unrecognized_income_portion as unrecognizedIncome " + " from m_loan_transaction tr ";
        }

        @Override
        public LoanTransactionData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {

            final Long id = rs.getLong("id");
            final int transactionTypeInt = JdbcSupport.getInteger(rs, "transactionType");
            final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(transactionTypeInt);

            final LocalDateTime createdDate = JdbcSupport.getLocalDateTime(rs, "createdDate");
            final LocalDate date = JdbcSupport.getLocalDate(rs, "date");
            final BigDecimal totalAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "total");
            final BigDecimal principalPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principal");
            final BigDecimal interestPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interest");
            final BigDecimal feeChargesPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "fees");
            final BigDecimal penaltyChargesPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penalties");
            final BigDecimal overPaymentPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "overpayment");
            final BigDecimal unrecognizedIncomePortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "unrecognizedIncome");
            final BigDecimal outstandingLoanBalance = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "outstandingLoanBalance");

            return new LoanTransactionData(id, transactionType, date, totalAmount, null, principalPortion, interestPortion,
                    feeChargesPortion, penaltyChargesPortion, overPaymentPortion, unrecognizedIncomePortion, outstandingLoanBalance, false,
                    createdDate);
        }
    }

    @Override
    public Collection<LoanSchedulePeriodData> fetchWaiverInterestRepaymentData(final Long loanId) {
        try {

            final LoanRepaymentWaiverMapper rm = new LoanRepaymentWaiverMapper();

            final String sql = "select " + rm.getSchema()
                    + " where lrs.loan_id = ? and lrs.interest_waived_derived is not null order by lrs.installment ASC ";
            return this.jdbcTemplate.query(sql, rm, loanId); // NOSONAR
        } catch (final EmptyResultDataAccessException e) {
            return null;
        }

    }

    private static final class LoanRepaymentWaiverMapper implements RowMapper<LoanSchedulePeriodData> {

        private final String sqlSchema;

        public String getSchema() {
            return this.sqlSchema;
        }

        LoanRepaymentWaiverMapper() {
            StringBuilder sb = new StringBuilder();
            sb.append("lrs.duedate as dueDate,lrs.interest_waived_derived interestWaived, lrs.installment as installment");
            sb.append(" from m_loan_repayment_schedule lrs ");
            sqlSchema = sb.toString();
        }

        @Override
        public LoanSchedulePeriodData mapRow(ResultSet rs, @SuppressWarnings("unused") int rowNum) throws SQLException {

            final Integer period = JdbcSupport.getInteger(rs, "installment");
            final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "dueDate");
            final BigDecimal interestWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWaived");

            final LocalDate fromDate = null;
            final LocalDate obligationsMetOnDate = null;
            final Boolean complete = false;
            final BigDecimal principalOriginalDue = null;
            final BigDecimal principalPaid = null;
            final BigDecimal principalWrittenOff = null;
            final BigDecimal principalOutstanding = null;
            final BigDecimal interestPaid = null;
            final BigDecimal interestWrittenOff = null;
            final BigDecimal interestOutstanding = null;
            final BigDecimal feeChargesDue = null;
            final BigDecimal feeChargesPaid = null;
            final BigDecimal feeChargesWaived = null;
            final BigDecimal feeChargesWrittenOff = null;
            final BigDecimal feeChargesOutstanding = null;
            final BigDecimal penaltyChargesDue = null;
            final BigDecimal penaltyChargesPaid = null;
            final BigDecimal penaltyChargesWaived = null;
            final BigDecimal penaltyChargesWrittenOff = null;
            final BigDecimal penaltyChargesOutstanding = null;

            final BigDecimal totalDueForPeriod = null;
            final BigDecimal totalPaidInAdvanceForPeriod = null;
            final BigDecimal totalPaidLateForPeriod = null;
            final BigDecimal totalActualCostOfLoanForPeriod = null;
            final BigDecimal outstandingPrincipalBalanceOfLoan = null;
            final BigDecimal interestDueOnPrincipalOutstanding = null;
            Long loanId = null;
            final BigDecimal totalWaived = null;
            final BigDecimal totalWrittenOff = null;
            final BigDecimal totalOutstanding = null;
            final BigDecimal totalPaid = null;
            final BigDecimal totalInstallmentAmount = null;

            return LoanSchedulePeriodData.repaymentPeriodWithPayments(loanId, period, fromDate, dueDate, obligationsMetOnDate, complete,
                    principalOriginalDue, principalPaid, principalWrittenOff, principalOutstanding, outstandingPrincipalBalanceOfLoan,
                    interestDueOnPrincipalOutstanding, interestPaid, interestWaived, interestWrittenOff, interestOutstanding, feeChargesDue,
                    feeChargesPaid, feeChargesWaived, feeChargesWrittenOff, feeChargesOutstanding, penaltyChargesDue, penaltyChargesPaid,
                    penaltyChargesWaived, penaltyChargesWrittenOff, penaltyChargesOutstanding, totalDueForPeriod, totalPaid,
                    totalPaidInAdvanceForPeriod, totalPaidLateForPeriod, totalWaived, totalWrittenOff, totalOutstanding,
                    totalActualCostOfLoanForPeriod, totalInstallmentAmount);
        }
    }

    @Override
    public LocalDate retrieveMinimumDateOfRepaymentTransaction(Long loanId) {
        return this.jdbcTemplate.queryForObject(
                "select min(transaction_date) from m_loan_transaction where loan_id=? and transaction_type_enum=2", LocalDate.class,
                loanId);
    }

    @Override
    public PaidInAdvanceData retrieveTotalPaidInAdvance(Long loanId) {
        try {
            final String sql = "  select (SUM(COALESCE(mr.principal_completed_derived, 0))"
                    + " + SUM(COALESCE(mr.interest_completed_derived, 0)) " + " + SUM(COALESCE(mr.fee_charges_completed_derived, 0)) "
                    + " + SUM(COALESCE(mr.penalty_charges_completed_derived, 0))) as total_in_advance_derived "
                    + " from m_loan ml INNER JOIN m_loan_repayment_schedule mr on mr.loan_id = ml.id "
                    + " where ml.id=? and  mr.duedate >= " + sqlGenerator.currentBusinessDate() + " group by ml.id having "
                    + " (SUM(COALESCE(mr.principal_completed_derived, 0))  " + " + SUM(COALESCE(mr.interest_completed_derived, 0)) "
                    + " + SUM(COALESCE(mr.fee_charges_completed_derived, 0)) "
                    + "+  SUM(COALESCE(mr.penalty_charges_completed_derived, 0))) > 0";
            BigDecimal bigDecimal = this.jdbcTemplate.queryForObject(sql, BigDecimal.class, loanId); // NOSONAR
            return new PaidInAdvanceData(bigDecimal);
        } catch (DataAccessException e) {
            return new PaidInAdvanceData(new BigDecimal(0));
        }
    }

    @Override
    public LoanTransactionData retrieveRefundByCashTemplate(Long loanId) {
        this.context.authenticatedUser();

        final Collection<PaymentTypeData> paymentOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        return retrieveRefundTemplate(loanId, LoanTransactionType.REFUND_FOR_ACTIVE_LOAN, paymentOptions, loan.getCurrency(),
                retrieveTotalPaidInAdvance(loan.getId()).getPaidInAdvance(), loan.getNetDisbursalAmount());
    }

    @Override
    public LoanTransactionData retrieveCreditBalanceRefundTemplate(Long loanId) {
        this.context.authenticatedUser();

        final Collection<PaymentTypeData> paymentOptions = null;
        final BigDecimal netDisbursal = null;
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        return retrieveRefundTemplate(loanId, LoanTransactionType.CREDIT_BALANCE_REFUND, paymentOptions, loan.getCurrency(),
                loan.getTotalOverpaid(), netDisbursal);

    }

    private LoanTransactionData retrieveRefundTemplate(Long loanId, LoanTransactionType loanTransactionType,
            Collection<PaymentTypeData> paymentOptions, MonetaryCurrency currency, BigDecimal transactionAmount, BigDecimal netDisbursal) {

        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);

        final CurrencyData currencyData = applicationCurrency.toData();

        final LocalDate currentDate = LocalDate.now(DateUtils.getDateTimeZoneOfTenant());

        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(loanTransactionType);
        return new LoanTransactionData(null, null, null, transactionType, null, currencyData, currentDate, transactionAmount, null,
                netDisbursal, null, null, null, null, null, paymentOptions, null, null, null, null, false,
                LocalDateTime.now(DateUtils.getDateTimeZoneOfTenant()));
    }

    @Override
    public Collection<InterestRatePeriodData> retrieveLoanInterestRatePeriodData(LoanAccountData loanData) {
        this.context.authenticatedUser();

        if (loanData.isLoanProductLinkedToFloatingRate()) {
            final Collection<InterestRatePeriodData> intRatePeriodData = new ArrayList<>();
            final Collection<InterestRatePeriodData> intRates = this.floatingRatesReadPlatformService
                    .retrieveInterestRatePeriods(loanData.loanProductId());
            final LoanProductData loanProductData = this.loanProductReadPlatformService
                    .retrieveLoanProductFloatingDetails(loanData.loanProductId());
            for (final InterestRatePeriodData rate : intRates) {
                if (rate.getFromDate().compareTo(loanData.getDisbursementDate()) > 0 && loanData.isFloatingInterestRate()) {
                    updateInterestRatePeriodData(rate, loanData, loanProductData);
                    intRatePeriodData.add(rate);
                } else if (rate.getFromDate().compareTo(loanData.getDisbursementDate()) <= 0) {
                    updateInterestRatePeriodData(rate, loanData, loanProductData);
                    intRatePeriodData.add(rate);
                    break;
                }
            }

            return intRatePeriodData;
        }
        return null;
    }

    private void updateInterestRatePeriodData(InterestRatePeriodData rate, LoanAccountData loan, LoanProductData loanProductData) {
        rate.setLoanProductDifferentialInterestRate(loanProductData.getInterestRateDifferential());
        rate.setLoanDifferentialInterestRate(loan.getInterestRateDifferential());

        BigDecimal effectiveInterestRate = BigDecimal.ZERO;
        effectiveInterestRate = effectiveInterestRate.add(rate.getLoanDifferentialInterestRate());
        effectiveInterestRate = effectiveInterestRate.add(rate.getLoanProductDifferentialInterestRate());
        effectiveInterestRate = effectiveInterestRate.add(rate.getInterestRate());
        if (rate.getBlrInterestRate() != null && rate.isDifferentialToBLR()) {
            effectiveInterestRate = effectiveInterestRate.add(rate.getBlrInterestRate());
        }
        rate.setEffectiveInterestRate(effectiveInterestRate);

        if (rate.getFromDate().compareTo(loan.getDisbursementDate()) < 0) {
            rate.setFromDate(loan.getDisbursementDate());
        }
    }

    @Override
    public Collection<Long> retrieveLoanIdsWithPendingIncomePostingTransactions() {
        LocalDate currentdate = DateUtils.getBusinessLocalDate();
        StringBuilder sqlBuilder = new StringBuilder().append(" select distinct loan.id ").append(" from m_loan as loan ").append(
                " inner join m_loan_recalculation_details as recdet on (recdet.loan_id = loan.id and recdet.is_compounding_to_be_posted_as_transaction is not null and recdet.is_compounding_to_be_posted_as_transaction = true) ")
                .append(" inner join m_loan_repayment_schedule as repsch on repsch.loan_id = loan.id ")
                .append(" inner join m_loan_interest_recalculation_additional_details as adddet on adddet.loan_repayment_schedule_id = repsch.id ")
                .append(" left join m_loan_transaction as trans on (trans.is_reversed <> true and trans.transaction_type_enum = 19 and trans.loan_id = loan.id and trans.transaction_date = adddet.effective_date) ")
                .append(" where loan.loan_status_id = 300 ").append(" and loan.is_npa = false ")
                .append(" and adddet.effective_date is not null ").append(" and trans.transaction_date is null ")
                .append(" and adddet.effective_date < ? ");
        try {
            return this.jdbcTemplate.queryForList(sqlBuilder.toString(), new Object[] { currentdate }, Long.class);
        } catch (final EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Override
    public LoanTransactionData retrieveLoanForeclosureTemplate(final Long loanId, final LocalDate transactionDate) {
        this.context.authenticatedUser();

        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        loan.validateForForeclosure(transactionDate);
        final MonetaryCurrency currency = loan.getCurrency();
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(currency);

        final CurrencyData currencyData = applicationCurrency.toData();

        final LocalDate earliestUnpaidInstallmentDate = DateUtils.getBusinessLocalDate();
        final LocalDateTime createdDate = DateUtils.getLocalDateTimeOfSystem();

        final LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment = loan.fetchLoanForeclosureDetail(transactionDate);
        BigDecimal unrecognizedIncomePortion = null;
        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.REPAYMENT);
        final Collection<PaymentTypeData> paymentTypeOptions = this.paymentTypeReadPlatformService.retrieveAllPaymentTypes();
        final BigDecimal outstandingLoanBalance = loanRepaymentScheduleInstallment.getPrincipalOutstanding(currency).getAmount();
        final Boolean isReversed = false;

        final Money outStandingAmount = loanRepaymentScheduleInstallment.getTotalOutstanding(currency);

        return new LoanTransactionData(null, null, null, transactionType, null, currencyData, earliestUnpaidInstallmentDate,
                outStandingAmount.getAmount(), loan.getNetDisbursalAmount(),
                loanRepaymentScheduleInstallment.getPrincipalOutstanding(currency).getAmount(),
                loanRepaymentScheduleInstallment.getInterestOutstanding(currency).getAmount(),
                loanRepaymentScheduleInstallment.getFeeChargesOutstanding(currency).getAmount(),
                loanRepaymentScheduleInstallment.getPenaltyChargesOutstanding(currency).getAmount(), null, unrecognizedIncomePortion,
                paymentTypeOptions, null, null, null, outstandingLoanBalance, isReversed, createdDate);
    }

    private static final class CurrencyMapper implements RowMapper<CurrencyData> {

        @Override
        public CurrencyData mapRow(ResultSet rs, @SuppressWarnings("unused") int rowNum) throws SQLException {
            final String currencyCode = rs.getString("currencyCode");
            final String currencyName = rs.getString("currencyName");
            final String currencyNameCode = rs.getString("currencyNameCode");
            final String currencyDisplaySymbol = rs.getString("currencyDisplaySymbol");
            final Integer currencyDigits = JdbcSupport.getInteger(rs, "currencyDigits");
            final Integer inMultiplesOf = JdbcSupport.getInteger(rs, "inMultiplesOf");
            return new CurrencyData(currencyCode, currencyName, currencyDigits, inMultiplesOf, currencyDisplaySymbol, currencyNameCode);
        }

    }

    private static final class RepaymentTransactionTemplateMapper implements RowMapper<LoanTransactionData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;
        private final CurrencyMapper currencyMapper = new CurrencyMapper();

        RepaymentTransactionTemplateMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {
            // Prefer the earliest incomplete installment when any exist; otherwise fall back to
            // installment 1 so overpaid / fully-completed schedules still return a template row
            // (and payment types). LIMIT 1 also guards duplicate due-date schedule rows.
            return " CASE WHEN loan_transaction.transaction_date IS NOT NULL" + " AND loan_transaction.transaction_date > ls.duedate"
                    + " THEN loan_transaction.transaction_date ELSE ls.duedate END as transactionDate,"
                    + " coalesce(ls.principal_amount, 0) - coalesce(ls.principal_writtenoff_derived, 0)"
                    + " - coalesce(ls.principal_completed_derived, 0) as principalDue,"
                    + " coalesce(ls.interest_amount, 0) - coalesce(ls.interest_completed_derived, 0)"
                    + " - coalesce(ls.interest_waived_derived, 0) - coalesce(ls.interest_writtenoff_derived, 0)"
                    + " - coalesce(ls.interest_cancelled_derived, 0) as interestDue,"
                    + " coalesce(ls.fee_charges_amount, 0) - coalesce(ls.fee_charges_completed_derived, 0)"
                    + " - coalesce(ls.fee_charges_writtenoff_derived, 0) - coalesce(ls.fee_charges_waived_derived, 0) as feeDue,"
                    + " coalesce(ls.penalty_charges_amount, 0) - coalesce(ls.penalty_charges_completed_derived, 0)"
                    + " - coalesce(ls.penalty_charges_writtenoff_derived, 0)"
                    + " - coalesce(ls.penalty_charges_waived_derived, 0) as penaltyDue,"
                    + " l.currency_code as currencyCode, l.currency_digits as currencyDigits,"
                    + " l.currency_multiplesof as inMultiplesOf, l.net_disbursal_amount as netDisbursalAmount," + " rc."
                    + sqlGenerator.escape("name") + " as currencyName," + " rc.display_symbol as currencyDisplaySymbol,"
                    + " rc.internationalized_name_code as currencyNameCode" + " FROM m_loan l" + " JOIN m_currency rc on rc."
                    + sqlGenerator.escape("code") + " = l.currency_code" + " JOIN m_loan_repayment_schedule ls ON ls.loan_id = l.id"
                    + " LEFT JOIN (" + " select tr.loan_id, max(tr.transaction_date) as transaction_date" + " from m_loan_transaction tr"
                    + " where tr.transaction_type_enum in (?, ?)" + " AND tr.is_reversed = false" + " group by tr.loan_id"
                    + " ) loan_transaction ON loan_transaction.loan_id = l.id" + " WHERE l.id = ?"
                    + " ORDER BY ls.completed_derived ASC, ls.duedate ASC, ls.installment ASC" + " LIMIT 1";
        }

        @Override
        public LoanTransactionData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(LoanTransactionType.REPAYMENT);
            final CurrencyData currencyData = this.currencyMapper.mapRow(rs, rowNum);
            final LocalDate date = JdbcSupport.getLocalDate(rs, "transactionDate");
            final BigDecimal principalPortion = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalDue");
            final BigDecimal interestDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestDue");
            final BigDecimal feeDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeDue");
            final BigDecimal penaltyDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyDue");
            final BigDecimal totalDue = principalPortion.add(interestDue).add(feeDue).add(penaltyDue);
            final BigDecimal outstandingLoanBalance = null;
            final BigDecimal unrecognizedIncomePortion = null;
            final BigDecimal overPaymentPortion = null;
            final BigDecimal netDisbursalAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "netDisbursalAmount");
            final Long id = null;
            final Long officeId = null;
            final String officeName = null;
            boolean manuallyReversed = false;
            final PaymentDetailData paymentDetailData = null;
            final String externalId = null;
            final AccountTransferData transfer = null;
            final BigDecimal fixedEmiAmount = null;
            return new LoanTransactionData(id, officeId, officeName, transactionType, paymentDetailData, currencyData, date, totalDue,
                    netDisbursalAmount, principalPortion, interestDue, feeDue, penaltyDue, overPaymentPortion, externalId, transfer,
                    fixedEmiAmount, outstandingLoanBalance, unrecognizedIncomePortion, manuallyReversed, null);
        }

    }

    @Override
    public Long retrieveLoanIdByAccountNumber(String loanAccountNumber) {
        try {
            return this.jdbcTemplate.queryForObject("select l.id from m_loan l where l.account_no = ?", Long.class, loanAccountNumber);

        } catch (final EmptyResultDataAccessException e) {
            return null;
        }
    }

    @Override
    public String retrieveAccountNumberByAccountId(Long accountId) {
        try {
            final String sql = "select loan.account_no from m_loan loan where loan.id = ?";
            return this.jdbcTemplate.queryForObject(sql, String.class, accountId);
        } catch (final EmptyResultDataAccessException e) {
            throw new LoanNotFoundException(accountId, e);
        }
    }

    @Override
    public Integer retrieveNumberOfActiveLoans() {
        final String sql = "select count(*) from m_loan";
        return this.jdbcTemplate.queryForObject(sql, Integer.class);
    }

    @Override
    public Integer retrieveNumberOfActiveLoansByClientId(Long clientId) {
        final String sql = "select count(*) from m_loan where client_id = ? and (loan_status_id = 300 or loan_status_id = 301)";
        return this.jdbcTemplate.queryForObject(sql, Integer.class, clientId);
    }

    @Override
    public CollectionData retrieveLoanCollectionData(Long loanId) {
        final CollectionDataMapper mapper = new CollectionDataMapper(sqlGenerator);
        String sql = "select " + mapper.schema();
        CollectionData collectionData = this.jdbcTemplate.queryForObject(sql, mapper, loanId); // NOSONAR
        return collectionData;
    }

    @Override
    public List<LoanRepaymentReminderData> findLoanRepaymentReminderData(Integer numberOfDaysToDueDate) {
        final LoanRepaymentReminderDataMapper mapper = new LoanRepaymentReminderDataMapper(sqlGenerator);
        String sql = "select " + mapper.schema(numberOfDaysToDueDate);
        List<LoanRepaymentReminderData> repaymentReminderData = this.jdbcTemplate.query(sql, mapper);
        return repaymentReminderData;
    }

    @Override
    public LoanRepaymentConfirmationData generateLoanPaymentReceipt(Long transactionId) {
        final LoanRepaymentConfirmationDataMapper mapper = new LoanRepaymentConfirmationDataMapper(sqlGenerator);
        String sql = "select " + mapper.schema();
        LoanRepaymentConfirmationData repaymentConfirmationData = this.jdbcTemplate.queryForObject(sql, mapper, transactionId);
        return repaymentConfirmationData;
    }

    @Override
    public List<LoanRepaymentScheduleData> getLoanRepaymentScheduleData(Long loanId) {
        final LoanRepaymentScheduleDataMapper mapper = new LoanRepaymentScheduleDataMapper(sqlGenerator);
        String sql = "select " + mapper.schema();
        List<LoanRepaymentScheduleData> loanRepaymentScheduleData = this.jdbcTemplate.query(sql, mapper, loanId);
        return loanRepaymentScheduleData;
    }

    @Override
    public List<LoanOverdueReminderData> findLoanOverdueReminderData(Integer numberOfDaysToDueDate) {
        final LoanOverdueReminderDataMapper mapper = new LoanOverdueReminderDataMapper(sqlGenerator);
        String sql = "select " + mapper.schema(numberOfDaysToDueDate);
        List<LoanOverdueReminderData> overdueReminderData = this.jdbcTemplate.query(sql, mapper);
        return overdueReminderData;
    }

    @Override
    public Collection<PortfolioAccountData> retrieveVendorSavingAccountsForBnplLoans(Long vendorClientId) {
        PortfolioAccountDTO portfolioAccountDTO = new PortfolioAccountDTO(PortfolioAccountType.SAVINGS.getValue(), vendorClientId, null,
                null, null);
        Collection<PortfolioAccountData> accountOptions = this.portfolioAccountReadPlatformService
                .retrieveAllForLookup(portfolioAccountDTO);
        if (CollectionUtils.isEmpty(accountOptions)) {
            accountOptions = null;
        }
        return accountOptions;
    }

    @Override
    public Collection<LoanTransactionData> retrieveLoanTransactions(String filterConstraintJson, Integer limit, Integer offset) {
        this.context.authenticatedUser();
        ObjectMapper mapper = new ObjectMapper();
        if (StringUtils.isEmpty(filterConstraintJson)) {
            throw new SavingsAccountSearchParameterNotProvidedException();
        }

        try {

            List<Object> params = new ArrayList<>();
            final LoanTransactionsMapper transactionsMapper = new LoanTransactionsMapper(sqlGenerator);
            StringBuilder queryBuilder = new StringBuilder(
                    "select " + transactionsMapper.loanPaymentsSchema() + " where tr.transaction_type_enum not in (0, 3) ");
            FilterConstraint[] filterConstraints = mapper.readValue(filterConstraintJson, FilterConstraint[].class);
            final String extraCriteria = searchReadPlatformService.buildSqlStringFromFilterConstraints(filterConstraints, params,
                    FilterSelection.LOAN_SEARCH_REQUEST_MAP);
            queryBuilder.append(extraCriteria);
            queryBuilder.append(" order by tr.transaction_date DESC, tr.created_date DESC, tr.id DESC LIMIT ? OFFSET ?");
            params.add(limit);
            params.add(offset);

            return this.jdbcTemplate.query(queryBuilder.toString(), transactionsMapper, params.toArray());

        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public LoanTransactionData retrieveLoanPayoffTemplate(Long loanId) {
        // Use the prepayment calculation to ensure only accrued interest is included
        // This prevents overcharging clients with future/unearned interest on loan payoff
        final LocalDate payoffDate = DateUtils.getBusinessLocalDate();
        final LoanTransactionData loanTransactionData = this.retrieveLoanPrePaymentTemplate(LoanTransactionType.PAY_OFF, loanId,
                payoffDate);

        // Add write-off reason options for the payoff template
        final List<CodeValueData> writeOffReasonOptions = new ArrayList<>(
                this.codeValueReadPlatformService.retrieveCodeValuesByCode(LoanApiConstants.WRITEOFFREASONS));
        loanTransactionData.setWriteOffReasonOptions(writeOffReasonOptions);

        // CGLT-658: surface the future unaccrued interest that will be cancelled (not paid) on this early settlement.
        final Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        loanTransactionData.setFutureInterestCancelled(loan.getFutureInterestToCancelAsOf(payoffDate).getAmount());
        return loanTransactionData;
    }

    @Override
    public LoanAccountData retrieveLoanDecisionDetailsTemplate(Long loanId) {
        this.context.authenticatedUser();

        final LoanAccountData loanAccountData = retrieveOne(loanId);

        final Collection<EnumOptionData> termFrequencyTypeOptions = this.loanDropdownReadPlatformService
                .retrieveLoanTermFrequencyTypeOptions();
        Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);

        final Collection<AppUserData> approvers = this.appUserReadPlatformService.retrieveUsersByOfficeAndPermission(
                loanAccountData.officeId(), getNextStageApproverPermission(loan.getLoanDecisionState()));

        loanAccountData.setTermFrequencyTypeOptions(termFrequencyTypeOptions);

        loanAccountData.setApproverOptionsOptions(approvers);

        return loanAccountData;
    }

    @Override
    public LoanDueDiligenceData retrieveLoanDueDiligenceData(Long loanId) {
        LoanDueDiligenceInfo loanDueDiligenceInfo = this.loanDueDiligenceInfoRepository.findLoanDueDiligenceInfoByLoanId(loanId);
        LoanDueDiligenceData loanDueDiligenceData = null;
        if (loanDueDiligenceInfo != null) {
            loanDueDiligenceData = new LoanDueDiligenceData();
            loanDueDiligenceData.setSurveyName(loanDueDiligenceInfo.getSurveyName());
            loanDueDiligenceData.setCohort(loanDueDiligenceInfo.getCohort().label());
            loanDueDiligenceData.setCountry(loanDueDiligenceInfo.getCountry().label());
            loanDueDiligenceData.setProgram(loanDueDiligenceInfo.getProgram().label());
            loanDueDiligenceData.setSurveyLocation(loanDueDiligenceInfo.getSurveyLocation().label());
            loanDueDiligenceData.setStartDate(loanDueDiligenceInfo.getStartDate());
            loanDueDiligenceData.setEndDate(loanDueDiligenceInfo.getEndDate());
        }
        return loanDueDiligenceData;
    }

    private static final class CollectionDataMapper implements RowMapper<CollectionData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        CollectionDataMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {
            StringBuilder sqlBuilder = new StringBuilder();

            sqlBuilder.append(
                    "l.id as loanId, coalesce((l.approved_principal - l.principal_disbursed_derived), 0) as availableDisbursementAmount, ");
            sqlBuilder.append(
                    sqlGenerator.dateDiff(sqlGenerator.currentBusinessDate(), "laa.overdue_since_date_derived") + " as pastDueDays, ");
            sqlBuilder.append(
                    "(select coalesce(min(lrs.duedate), null) as duedate from m_loan_repayment_schedule lrs where lrs.loan_id=l.id and lrs.completed_derived is false and lrs.duedate >= "
                            + sqlGenerator.currentBusinessDate() + ") as nextPaymentDueDate, ");
            sqlBuilder.append(
                    sqlGenerator.dateDiff(sqlGenerator.currentBusinessDate(), "laa.overdue_since_date_derived") + " as delinquentDays, ");
            sqlBuilder.append(sqlGenerator.currentBusinessDate()
                    + " as delinquentDate, coalesce(laa.total_overdue_derived, 0) as delinquentAmount, ");
            sqlBuilder.append(
                    "(select lt.transaction_date from m_loan_transaction lt where lt.loan_id = l.id and lt.is_reversed = false and lt.transaction_type_enum = 2 order by lt.transaction_date desc, lt.id desc limit 1) as lastPaymentDate, ");
            sqlBuilder.append(
                    "coalesce((select lt.amount from m_loan_transaction lt where lt.loan_id = l.id and lt.is_reversed = false and lt.transaction_type_enum = 2 order by lt.transaction_date desc, lt.id desc limit 1), 0) as lastPaymentAmount ");
            sqlBuilder.append("from m_loan l left join m_loan_arrears_aging laa on laa.loan_id = l.id ");
            sqlBuilder.append("where l.id=? ");
            return sqlBuilder.toString();
        }

        @Override
        public CollectionData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final LocalDate nextPaymentDueDate = JdbcSupport.getLocalDate(rs, "nextPaymentDueDate");
            final LocalDate delinquentDate = JdbcSupport.getLocalDate(rs, "delinquentDate");
            final LocalDate lastPaymentDate = JdbcSupport.getLocalDate(rs, "lastPaymentDate");
            final BigDecimal availableDisbursementAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "availableDisbursementAmount");
            final BigDecimal delinquentAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "delinquentAmount");
            final BigDecimal lastPaymentAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "lastPaymentAmount");
            final int pastDueDays = rs.getInt("pastDueDays");
            final int delinquentDays = rs.getInt("delinquentDays");

            return CollectionData.instance(availableDisbursementAmount, pastDueDays, nextPaymentDueDate, delinquentDays, delinquentDate,
                    delinquentAmount, lastPaymentDate, lastPaymentAmount);
        }
    }

    private static final class LoanRepaymentReminderDataMapper implements RowMapper<LoanRepaymentReminderData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanRepaymentReminderDataMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema(Integer numberOfDaysToDueDate) {
            StringBuilder sqlBuilder = new StringBuilder();
            sqlBuilder.append(sqlGenerator.charDistinct("l.id", "as loanId, "));
            sqlBuilder.append(
                    " COALESCE(mc.id,null) as clientId,COALESCE(grp.id,null) as groupId,mpl.id as loanProductId,sch.id as loanScheduleId, ");
            sqlBuilder.append(" sch.duedate as dueDate,sch.installment as installmentNumber, ");

            sqlBuilder.append(
                    " (COALESCE(sch.principal_amount, 0.0) - (COALESCE(sch.principal_completed_derived, 0.0) + COALESCE(sch.principal_writtenoff_derived, 0.0)))   as principalAmountOutStanding, ");
            sqlBuilder.append(
                    " (COALESCE(sch.interest_amount, 0.0) - (COALESCE(sch.interest_completed_derived, 0.0) + COALESCE(sch.interest_waived_derived, 0.0) + COALESCE(sch.interest_writtenoff_derived, 0.0) + COALESCE(sch.interest_cancelled_derived, 0.0)))  as interestAmountOutStanding, ");
            sqlBuilder.append(
                    " (COALESCE(sch.fee_charges_amount, 0.0) - (COALESCE(sch.fee_charges_completed_derived, 0.0) + COALESCE(sch.fee_charges_waived_derived, 0.0) +COALESCE(sch.fee_charges_writtenoff_derived, 0.0)))   as feesChargeAmountOutStanding, ");
            sqlBuilder.append(
                    " (COALESCE(sch.penalty_charges_amount, 0.0) - (COALESCE(sch.penalty_charges_amount, 0.0) + COALESCE(sch.penalty_charges_waived_derived, 0.0) +COALESCE(sch.penalty_charges_writtenoff_derived, 0.0)))   as penaltyChargeAmountOutStanding, ");

            sqlBuilder.append(
                    " ((COALESCE(sch.principal_amount, 0.0) - (COALESCE(sch.principal_completed_derived, 0.0) + COALESCE(sch.principal_writtenoff_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.interest_amount, 0.0) - (COALESCE(sch.interest_completed_derived, 0.0) + COALESCE(sch.interest_waived_derived, 0.0) + COALESCE(sch.interest_writtenoff_derived, 0.0) + COALESCE(sch.interest_cancelled_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.fee_charges_amount, 0.0) - (COALESCE(sch.fee_charges_completed_derived, 0.0) + COALESCE(sch.fee_charges_waived_derived, 0.0) +COALESCE(sch.fee_charges_writtenoff_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.penalty_charges_amount, 0.0) - (COALESCE(sch.penalty_charges_amount, 0.0) + COALESCE(sch.penalty_charges_waived_derived, 0.0) +COALESCE(sch.penalty_charges_writtenoff_derived, 0.0))))  AS totalAmountOutStanding, ");

            sqlBuilder.append(
                    " mpl.name productName, mc.display_name as clientName, grp.display_name as groupName,aging.total_overdue_derived    as totalOverdueAmount ");
            sqlBuilder.append(
                    " FROM m_loan_repayment_schedule sch   INNER JOIN m_loan l on sch.loan_id = l.id  LEFT JOIN  m_client mc on l.client_id = mc.id  LEFT JOIN m_loan_arrears_aging aging on l.id = aging.loan_id  ");
            sqlBuilder.append(
                    " LEFT JOIN  m_group grp on l.group_id = grp.id   INNER JOIN m_product_loan mpl on l.product_id = mpl.id where  ");
            sqlBuilder.append(" sch.duedate = ");
            sqlBuilder.append(sqlGenerator.addDate(sqlGenerator.currentBusinessDate(), numberOfDaysToDueDate.toString()));
            sqlBuilder.append(
                    " and sch.completed_derived = false   and sch.obligations_met_on_date is null   and l.loan_status_id = 300 ORDER BY l.id ,sch.duedate,sch.installment ASC ");

            return sqlBuilder.toString();
        }

        @Override
        public LoanRepaymentReminderData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final Long loanId = rs.getLong("loanId");
            final Long clientId = rs.getLong("clientId");
            final Long groupId = rs.getLong("groupId");
            final Long loanProductId = rs.getLong("loanProductId");
            final Long loanScheduleId = rs.getLong("loanScheduleId");
            final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "dueDate");
            final Integer installmentNumber = rs.getInt("installmentNumber");
            final BigDecimal principalAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalAmountOutStanding");
            final BigDecimal interestAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestAmountOutStanding");
            final BigDecimal feesChargeAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feesChargeAmountOutStanding");
            final BigDecimal penaltyChargeAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs,
                    "penaltyChargeAmountOutStanding");
            final BigDecimal totalAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalAmountOutStanding");
            final String productName = rs.getString("productName");
            final String clientName = rs.getString("clientName");
            final String groupName = rs.getString("groupName");
            final BigDecimal totalOverdueAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalOverdueAmount");

            return new LoanRepaymentReminderData(loanId, clientId, groupId, loanProductId, loanScheduleId, dueDate, installmentNumber,
                    principalAmountOutStanding, interestAmountOutStanding, feesChargeAmountOutStanding, penaltyChargeAmountOutStanding,
                    totalAmountOutStanding, productName, clientName, groupName, totalOverdueAmount);
        }
    }

    private static final class LoanRepaymentConfirmationDataMapper implements RowMapper<LoanRepaymentConfirmationData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanRepaymentConfirmationDataMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {
            StringBuilder sqlBuilder = new StringBuilder();
            sqlBuilder.append(
                    " tran.id AS transactionId,tran.loan_id AS loanId, tran.transaction_type_enum AS transactionTypeEnum,tran.transaction_date  AS transactionDate,tran.amount AS Amount, ");
            sqlBuilder.append(
                    " tran.principal_portion_derived AS principalPortionDerived, tran.interest_portion_derived AS interestPortionDerived, tran.fee_charges_portion_derived AS feeChargesPortionDerived, ");

            sqlBuilder.append(
                    " tran.penalty_charges_portion_derived AS penaltyChargePortionDerived,tran.outstanding_loan_balance_derived AS outstandingLoanBalanceDerived,tran.transaction_date AS transcactionDate, ");
            sqlBuilder.append(" COALESCE(mc.id, null)   as clientId,COALESCE(grp.id, null)  as groupId,  mpl.id  as loanProductId, ");
            sqlBuilder.append(
                    " mc.display_name as clientName, grp.display_name as groupName, mpl.name productName,aging.total_overdue_derived    as totalOverdueAmount ");
            sqlBuilder.append(
                    " FROM m_loan_transaction tran INNER JOIN m_loan ml on tran.loan_id = ml.id INNER JOIN m_product_loan mpl on ml.product_id = mpl.id ");

            sqlBuilder.append(
                    " LEFT JOIN m_group grp on ml.group_id = grp.id  LEFT JOIN m_client mc on ml.client_id = mc.id LEFT JOIN m_loan_arrears_aging aging on ml.id = aging.loan_id ");
            sqlBuilder.append(" WHERE tran.id = ? ");

            return sqlBuilder.toString();
        }

        @Override
        public LoanRepaymentConfirmationData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final Long transactionId = rs.getLong("transactionId");
            final Long transactionTypeEnum = rs.getLong("transactionTypeEnum");
            final String transactionDate = rs.getString("transactionDate");
            final BigDecimal amount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "amount");
            final BigDecimal principalPortionDerived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalPortionDerived");
            final BigDecimal interestPortionDerived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestPortionDerived");
            final BigDecimal feeChargesPortionDerived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesPortionDerived");
            final BigDecimal penaltyChargePortionDerived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargePortionDerived");
            final BigDecimal outstandingLoanBalanceDerived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs,
                    "outstandingLoanBalanceDerived");
            final Long clientId = rs.getLong("clientId");
            final Long loanId = rs.getLong("loanId");
            final Long groupId = rs.getLong("groupId");
            final Long loanProductId = rs.getLong("loanProductId");
            final String productName = rs.getString("productName");
            final String clientName = rs.getString("clientName");
            final String groupName = rs.getString("groupName");
            final BigDecimal totalOverdueAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalOverdueAmount");

            return new LoanRepaymentConfirmationData(transactionId, loanId, transactionTypeEnum, transactionDate, amount,
                    principalPortionDerived, interestPortionDerived, feeChargesPortionDerived, penaltyChargePortionDerived,
                    outstandingLoanBalanceDerived, clientId, groupId, loanProductId, productName, clientName, groupName,
                    totalOverdueAmount);
        }
    }

    private static final class LoanRepaymentScheduleDataMapper implements RowMapper<LoanRepaymentScheduleData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanRepaymentScheduleDataMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {
            StringBuilder sqlBuilder = new StringBuilder();
            sqlBuilder.append(" ls.id  as Id,ls.fromdate  as fromDate, ls.duedate as dueDate, ");
            sqlBuilder.append(
                    " ls.installment  as installmentNo, ls.principal_amount  as principalAmount, ls.principal_completed_derived  as principalPaid, ");

            sqlBuilder.append(
                    " ls.principal_writtenoff_derived    as principalWrittenOff,ls.interest_amount   as interestAmount, ls.interest_completed_derived   as interestPaid, ");
            sqlBuilder.append(
                    " ls.interest_waived_derived  as interestWrittenOff,ls.interest_waived_derived   as interestWaived, ls.fee_charges_amount  as feeChargesAmount, ");
            sqlBuilder.append(
                    " ls.fee_charges_completed_derived  as feePaid,ls.fee_charges_writtenoff_derived  as feeChargesWrittenOff,ls.fee_charges_waived_derived  as feeChargeWaived, ");
            sqlBuilder.append(
                    " ls.penalty_charges_amount as penaltyChargesAmount,ls.penalty_charges_completed_derived as penaltyChargePaid,ls.penalty_charges_writtenoff_derived as penaltyChargesWrittenOff, ");

            sqlBuilder.append(
                    " ls.penalty_charges_waived_derived as penaltyChargesWaived ,ls.completed_derived as completedDerived,ls.obligations_met_on_date as obligationMetOnDate ");
            sqlBuilder.append("from m_loan_repayment_schedule ls where ls.loan_id = ? order by ls.installment ");

            return sqlBuilder.toString();
        }

        @Override
        public LoanRepaymentScheduleData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final Integer id = rs.getInt("id");
            final String fromDate = rs.getString("fromDate");
            final String dueDate = rs.getString("dueDate");
            final Integer installmentNo = rs.getInt("installmentNo");
            final BigDecimal principalAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalAmount");
            final BigDecimal principalPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalPaid");
            final BigDecimal principalWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalWrittenOff");

            final BigDecimal interestAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestAmount");
            final BigDecimal interestPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestPaid");
            final BigDecimal interestWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWrittenOff");
            final BigDecimal interestWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWaived");

            final BigDecimal feeChargesAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesAmount");
            final BigDecimal feePaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feePaid");
            final BigDecimal feeChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWrittenOff");
            final BigDecimal feeChargeWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargeWaived");

            final BigDecimal penaltyChargesAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesAmount");
            final BigDecimal penaltyChargePaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargePaid");
            final BigDecimal penaltyChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWrittenOff");
            final BigDecimal penaltyChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWaived");

            final Boolean completedDerived = rs.getBoolean("completedDerived");
            final String obligationMetOnDate = rs.getString("obligationMetOnDate");

            return new LoanRepaymentScheduleData(id, fromDate, dueDate, installmentNo, principalAmount, principalPaid, principalWrittenOff,
                    interestAmount, interestPaid, interestWrittenOff, interestWaived, feeChargesAmount, feePaid, feeChargesWrittenOff,
                    feeChargeWaived, penaltyChargesAmount, penaltyChargePaid, penaltyChargesWrittenOff, penaltyChargesWaived,
                    completedDerived, obligationMetOnDate);
        }
    }

    private static final class LoanOverdueReminderDataMapper implements RowMapper<LoanOverdueReminderData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanOverdueReminderDataMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema(Integer numberOfDaysToDueDate) {
            StringBuilder sqlBuilder = new StringBuilder();
            sqlBuilder.append(sqlGenerator.charDistinct("l.id", "as loanId, "));
            sqlBuilder.append(
                    " COALESCE(mc.id,null) as clientId,COALESCE(grp.id,null) as groupId,mpl.id as loanProductId,sch.id as loanScheduleId, ");
            sqlBuilder.append(" sch.duedate as dueDate,sch.installment as installmentNumber, ");

            sqlBuilder.append(
                    " (COALESCE(sch.principal_amount, 0.0) - (COALESCE(sch.principal_completed_derived, 0.0) + COALESCE(sch.principal_writtenoff_derived, 0.0)))   as principalAmountOutStanding, ");
            sqlBuilder.append(
                    " (COALESCE(sch.interest_amount, 0.0) - (COALESCE(sch.interest_completed_derived, 0.0) + COALESCE(sch.interest_waived_derived, 0.0) + COALESCE(sch.interest_writtenoff_derived, 0.0) + COALESCE(sch.interest_cancelled_derived, 0.0)))  as interestAmountOutStanding, ");
            sqlBuilder.append(
                    " (COALESCE(sch.fee_charges_amount, 0.0) - (COALESCE(sch.fee_charges_completed_derived, 0.0) + COALESCE(sch.fee_charges_waived_derived, 0.0) +COALESCE(sch.fee_charges_writtenoff_derived, 0.0)))   as feesChargeAmountOutStanding, ");
            sqlBuilder.append(
                    " (COALESCE(sch.penalty_charges_amount, 0.0) - (COALESCE(sch.penalty_charges_amount, 0.0) + COALESCE(sch.penalty_charges_waived_derived, 0.0) +COALESCE(sch.penalty_charges_writtenoff_derived, 0.0)))   as penaltyChargeAmountOutStanding, ");

            sqlBuilder.append(
                    " ((COALESCE(sch.principal_amount, 0.0) - (COALESCE(sch.principal_completed_derived, 0.0) + COALESCE(sch.principal_writtenoff_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.interest_amount, 0.0) - (COALESCE(sch.interest_completed_derived, 0.0) + COALESCE(sch.interest_waived_derived, 0.0) + COALESCE(sch.interest_writtenoff_derived, 0.0) + COALESCE(sch.interest_cancelled_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.fee_charges_amount, 0.0) - (COALESCE(sch.fee_charges_completed_derived, 0.0) + COALESCE(sch.fee_charges_waived_derived, 0.0) +COALESCE(sch.fee_charges_writtenoff_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.penalty_charges_amount, 0.0) - (COALESCE(sch.penalty_charges_amount, 0.0) + COALESCE(sch.penalty_charges_waived_derived, 0.0) +COALESCE(sch.penalty_charges_writtenoff_derived, 0.0))))  AS totalAmountOutStanding, ");

            sqlBuilder.append(
                    " mpl.name productName, mc.display_name as clientName, grp.display_name as groupName,aging.total_overdue_derived    as totalOverdueAmount ");
            sqlBuilder.append(
                    " FROM m_loan_repayment_schedule sch   INNER JOIN m_loan l on sch.loan_id = l.id  LEFT JOIN  m_client mc on l.client_id = mc.id  LEFT JOIN m_loan_arrears_aging aging on l.id = aging.loan_id  ");
            sqlBuilder.append(
                    " LEFT JOIN  m_group grp on l.group_id = grp.id   INNER JOIN m_product_loan mpl on l.product_id = mpl.id where  ");
            sqlBuilder.append(" sch.duedate < ");
            sqlBuilder.append(sqlGenerator.addDate(sqlGenerator.currentBusinessDate(), numberOfDaysToDueDate.toString()));
            sqlBuilder.append(
                    " and sch.completed_derived = false   and sch.obligations_met_on_date is null   and l.loan_status_id = 300 ");
            // Skip the reminder when money already applied in advance on a later installment covers this balance.
            sqlBuilder.append(" and (");
            sqlBuilder.append(
                    " (COALESCE(sch.principal_amount, 0.0) - (COALESCE(sch.principal_completed_derived, 0.0) + COALESCE(sch.principal_writtenoff_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.interest_amount, 0.0) - (COALESCE(sch.interest_completed_derived, 0.0) + COALESCE(sch.interest_waived_derived, 0.0) + COALESCE(sch.interest_writtenoff_derived, 0.0) + COALESCE(sch.interest_cancelled_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.fee_charges_amount, 0.0) - (COALESCE(sch.fee_charges_completed_derived, 0.0) + COALESCE(sch.fee_charges_waived_derived, 0.0) +COALESCE(sch.fee_charges_writtenoff_derived, 0.0))) + ");
            sqlBuilder.append(
                    " (COALESCE(sch.penalty_charges_amount, 0.0) - (COALESCE(sch.penalty_charges_amount, 0.0) + COALESCE(sch.penalty_charges_waived_derived, 0.0) +COALESCE(sch.penalty_charges_writtenoff_derived, 0.0)))");
            sqlBuilder.append(") > COALESCE((SELECT SUM(COALESCE(later.total_paid_in_advance_derived, 0))");
            sqlBuilder.append(" FROM m_loan_repayment_schedule later WHERE later.loan_id = sch.loan_id");
            sqlBuilder.append(" AND later.installment > sch.installment), 0)");
            sqlBuilder.append(" ORDER BY l.id ,sch.duedate,sch.installment ASC ");

            return sqlBuilder.toString();
        }

        @Override
        public LoanOverdueReminderData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final Long loanId = rs.getLong("loanId");
            final Long clientId = rs.getLong("clientId");
            final Long groupId = rs.getLong("groupId");
            final Long loanProductId = rs.getLong("loanProductId");
            final Long loanScheduleId = rs.getLong("loanScheduleId");
            final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "dueDate");
            final Integer installmentNumber = rs.getInt("installmentNumber");
            final BigDecimal principalAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalAmountOutStanding");
            final BigDecimal interestAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestAmountOutStanding");
            final BigDecimal feesChargeAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feesChargeAmountOutStanding");
            final BigDecimal penaltyChargeAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs,
                    "penaltyChargeAmountOutStanding");
            final BigDecimal totalAmountOutStanding = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalAmountOutStanding");
            final String productName = rs.getString("productName");
            final String clientName = rs.getString("clientName");
            final String groupName = rs.getString("groupName");
            final BigDecimal totalOverdueAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "totalOverdueAmount");

            return new LoanOverdueReminderData(loanId, clientId, groupId, loanProductId, loanScheduleId, dueDate, installmentNumber,
                    principalAmountOutStanding, interestAmountOutStanding, feesChargeAmountOutStanding, penaltyChargeAmountOutStanding,
                    totalAmountOutStanding, productName, clientName, groupName, totalOverdueAmount);
        }
    }

    private static final class LoanRepaymentScheduleInstallmentMapper implements RowMapper<LoanSchedulePeriodData> {

        private final String sqlSchema;

        public String getSchema() {
            return this.sqlSchema;
        }

        LoanRepaymentScheduleInstallmentMapper() {
            StringBuilder sb = new StringBuilder();
            sb.append(
                    " lrs.loan_id as loanId, lrs.id as installmentId, lrs.fromdate as fromDate, lrs.dueDate as dueDate, lrs.installment as installment, "
                            + " lrs.principal_amount as principalOriginalDue, lrs.principal_completed_derived as principalPaid, "
                            + " lrs.principal_writtenoff_derived as principalWrittenOff, lrs.interest_amount as interestAmount, "
                            + " lrs.interest_completed_derived as interestPaid, lrs.interest_writtenoff_derived as interestWrittenOff, "
                            + " lrs.interest_waived_derived as interestWaived, lrs.interest_cancelled_derived as interestCancelled, lrs.accrual_interest_derived as accrualInterest, lrs.reschedule_interest_portion as rescheduleInterest, "
                            + " lrs.fee_charges_amount as feeChargesDue, lrs.fee_charges_completed_derived as feeChargesPaid, lrs.fee_charges_writtenoff_derived as feeChargesWrittenOff, "
                            + " lrs.fee_charges_waived_derived as feeChargesWaived, lrs.accrual_fee_charges_derived as accrualFeeCharges, lrs.penalty_charges_amount as penaltyChargesDue, lrs.penalty_charges_completed_derived as penaltyChargesPaid, "
                            + " lrs.penalty_charges_writtenoff_derived as penaltyChargesWrittenOff, lrs.penalty_charges_waived_derived as penaltyChargesWaived, lrs.accrual_penalty_charges_derived as accrualPenaltyCharges, "
                            + " lrs.total_paid_in_advance_derived as totalPaidInAdvanceForPeriod, lrs.total_paid_late_derived as totalPaidLateForPeriod, lrs.completed_derived as completed, lrs.obligations_met_on_date as obligationsMetOnDate, "
                            + " lrs.createdby_id as createdById, lrs.created_date as createdDate, lrs.lastmodified_date as lastModifiedDate, lrs.lastmodifiedby_id as lastModifiedById, "
                            + "lrs.recalculated_interest_component as recalculatedInterestComponent");
            sb.append(" from m_loan_repayment_schedule lrs ");
            sb.append(" join m_loan l on l.id=loan_id ");
            sqlSchema = sb.toString();
        }

        @Override
        public LoanSchedulePeriodData mapRow(ResultSet rs, @SuppressWarnings("unused") int rowNum) throws SQLException {

            final Integer installment = JdbcSupport.getInteger(rs, "installment");
            final LocalDate dueDate = JdbcSupport.getLocalDate(rs, "dueDate");

            final LocalDate fromDate = JdbcSupport.getLocalDate(rs, "fromDate");
            final LocalDate obligationsMetOnDate = JdbcSupport.getLocalDate(rs, "obligationsMetOnDate");

            final Boolean complete = rs.getBoolean("completed");
            final BigDecimal principalOriginalDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalOriginalDue");
            final BigDecimal principalPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalPaid");
            final BigDecimal principalWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "principalWrittenOff");
            final BigDecimal principalOutstanding = principalOriginalDue.subtract(principalPaid).subtract(principalWrittenOff);

            final BigDecimal interestAmount = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestAmount");
            final BigDecimal interestPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestPaid");
            final BigDecimal interestWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWrittenOff");
            final BigDecimal interestWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestWaived");
            final BigDecimal interestCancelled = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "interestCancelled");
            final BigDecimal interestOutstanding = interestAmount.subtract(interestPaid).subtract(interestWrittenOff)
                    .subtract(interestWaived).subtract(interestCancelled);

            final BigDecimal feeChargesDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesDue");
            final BigDecimal feeChargesPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesPaid");
            final BigDecimal feeChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWaived");
            final BigDecimal feeChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "feeChargesWrittenOff");
            final BigDecimal feeChargesOutstanding = feeChargesDue.subtract(feeChargesWaived).subtract(feeChargesPaid)
                    .subtract(feeChargesWrittenOff);
            final BigDecimal penaltyChargesDue = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesDue");
            final BigDecimal penaltyChargesPaid = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesPaid");
            final BigDecimal penaltyChargesWaived = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWaived");
            final BigDecimal penaltyChargesWrittenOff = JdbcSupport.getBigDecimalDefaultToZeroIfNull(rs, "penaltyChargesWrittenOff");
            final BigDecimal penaltyChargesOutstanding = penaltyChargesDue.subtract(penaltyChargesWaived).subtract(penaltyChargesPaid)
                    .subtract(penaltyChargesWrittenOff);

            final BigDecimal totalDueForPeriod = null;
            final BigDecimal totalPaidInAdvanceForPeriod = rs.getBigDecimal("totalPaidInAdvanceForPeriod");
            final BigDecimal totalPaidLateForPeriod = rs.getBigDecimal("totalPaidLateForPeriod");
            final BigDecimal totalActualCostOfLoanForPeriod = null;
            final BigDecimal outstandingPrincipalBalanceOfLoan = null;
            final BigDecimal interestDueOnPrincipalOutstanding = null;
            final Long loanId = rs.getLong("loanId");
            final Long installmentId = rs.getLong("installmentId");
            final BigDecimal totalWaived = null;
            final BigDecimal totalWrittenOff = null;
            final BigDecimal totalOutstanding = null;
            final BigDecimal totalPaid = null;
            final BigDecimal totalInstallmentAmount = null;

            return LoanSchedulePeriodData.repaymentPeriodFull(loanId, installmentId, installment, fromDate, dueDate, obligationsMetOnDate,
                    complete, principalOriginalDue, principalPaid, principalWrittenOff, principalOutstanding,
                    outstandingPrincipalBalanceOfLoan, interestDueOnPrincipalOutstanding, interestPaid, interestWaived, interestWrittenOff,
                    interestOutstanding, feeChargesDue, feeChargesPaid, feeChargesWaived, feeChargesWrittenOff, feeChargesOutstanding,
                    penaltyChargesDue, penaltyChargesPaid, penaltyChargesWaived, penaltyChargesWrittenOff, penaltyChargesOutstanding,
                    totalDueForPeriod, totalPaid, totalPaidInAdvanceForPeriod, totalPaidLateForPeriod, totalWaived, totalWrittenOff,
                    totalOutstanding, totalActualCostOfLoanForPeriod, totalInstallmentAmount);
        }
    }

    @Override
    public Page<LoanSchedulePeriodData> getAllLoanRepayments(SearchParameters searchParameters, boolean isCompleted) {

        final AppUser currentUser = this.context.authenticatedUser();
        final String hierarchy = currentUser.getOffice().getHierarchy();

        final LoanRepaymentScheduleInstallmentMapper mapper = new LoanRepaymentScheduleInstallmentMapper();

        final StringBuilder sqlBuilder = new StringBuilder(200);
        sqlBuilder.append("select " + sqlGenerator.calcFoundRows() + " ");
        sqlBuilder.append(mapper.getSchema());

        List<Object> extraCriterias = new ArrayList<>();
        int arrayPos = 0;

        sqlBuilder.append(" where l.loan_status_id = 300 and ");

        sqlBuilder.append(" lrs.completed_derived = " + isCompleted + " and  ");

        if (searchParameters != null) {
            if (searchParameters.getStartDueDate() != null) {
                sqlBuilder.append("  lrs.duedate >= DATE(?)");
                extraCriterias.add(searchParameters.getStartDueDate());
                arrayPos = arrayPos + 1;
            }

            if (searchParameters.getEndDueDate() != null) {
                sqlBuilder.append(" and lrs.duedate <= Date(?)");
                extraCriterias.add(searchParameters.getEndDueDate());
                arrayPos = arrayPos + 1;
            }

            if (searchParameters.isOrderByRequested()) {
                sqlBuilder.append(" order by ").append(searchParameters.getOrderBy());
                this.columnValidator.validateSqlInjection(sqlBuilder.toString(), searchParameters.getOrderBy());

                if (searchParameters.isSortOrderProvided()) {
                    sqlBuilder.append(' ').append(searchParameters.getSortOrder());
                    this.columnValidator.validateSqlInjection(sqlBuilder.toString(), searchParameters.getSortOrder());
                }
            }

            if (searchParameters.isLimited()) {
                sqlBuilder.append(" ");
                if (searchParameters.isOffset()) {
                    sqlBuilder.append(sqlGenerator.limit(searchParameters.getLimit(), searchParameters.getOffset()));
                } else {
                    sqlBuilder.append(sqlGenerator.limit(searchParameters.getLimit()));
                }
            }
        }

        final Object[] objectArray = extraCriterias.toArray();
        final Object[] finalObjectArray = Arrays.copyOf(objectArray, arrayPos);
        return this.paginationHelper.fetchPage(this.jdbcTemplate, sqlBuilder.toString(),
                new Object[] { searchParameters.getStartDueDate(), searchParameters.getEndDueDate() }, mapper);
    }

    @Override
    public Collection<LoanAccountData> getAllLoansPendingDecisionEngine(Integer loanDecisionState) {
        final OfficeAccessScope officeAccessScope = this.context.officeAccessScope();
        final OfficeAccessPredicate officeAccess = officeAccessScope.predicate("o2.hierarchy");
        final boolean wholeTree = officeAccessScope.isIncludeDescendants() && officeAccessScope.getHierarchies().equals(List.of("."));
        final List<Object> arguments = new ArrayList<>();
        final LoanMapper rm = new LoanMapper(sqlGenerator);
        final StringBuilder sqlBuilder = new StringBuilder(200);

        String sql = "select " + rm.loanSchema();
        if (!wholeTree) {
            sql += " join m_office o2 on o2.id = c.office_id and " + officeAccess.getSql() + " ";
            arguments.addAll(officeAccess.getParameters());
        }
        sqlBuilder.append(sql);
        sqlBuilder.append(" where l.loan_status_id=100  ");
        if (loanDecisionState == 100) {
            sqlBuilder.append(" and l.loan_decision_state is null and ds.next_loan_ic_review_decision_state is null ");
        } else if (loanDecisionState == 1000 || loanDecisionState == 1200 || loanDecisionState == 1300) {
            sqlBuilder.append(" and l.loan_decision_state is not null and l.loan_decision_state = ? ");
        } else if (LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue().equals(loanDecisionState)) {
            // Return Loan Accounts that are prepare and sign Contract stage only
            sqlBuilder.append(
                    " and l.loan_decision_state is not null and ds.next_loan_ic_review_decision_state = ? and l.loan_decision_state != ")
                    .append(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue()).append(' ');
        } else {
            // when loan is in IC Review
            sqlBuilder.append(" and l.loan_decision_state is not null and ds.next_loan_ic_review_decision_state = ?");
        }
        sqlBuilder.append(" order by l.id ASC ");

        if (loanDecisionState != 100) {
            arguments.add(loanDecisionState);
        }
        return this.jdbcTemplate.query(sqlBuilder.toString(), rm, arguments.toArray()); // NOSONAR

    }

    @Override
    public List<LoanCashFlowData> retrieveCashFlow(Long loanId) {
        this.context.authenticatedUser();
        final LoanCashFlowMapper rm = new LoanCashFlowMapper(sqlGenerator);

        final String sql = "select " + rm.loanCashFlow();

        return this.jdbcTemplate.query(sql, rm, loanId); // NOSONAR
    }

    @Override
    public Integer retrieveProjectionRate(Long loanId) {
        final String sql = "SELECT rate." + sqlGenerator.escape("DefaultRate") + " as rate FROM " + sqlGenerator.escape("ProjectionRate")
                + " rate WHERE rate.loan_id = ? ORDER BY rate.id DESC LIMIT 1";
        return this.jdbcTemplate.queryForObject(sql, new Object[] { loanId }, Integer.class);
    }

    @Override
    public List<LoanCashFlowProjectionData> retrieveCashFlowProjection(Long loanId) {
        this.context.authenticatedUser();
        final LoanCashFlowProjectionMapper rm = new LoanCashFlowProjectionMapper(sqlGenerator);

        final String sql = "select " + rm.loanCashFlowProjection();

        return this.jdbcTemplate.query(sql, rm, loanId); // NOSONAR
    }

    @Override
    public LoanCashFlowReport retrieveCashFlowReport(Long loanId) {
        LoanCashFlowReport loanCashFlowReport = new LoanCashFlowReport();
        LoanNetCashFlowData netCashFlowData = new LoanNetCashFlowData();

        List<LoanCashFlowData> cashFlowData = this.retrieveCashFlow(loanId);
        List<LoanCashFlowProjectionData> cashFlowProjectionDataList = this.retrieveCashFlowProjection(loanId);

        loanCashFlowReport.setCashFlowDataList(cashFlowData);
        loanCashFlowReport.setCashFlowProjectionDataList(cashFlowProjectionDataList);
        loanCashFlowReport.setNetCashFlowData(generateNetCashFlow(cashFlowData, netCashFlowData));
        return loanCashFlowReport;
    }

    private static final class LoanCashFlowMapper implements RowMapper<LoanCashFlowData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanCashFlowMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String loanCashFlow() {
            return "   cf.id as id, " + " cf.loan_id as loanId,  " + " cashFlowT.code_value as cashFlowType,"
                    + " particularT.code_value as particularType," + " cf." + sqlGenerator.escape("Name") + " as name," + " cf."
                    + sqlGenerator.escape("PreviousMonth2") + " as previousMonth2," + " cf." + sqlGenerator.escape("PreviousMonth1")
                    + " as previousMonth1," + " cf." + sqlGenerator.escape("Month0") + " as month0 " + "  FROM loan_cashflow_information cf"
                    + "  INNER JOIN m_code_value cashFlowT ON cf." + sqlGenerator.escape("CashFlowType_cd_CashFlowType")
                    + "   = cashFlowT.id" + "  INNER JOIN m_code_value particularT ON cf."
                    + sqlGenerator.escape("ParticularType_cd_ParticularType") + "   = particularT.id" + "  WHERE loan_id = ? ";
        }

        @Override
        public LoanCashFlowData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long id = rs.getLong("id");
            final Long loanId = rs.getLong("loanId");
            final String cashFlowType = rs.getString("cashFlowType");
            final String particularType = rs.getString("particularType");
            final String name = rs.getString("name");

            final BigDecimal previousMonth2 = rs.getBigDecimal("previousMonth2");
            final BigDecimal previousMonth1 = rs.getBigDecimal("previousMonth1");
            final BigDecimal month0 = rs.getBigDecimal("month0");

            return new LoanCashFlowData(id, loanId, cashFlowType, particularType, name, previousMonth2, previousMonth1, month0);
        }
    }

    @Override
    public LoanDecisionData retrieveLoanDecisionByLoanId(Long loanId) {
        final LoanDecisionDataMapper mapper = new LoanDecisionDataMapper(sqlGenerator);
        String sql = "select " + mapper.schema();
        List<LoanDecisionData> result = this.jdbcTemplate.query(sql, mapper, loanId);
        if (!result.isEmpty()) {
            LoanDecisionData decisionData = result.get(0);
            // Enrich with dynamic level data
            enrichWithDynamicDecisionLevels(decisionData, loanId);
            return decisionData;
        }
        return null;
    }

    /**
     * Enriches LoanDecisionData with dynamic IC review level data from m_loan_decision_level table. This supports
     * unlimited IC review levels beyond the hardcoded 5 levels.
     */
    private void enrichWithDynamicDecisionLevels(LoanDecisionData decisionData, Long loanId) {
        // Query to get dynamic decision level data
        String sql = "SELECT ldl.id, ldl.loan_decision_id, ldl.level_number, " + "irlc.level_name, irlc.level_code, "
                + "ldl.recommended_amount, ldl.note, ldl.decision_by, "
                + "au.username as decision_by_name, ldl.decision_on, ldl.is_signed, ldl.is_rejected " + "FROM m_loan_decision_level ldl "
                + "INNER JOIN m_loan_decision ld ON ld.id = ldl.loan_decision_id "
                + "LEFT JOIN m_ic_review_level_config irlc ON irlc.level_number = ldl.level_number AND irlc.is_active = true "
                + "LEFT JOIN m_appuser au ON au.id = ldl.decision_by " + "WHERE ld.loan_id = ? " + "ORDER BY ldl.level_number ASC";

        List<LoanDecisionLevelData> decisionLevels = this.jdbcTemplate.query(sql, (rs, rowNum) -> {
            Long id = rs.getLong("id");
            Long loanDecisionId = rs.getLong("loan_decision_id");
            Integer levelNumber = rs.getInt("level_number");
            String levelName = rs.getString("level_name");
            String levelCode = rs.getString("level_code");
            BigDecimal recommendedAmount = rs.getBigDecimal("recommended_amount");
            String note = rs.getString("note");
            Long decisionBy = JdbcSupport.getLong(rs, "decision_by");
            String decisionByName = rs.getString("decision_by_name");
            LocalDate decisionOn = JdbcSupport.getLocalDate(rs, "decision_on");
            Boolean isSigned = rs.getBoolean("is_signed");
            Boolean isRejected = rs.getBoolean("is_rejected");
            // Derive decision status from is_signed and is_rejected flags
            String decision = isRejected ? "REJECTED" : (isSigned ? "APPROVED" : "PENDING");

            return new LoanDecisionLevelData(id, loanDecisionId, levelNumber, levelName, levelCode, recommendedAmount, note, decisionBy,
                    decisionByName, decisionOn, decision);
        }, loanId);

        decisionData.setDecisionLevels(decisionLevels);
    }

    public static final class LoanDecisionDataMapper implements RowMapper<LoanDecisionData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanDecisionDataMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String schema() {
            StringBuilder sb = new StringBuilder();
            sb.append(" ld.loan_id as loanId, "
                    + "ld.loan_decision_state as loanDecisionState, ld.next_loan_ic_review_decision_state as loanNextDecisionState, "
                    + "ld.ic_review_decision_level_one_recommended_amount as icReviewDecisionLevelOneRecommendedAmount, "
                    + "ld.ic_review_decision_level_two_recommended_amount as icReviewDecisionLevelTwoRecommendedAmount, "
                    + "ld.ic_review_decision_level_three_recommended_amount as icReviewDecisionLevelThreeRecommendedAmount, "
                    + "ld.ic_review_decision_level_four_recommended_amount as icReviewDecisionLevelFourRecommendedAmount, "
                    + "ld.ic_review_decision_level_five_recommended_amount as icReviewDecisionLevelFiveRecommendedAmount, "
                    + "ld.due_diligence_recommended_amount as dueDiligenceRecommendedAmount ");
            sb.append(" FROM m_loan_decision ld ");
            sb.append(" WHERE ld.loan_id= ? ");
            return sb.toString();
        }

        @Override
        public LoanDecisionData mapRow(ResultSet rs, int rowNum) throws SQLException {
            final Long loanId = rs.getLong("loanId");
            final Integer loanDecisionState = rs.getInt("loanDecisionState");
            final Integer loanNextDecisionState = rs.getInt("loanNextDecisionState");
            final BigDecimal icReviewDecisionLevelOneRecommendedAmount = rs.getBigDecimal("icReviewDecisionLevelOneRecommendedAmount");
            final BigDecimal icReviewDecisionLevelTwoRecommendedAmount = rs.getBigDecimal("icReviewDecisionLevelTwoRecommendedAmount");
            final BigDecimal icReviewDecisionLevelThreeRecommendedAmount = rs.getBigDecimal("icReviewDecisionLevelThreeRecommendedAmount");
            final BigDecimal icReviewDecisionLevelFourRecommendedAmount = rs.getBigDecimal("icReviewDecisionLevelFourRecommendedAmount");
            final BigDecimal icReviewDecisionLevelFiveRecommendedAmount = rs.getBigDecimal("icReviewDecisionLevelFiveRecommendedAmount");

            final BigDecimal dueDiligenceRecommendedAmount = rs.getBigDecimal("dueDiligenceRecommendedAmount");

            final LoanDecisionData loanDecisionData = new LoanDecisionData(loanId, loanDecisionState, loanNextDecisionState,
                    icReviewDecisionLevelOneRecommendedAmount, icReviewDecisionLevelTwoRecommendedAmount,
                    icReviewDecisionLevelThreeRecommendedAmount, icReviewDecisionLevelFourRecommendedAmount,
                    icReviewDecisionLevelFiveRecommendedAmount);
            loanDecisionData.setDueDiligenceRecommendedAmount(dueDiligenceRecommendedAmount);
            return loanDecisionData;
        }

    }

    @Override
    public LoanFinancialRatioData retrieveLoanFinancialRatioData(Long loanId) {
        List<LoanCashFlowData> cashFlowData = retrieveCashFlow(loanId);
        if (CollectionUtils.isEmpty(cashFlowData)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.cashflow.data.is.not.available.financialratio.cannot.be.generated",
                    "Financial Ratio report cannot be created. CashFlow data not available.");
        }
        LoanFinancialRatioData financialRatioData = findLoanFinancialRatioDataByLoanId(loanId);
        if (financialRatioData == null) {
            throw new GeneralPlatformDomainRuleException(
                    "error.msg.loan.balancesheet.data.is.not.available.financialratio.cannot.be.generated",
                    "Financial Ratio report cannot be created. Balance Sheet data not available.");
        }

        Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);
        generateFinancialRatioData(loan, cashFlowData, financialRatioData);

        return financialRatioData;
    }

    @Override
    public void generateFinancialRatioData(Loan loan, List<LoanCashFlowData> cashFlowData, LoanFinancialRatioData financialRatioData) {
        final RoundingMode roundingMode = MoneyHelper.getRoundingMode();
        final MathContext mc = new MathContext(8, roundingMode);
        List<String> incomeParticularTypes = Arrays.asList("Sales Income", "Other Income");
        List<String> expenseParticularTypes = Arrays.asList("Purchases", "Business Expenses", "Household Expenses");
        BigDecimal totalIncome = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("INCOME") && incomeParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getMonth0).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalExpense = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("EXPENSE") && expenseParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getMonth0).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal netCashFlow = totalIncome.subtract(totalExpense);
        BigDecimal purchases = cashFlowData.stream()
                .filter(cashFlow -> cashFlow.getCashFlowType().equals("EXPENSE") && cashFlow.getParticularType().equals("Purchases"))
                .map(LoanCashFlowData::getMonth0).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        if (purchases == null || purchases.compareTo(BigDecimal.ZERO) == 0) {
            purchases = BigDecimal.ONE;
        }
        BigDecimal netMargin = netCashFlow.divide(purchases, mc);

        BigDecimal rotation = BigDecimal.ZERO;
        BigDecimal liquidity = BigDecimal.ZERO;
        BigDecimal leverage = BigDecimal.ZERO;
        BigDecimal capitalization = BigDecimal.ZERO;

        if (financialRatioData.getInventoryStock().compareTo(BigDecimal.ZERO) != 0) {
            rotation = purchases.divide(financialRatioData.getInventoryStock(), mc);
        }
        if (financialRatioData.getTotalShortTerm().compareTo(BigDecimal.ZERO) != 0) {
            liquidity = financialRatioData.getTotalCurrentAssets().divide(financialRatioData.getTotalShortTerm(), mc);
        }

        if (financialRatioData.getEquity().compareTo(BigDecimal.ZERO) != 0) {
            leverage = financialRatioData.getTotalShortTerm().divide(financialRatioData.getEquity(), mc);
        }
        if (financialRatioData.getTotalFixedAssets().compareTo(BigDecimal.ZERO) != 0) {
            capitalization = financialRatioData.getEquity().divide(financialRatioData.getTotalFixedAssets(), mc);
        }

        BigDecimal dscr = null;
        if (loan.getLoanDecisionState().equals(LoanDecisionState.PREPARE_AND_SIGN_CONTRACT.getValue())) {
            LoanRepaymentScheduleInstallment installment = loan.getRepaymentScheduleInstallments().get(0);
            BigDecimal emi = installment.getTotalPrincipalAndInterest(loan.getCurrency()).getAmount();
            dscr = emi.divide(netCashFlow, mc);
        }

        financialRatioData.setNetMargin(netMargin);
        financialRatioData.setRotation(rotation);
        financialRatioData.setLiquidity(liquidity);
        financialRatioData.setLeverage(leverage);
        financialRatioData.setCapitalization(capitalization);
        financialRatioData.setDscr(dscr);
        financialRatioData.setTotalIncome(totalIncome);
        financialRatioData.setTotalExpense(totalExpense);
        financialRatioData.setNetCashFlow(netCashFlow);
    }

    @Override
    public LoanFinancialRatioData findLoanFinancialRatioDataByLoanId(Long loanId) {
        this.context.authenticatedUser();
        final LoanFinancialRatioMapper rm = new LoanFinancialRatioMapper();

        final String sql = "select id, loan_id, cash as cash, inventory_stock as inventory_stock, receivables as receivables, chama_tontines as chama_tontines, "
                + "  other_current_assets as other_current_assets, total_current_assets as total_current_assets,  "
                + "  goods_bought_on_credit as goods_bought_on_credit, any_other_pending_payables as any_other_pending_payables, total_short_term as total_short_term, "
                + "  equipment_tools as equipment_tools, furniture as furniture, business_premises as business_premises,  "
                + "  other_fixed_assets as other_fixed_assets, total_fixed_assets as total_fixed_assets, total_assets as total_assets, equity as equity, "
                + "  unsecured_loans as unsecured_loans, secured_loans as secured_loans, total_long_term as total_long_term,  "
                + "  total_liabilities as total_liabilities, bss_deposits as bss_deposits, bss_withdrawals as bss_withdrawals, "
                + "  bss_monthly_turn_over as bss_monthly_turn_over, short_term_loans as short_term_loans  " + " FROM loan_balancesheet  "
                + " WHERE loan_id= ? " + " order by id desc limit 1 ";

        List<LoanFinancialRatioData> data = this.jdbcTemplate.query(sql, rm, loanId);
        if (!data.isEmpty()) {
            return data.get(0);
        } else {
            return null;
        }
    }

    private static final class LoanFinancialRatioMapper implements RowMapper<LoanFinancialRatioData> {

        @Override
        public LoanFinancialRatioData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long id = null;
            final Long loanId = rs.getLong("loan_id");

            final BigDecimal cash = rs.getBigDecimal("cash");
            final BigDecimal inventory_stock = rs.getBigDecimal("inventory_stock");
            final BigDecimal receivables = rs.getBigDecimal("receivables");
            final BigDecimal chama_tontines = rs.getBigDecimal("chama_tontines");
            final BigDecimal other_current_assets = rs.getBigDecimal("other_current_assets");
            final BigDecimal total_current_assets = rs.getBigDecimal("total_current_assets");
            final BigDecimal goods_bought_on_credit = rs.getBigDecimal("goods_bought_on_credit");
            final BigDecimal any_other_pending_payables = rs.getBigDecimal("any_other_pending_payables");
            final BigDecimal total_short_term = rs.getBigDecimal("total_short_term");
            final BigDecimal equipment_tools = rs.getBigDecimal("equipment_tools");
            final BigDecimal furniture = rs.getBigDecimal("furniture");
            final BigDecimal business_premises = rs.getBigDecimal("business_premises");
            final BigDecimal other_fixed_assets = rs.getBigDecimal("other_fixed_assets");
            final BigDecimal total_fixed_assets = rs.getBigDecimal("total_fixed_assets");
            final BigDecimal total_assets = rs.getBigDecimal("total_assets");
            final BigDecimal equity = rs.getBigDecimal("equity");
            final BigDecimal unsecured_loans = rs.getBigDecimal("unsecured_loans");
            final BigDecimal secured_loans = rs.getBigDecimal("secured_loans");
            final BigDecimal total_long_term = rs.getBigDecimal("total_long_term");
            final BigDecimal total_liabilities = rs.getBigDecimal("total_liabilities");
            final BigDecimal bss_deposits = rs.getBigDecimal("bss_deposits");
            final BigDecimal bss_withdrawals = rs.getBigDecimal("bss_withdrawals");
            final BigDecimal bss_monthly_turn_over = rs.getBigDecimal("bss_monthly_turn_over");
            final BigDecimal short_term_loans = rs.getBigDecimal("short_term_loans");

            return new LoanFinancialRatioData(id, loanId, cash, inventory_stock, receivables, chama_tontines, other_current_assets,
                    total_current_assets, goods_bought_on_credit, any_other_pending_payables, total_short_term, equipment_tools, furniture,
                    business_premises, other_fixed_assets, total_fixed_assets, total_assets, equity, unsecured_loans, secured_loans,
                    total_long_term, total_liabilities, bss_deposits, bss_withdrawals, bss_monthly_turn_over, short_term_loans);
        }
    }

    private static final class LoanCashFlowProjectionMapper implements RowMapper<LoanCashFlowProjectionData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanCashFlowProjectionMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String loanCashFlowProjection() {
            return "        proj.id AS id," + "       proj.cashflow_info_id AS cashflowInfoId, "
                    + "       proj.amount           AS amount, " + "       proj.schedule_id      AS scheduleInstallmentId, "
                    + "       proj.projection_rate      AS projectionRate, " + "       info.loan_id          AS loanId, "
                    + "        cashFlowT.code_value   as cashFlowType, " + "       particularT.code_value as particularType, "
                    + "       info." + sqlGenerator.escape("Name") + "              as name " + " FROM m_loan_cashflow_projection proj "
                    + "         INNER JOIN loan_cashflow_information info ON proj.cashflow_info_id = info.id "
                    + "         INNER JOIN m_code_value cashFlowT ON info." + sqlGenerator.escape("CashFlowType_cd_CashFlowType")
                    + " = cashFlowT.id " + "         INNER JOIN m_code_value particularT ON info."
                    + sqlGenerator.escape("ParticularType_cd_ParticularType") + " = particularT.id " + " WHERE info.loan_id = ? "
                    + " ORDER BY proj.id ASC ";
        }

        @Override
        public LoanCashFlowProjectionData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum) throws SQLException {
            final Long id = rs.getLong("id");
            final Long cashflowInfoId = rs.getLong("cashflowInfoId");
            final Long scheduleInstallmentId = rs.getLong("scheduleInstallmentId");
            final Long projectionRate = rs.getLong("projectionRate");
            final Long loanId = rs.getLong("loanId");
            final String cashFlowType = rs.getString("cashFlowType");
            final String particularType = rs.getString("particularType");
            final String name = rs.getString("name");

            BigDecimal amount = rs.getBigDecimal("amount");
            amount = amount.setScale(2, RoundingMode.DOWN);

            return new LoanCashFlowProjectionData(id, cashflowInfoId, scheduleInstallmentId, projectionRate, loanId, cashFlowType,
                    particularType, name, amount);
        }
    }

    private LoanNetCashFlowData generateNetCashFlow(List<LoanCashFlowData> cashFlowData, LoanNetCashFlowData netCashFlowData) {

        List<String> incomeParticularTypes = Arrays.asList("Sales Income", "Other Income");
        List<String> expenseParticularTypes = Arrays.asList("Purchases", "Business Expenses", "Household Expenses");

        BigDecimal totalIncomeMonth0 = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("INCOME") && incomeParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getMonth0).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalExpenseMonth0 = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("EXPENSE") && expenseParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getMonth0).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalIncomePreviousMonth1 = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("INCOME") && incomeParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getPreviousMonth1).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalExpensePreviousMonth1 = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("EXPENSE") && expenseParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getPreviousMonth1).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalIncomePreviousMonth2 = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("INCOME") && incomeParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getPreviousMonth2).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalExpensePreviousMonth2 = cashFlowData.stream().filter(
                cashFlow -> cashFlow.getCashFlowType().equals("EXPENSE") && expenseParticularTypes.contains(cashFlow.getParticularType()))
                .map(LoanCashFlowData::getPreviousMonth2).reduce(BigDecimal.ZERO, (a, b) -> a.add(b));

        BigDecimal totalIncomeMonth0Net = totalIncomeMonth0.subtract(totalExpenseMonth0);
        totalIncomeMonth0Net = totalIncomeMonth0Net.setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalIncomePreviousMonth1Net = totalIncomePreviousMonth1.subtract(totalExpensePreviousMonth1);
        totalIncomePreviousMonth1Net = totalIncomePreviousMonth1Net.setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalIncomePreviousMonth2Net = totalIncomePreviousMonth2.subtract(totalExpensePreviousMonth2);
        totalIncomePreviousMonth2Net = totalIncomePreviousMonth2Net.setScale(2, RoundingMode.HALF_UP);

        netCashFlowData.setMonth0(totalIncomeMonth0Net);
        netCashFlowData.setPreviousMonth1(totalIncomePreviousMonth1Net);
        netCashFlowData.setPreviousMonth2(totalIncomePreviousMonth2Net);

        return netCashFlowData;
    }

    @Override
    public Integer retriveGenericLoanCycle(final Long clientId) {
        final String sql = "Select COUNT(l.id) from m_loan l where l.client_id = ?  and l.loan_status_id IN (300,600,601,700)";
        return this.jdbcTemplate.queryForObject(sql, new Object[] { clientId }, Integer.class);
    }

    @Override
    public List<LoanTransactionNotPostedToOdooInstanceData> retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(LocalDate fromDate,
            LocalDate toDate, Long officeId, String currency) {
        return retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(fromDate, toDate, officeId, currency, null);
    }

    @Override
    public List<LoanTransactionNotPostedToOdooInstanceData> retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(LocalDate fromDate,
            LocalDate toDate, Long officeId, String currency, Long transactionId, Integer limit) {
        final LoanTransactionNotPostedToOdooInstanceMapper rm = new LoanTransactionNotPostedToOdooInstanceMapper(sqlGenerator);

        String sql = "select " + rm.loanTransactionNotPostedToOdoo();
        List<Object> params = new ArrayList<>();

        if (transactionId != null) {
            sql = sql + "AND gl.loan_transaction_id = ? ";
            params.add(transactionId);
        }
        if (fromDate != null) {
            sql = sql + "AND (mlt.transaction_date >= ? OR gl.correction_date >= ?) ";
            params.add(fromDate);
            params.add(fromDate);
        }
        if (toDate != null) {
            sql = sql + "AND (mlt.transaction_date <= ? OR gl.correction_date <= ?) ";
            params.add(toDate);
            params.add(toDate);
        }
        if (officeId != null) {
            sql = sql + "AND mc.office_id = ? ";
            params.add(officeId);
        }
        if (currency != null) {
            sql = sql + "AND ml.currency_code = ? ";
            params.add(currency);
        }

        sql = sql + "order by mlt.transaction_date DESC ";

        if (limit != null && limit > 0) {
            sql = sql + sqlGenerator.limit(limit);
        }

        return this.jdbcTemplate.query(sql, rm, params.toArray());
    }

    @Override
    public List<LoanTransactionNotPostedToOdooInstanceData> retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo(LocalDate fromDate,
            LocalDate toDate, Long officeId, String currency, Long transactionId) {
        final LoanTransactionNotPostedToOdooInstanceMapper rm = new LoanTransactionNotPostedToOdooInstanceMapper(sqlGenerator);

        String sql = "select " + rm.loanTransactionNotPostedToOdoo();
        List<Object> params = new ArrayList<>();

        if (transactionId != null) {
            sql = sql + "AND gl.loan_transaction_id = ? ";
            params.add(transactionId);
        }
        if (fromDate != null) {
            sql = sql + "AND (mlt.transaction_date >= ? OR gl.correction_date >= ?) ";
            params.add(fromDate);
            params.add(fromDate);
        }
        if (toDate != null) {
            sql = sql + "AND (mlt.transaction_date <= ? OR gl.correction_date <= ?) ";
            params.add(toDate);
            params.add(toDate);
        }
        if (officeId != null) {
            sql = sql + "AND mc.office_id = ? ";
            params.add(officeId);
        }
        if (currency != null) {
            sql = sql + "AND ml.currency_code = ? ";
            params.add(currency);
        }

        sql = sql + "order by mlt.transaction_date DESC ";

        return this.jdbcTemplate.query(sql, rm, params.toArray());
    }

    @Override
    public List<LoanTransactionNotPostedToOdooInstanceData> retrieveLoanTransactionWhoseJournalEntriesAreNotPostedToOdoo() {
        final LoanTransactionNotPostedToOdooInstanceMapper rm = new LoanTransactionNotPostedToOdooInstanceMapper(sqlGenerator);

        final String sql = "select " + rm.loanTransactionNotPostedToOdoo() + "order by mlt.transaction_date DESC ";

        return this.jdbcTemplate.query(sql, rm);
    }

    private static final class LoanTransactionNotPostedToOdooInstanceMapper
            implements RowMapper<LoanTransactionNotPostedToOdooInstanceData> {

        private final DatabaseSpecificSQLGenerator sqlGenerator;

        LoanTransactionNotPostedToOdooInstanceMapper(DatabaseSpecificSQLGenerator sqlGenerator) {
            this.sqlGenerator = sqlGenerator;
        }

        public String loanTransactionNotPostedToOdoo() {
            // LEFT JOIN address so loans without a client address are not permanently skipped from Odoo JE sync.
            return "DISTINCT gl.loan_transaction_id AS loanTransactionId, gl.entity_id AS loanId, ml.currency_code as currency, mlt.transaction_date as transactionDate, "
                    + "mlt.transaction_type_enum AS transactionType, mlt.is_reversed AS isReversed, ml.account_no as loanAccountNo, mc.office_id as office,ml.fund_id as fundId, ma.location "
                    + "FROM acc_gl_journal_entry gl " + "INNER JOIN m_loan_transaction mlt on gl.loan_transaction_id = mlt.id "
                    + "INNER JOIN m_loan ml on mlt.loan_id = ml.id " + "INNER JOIN m_client mc on ml.client_id = mc.id "
                    + "LEFT JOIN m_client_address mca on ml.client_id = mca.client_id "
                    + "LEFT JOIN m_address ma on mca.address_id  = ma.id " + "WHERE gl.is_oddo_posted = false "
                    + "AND mc.is_odoo_customer_posted = true " + "AND odoo_customer_id IS NOT NULL "
                    + "AND mlt.transaction_type_enum IN (1,2,4,5,6,8,9,10,19,20,26,27,31,32,33) " + "AND ml.currency_code NOT IN ('ETB') ";

        }

        @Override
        public LoanTransactionNotPostedToOdooInstanceData mapRow(final ResultSet rs, @SuppressWarnings("unused") final int rowNum)
                throws SQLException {
            final Long loanTransactionId = rs.getLong("loanTransactionId");
            final Long loanId = rs.getLong("loanId");
            final Long transactionType = rs.getLong("transactionType");
            final Boolean isReversed = rs.getBoolean("isReversed");
            final String loanAccountNo = rs.getString("loanAccountNo");
            final String office = rs.getString("office");
            final LocalDate transactionDate = rs.getDate("transactionDate").toLocalDate();
            final String currencyCode = rs.getString("currency");
            final String location = rs.getString("location");
            final Long fundId = rs.getLong("fundId");

            return new LoanTransactionNotPostedToOdooInstanceData(loanTransactionId, loanId, loanAccountNo, transactionType, isReversed,
                    office, transactionDate, currencyCode, location, fundId);
        }
    }

    @Override
    public List<Pair<Long, Long>> getLoansForReprocessing() {
        final String sql = "select l.id as reprocessId, l.loan_id as loanId from m_loan_transaction_reprocess l where is_processed = false and l.loan_id is not null";
        return jdbcTemplate.query(sql, (rs, rowNum) -> Pair.of(rs.getLong("reprocessId"), rs.getLong("loanId")));
    }

}
