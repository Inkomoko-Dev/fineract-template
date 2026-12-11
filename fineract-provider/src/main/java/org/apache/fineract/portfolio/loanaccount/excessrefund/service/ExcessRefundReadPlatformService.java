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
package org.apache.fineract.portfolio.loanaccount.excessrefund.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.OfficeHierarchyService;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRedrawAccount;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRedrawAccountRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.excessrefund.data.ExcessRefundData;
import org.apache.fineract.portfolio.loanaccount.excessrefund.domain.LoanExcessRefundPaymentMode;
import org.apache.fineract.portfolio.loanaccount.excessrefund.domain.LoanExcessRefundStatus;
import org.apache.fineract.portfolio.loanaccount.service.ClientBankDetailsResolver;
import org.apache.fineract.portfolio.paymenttype.service.PaymentTypeReadPlatformService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ExcessRefundReadPlatformService {

    private final PlatformSecurityContext context;
    private final JdbcTemplate jdbcTemplate;
    private final LoanRepositoryWrapper loanRepository;
    private final LoanRedrawAccountRepository loanRedrawAccountRepository;
    private final ClientBankDetailsResolver clientBankDetailsResolver;
    private final PaymentTypeReadPlatformService paymentTypeReadPlatformService;
    private final OfficeHierarchyService officeHierarchyService;

    public ExcessRefundData retrieveOne(final Long id) {
        final List<ExcessRefundData> results = queryRefunds(id, null, null, null);
        if (results.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.excess.refund.not.found", "Excess refund not found: " + id);
        }
        return results.get(0);
    }

    public Collection<ExcessRefundData> retrieveAll(final Long loanId, final Integer status, final Long batchId) {
        return queryRefunds(null, loanId, status, batchId);
    }

    private List<ExcessRefundData> queryRefunds(final Long id, final Long loanId, final Integer status, final Long batchId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("EXCESS_REFUND");
        final List<Long> officeIds = this.officeHierarchyService.getUserAccessibleOffices(user);
        if (officeIds.isEmpty()) {
            return List.of();
        }
        final ExcessRefundMapper mapper = new ExcessRefundMapper();
        final StringBuilder sql = new StringBuilder(mapper.schema());
        final Map<String, Object> params = new HashMap<>();
        sql.append(" where coalesce(l.office_id, lc.office_id, lg.office_id) in (:officeIds)");
        params.put("officeIds", officeIds);
        if (id != null) {
            sql.append(" and r.id = :id");
            params.put("id", id);
        }
        if (loanId != null) {
            sql.append(" and r.loan_id = :loanId");
            params.put("loanId", loanId);
        }
        if (status != null) {
            sql.append(" and r.status_enum = :status");
            params.put("status", status);
        }
        if (batchId != null) {
            sql.append(" and r.batch_id = :batchId");
            params.put("batchId", batchId);
        }
        sql.append(" order by r.submitted_at desc");
        return new NamedParameterJdbcTemplate(this.jdbcTemplate).query(sql.toString(), params, mapper);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> retrieveTemplate(final Long loanId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("EXCESS_REFUND");
        final Loan loan = this.loanRepository.findOneWithNotFoundDetection(loanId);
        return buildTemplate(loan, user);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> retrieveTemplateByAccountNo(final String accountNo) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasPermissionTo("READ_EXCESS_REFUND");
        if (StringUtils.isBlank(accountNo)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.id.invalid", "Loan account number is required.");
        }
        final Loan loan = this.loanRepository.findLoanAccountByAccountNumber(StringUtils.trim(accountNo));
        if (loan == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.id.invalid",
                    "Loan with account number " + accountNo + " does not exist.");
        }
        return buildTemplate(loan, user);
    }

    private Map<String, Object> buildTemplate(final Loan loan, final AppUser user) {
        final Long officeId = loan.getOfficeId();
        if (officeId == null || !this.officeHierarchyService.validateUserAccessToOffice(user, officeId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.excess.refund.office.denied",
                    "User does not have access to the loan office for this excess refund.");
        }
        final Map<String, Object> template = new HashMap<>();
        template.put("loanId", loan.getId());
        template.put("accountNo", loan.getAccountNumber());
        template.put("clientId", loan.getClientId());
        template.put("currencyCode", loan.getCurrencyCode());
        final BigDecimal totalOverpaid = loan.getTotalOverpaid() == null ? BigDecimal.ZERO : loan.getTotalOverpaid();
        final BigDecimal redrawBalance = this.loanRedrawAccountRepository.findByLoanId(loan.getId()).map(LoanRedrawAccount::getRedrawBalance)
                .orElse(BigDecimal.ZERO);
        template.put("totalOverpaid", totalOverpaid);
        template.put("redrawBalance", redrawBalance);
        template.put("fullySettled", loan.isSettledForExcessRefund());
        template.put("paymentModeOptions", List.of("MANUAL", "PAYMENT_HUB"));
        template.put("channelOptions", List.of("BANK_TRANSFER", "MOBILE_MONEY"));
        template.put("paymentTypeOptions", this.paymentTypeReadPlatformService.retrieveAllPaymentTypes());
        if (loan.getClient() != null) {
            template.put("clientDisplayName", loan.getClient().getDisplayName());
        }
        final ClientBankDetailsResolver.ResolvedClientPaymentDetails stored = this.clientBankDetailsResolver.resolve(loan.getClientId(),
                LoanDisbursementDetails.PaymentToType.CLIENT.getValue(), null, null, null);
        template.put("clientPhoneNumber", stored.getClientPhoneNumber());
        template.put("clientAccountNumber", stored.getClientAccountNumber());
        template.put("clientBankName", stored.getClientBankName());
        return template;
    }

    public String exportCsv(final Integer status) {
        this.context.authenticatedUser().validateHasReadPermission("EXCESS_REFUND");
        final Collection<ExcessRefundData> rows = retrieveAll(null, status, null);
        final StringBuilder csv = new StringBuilder(
                "id,loanId,loanAccountNo,clientId,clientDisplayName,amount,currency,status,paymentMode,channel,accountOrMsisdn,paymentReference,hubRequestId,manualPaymentRef,paidOn,submittedAt\n");
        for (final ExcessRefundData row : rows) {
            final BeneficiaryExportFields beneficiary = parseBeneficiaryExportFields(row.getBeneficiaryJson());
            final String paymentReference = StringUtils.defaultIfBlank(row.getManualPaymentRef(), row.getHubTransactionRef());
            csv.append(row.getId()).append(',').append(row.getLoanId()).append(',').append(nullToEmpty(row.getLoanAccountNo())).append(',')
                    .append(row.getClientId()).append(',').append(nullToEmpty(row.getClientDisplayName())).append(',')
                    .append(row.getAmount()).append(',').append(row.getCurrencyCode()).append(',').append(row.getStatusLabel()).append(',')
                    .append(row.getPaymentModeLabel()).append(',').append(nullToEmpty(beneficiary.channel)).append(',')
                    .append(nullToEmpty(beneficiary.accountOrMsisdn)).append(',').append(nullToEmpty(paymentReference)).append(',')
                    .append(nullToEmpty(row.getHubRequestId())).append(',').append(nullToEmpty(row.getManualPaymentRef())).append(',')
                    .append(row.getPaidOn() == null ? "" : row.getPaidOn()).append(',')
                    .append(row.getSubmittedAt() == null ? "" : row.getSubmittedAt()).append('\n');
        }
        return csv.toString();
    }

    private static BeneficiaryExportFields parseBeneficiaryExportFields(final String beneficiaryJson) {
        if (StringUtils.isBlank(beneficiaryJson)) {
            return new BeneficiaryExportFields(null, null);
        }
        try {
            final JsonElement parsed = JsonParser.parseString(beneficiaryJson);
            if (!parsed.isJsonObject()) {
                return new BeneficiaryExportFields(null, null);
            }
            final JsonObject root = parsed.getAsJsonObject();
            final JsonObject payload = ExcessRefundBeneficiaryJson.resolvePayload(root);
            final String channel = jsonString(payload, "channel");
            String accountOrMsisdn = null;
            if ("MOBILE_MONEY".equalsIgnoreCase(channel)) {
                accountOrMsisdn = jsonString(payload, "msisdn");
            } else if ("BANK_TRANSFER".equalsIgnoreCase(channel)) {
                accountOrMsisdn = jsonString(payload, "accountNumber");
            }
            return new BeneficiaryExportFields(channel, accountOrMsisdn);
        } catch (RuntimeException ex) {
            return new BeneficiaryExportFields(null, null);
        }
    }

    private static String jsonString(final JsonObject object, final String field) {
        if (object == null || !object.has(field) || object.get(field).isJsonNull()) {
            return null;
        }
        return StringUtils.trimToNull(object.get(field).getAsString());
    }

    private static final class BeneficiaryExportFields {

        private final String channel;
        private final String accountOrMsisdn;

        private BeneficiaryExportFields(final String channel, final String accountOrMsisdn) {
            this.channel = channel;
            this.accountOrMsisdn = accountOrMsisdn;
        }
    }

    private static String nullToEmpty(final String value) {
        return value == null ? "" : value.replace(',', ' ');
    }

    private static final class ExcessRefundMapper implements RowMapper<ExcessRefundData> {

        public String schema() {
            return "select r.id as id, r.loan_id as loanId, l.account_no as loanAccountNo, r.client_id as clientId, "
                    + "c.display_name as clientDisplayName, r.batch_id as batchId, r.amount as amount, r.currency_code as currencyCode, "
                    + "r.payment_mode_enum as paymentMode, r.payment_type_id as paymentTypeId, r.status_enum as status, "
                    + "r.beneficiary_json as beneficiaryJson, r.hub_request_id as hubRequestId, r.hub_transaction_ref as hubTransactionRef, "
                    + "r.manual_payment_ref as manualPaymentRef, r.paid_on as paidOn, r.submitted_by as submittedById, "
                    + "u.username as submittedByUsername, r.submitted_at as submittedAt, r.approved_by as approvedById, "
                    + "r.approved_at as approvedAt, r.posted_transaction_id as postedTransactionId, r.failure_reason as failureReason, "
                    + "l.total_overpaid_derived as loanTotalOverpaid "
                    + "from m_loan_excess_refund r "
                    + "join m_loan l on l.id = r.loan_id "
                    + "left join m_client c on c.id = r.client_id "
                    + "left join m_client lc on lc.id = l.client_id "
                    + "left join m_group lg on lg.id = l.group_id "
                    + "left join m_appuser u on u.id = r.submitted_by";
        }

        @Override
        public ExcessRefundData mapRow(final ResultSet rs, final int rowNum) throws SQLException {
            final Integer status = JdbcSupport.getInteger(rs, "status");
            final Integer paymentMode = JdbcSupport.getInteger(rs, "paymentMode");
            final LoanExcessRefundStatus statusEnum = LoanExcessRefundStatus.fromInt(status);
            final LoanExcessRefundPaymentMode modeEnum = LoanExcessRefundPaymentMode.fromInt(paymentMode);
            final LocalDate paidOn = JdbcSupport.getLocalDate(rs, "paidOn");
            final LocalDateTime submittedAt = rs.getTimestamp("submittedAt") == null ? null
                    : rs.getTimestamp("submittedAt").toLocalDateTime();
            final LocalDateTime approvedAt = rs.getTimestamp("approvedAt") == null ? null
                    : rs.getTimestamp("approvedAt").toLocalDateTime();
            return ExcessRefundData.builder().id(rs.getLong("id")).loanId(rs.getLong("loanId")).loanAccountNo(rs.getString("loanAccountNo"))
                    .clientId(rs.getLong("clientId")).clientDisplayName(rs.getString("clientDisplayName"))
                    .batchId(JdbcSupport.getLong(rs, "batchId")).amount(rs.getBigDecimal("amount")).currencyCode(rs.getString("currencyCode"))
                    .paymentMode(paymentMode).paymentModeLabel(modeEnum == null ? null : modeEnum.name()).paymentTypeId(JdbcSupport.getLong(rs, "paymentTypeId"))
                    .status(status).statusLabel(statusEnum == null ? null : statusEnum.name()).beneficiaryJson(rs.getString("beneficiaryJson"))
                    .hubRequestId(rs.getString("hubRequestId")).hubTransactionRef(rs.getString("hubTransactionRef"))
                    .manualPaymentRef(rs.getString("manualPaymentRef")).paidOn(paidOn).submittedById(JdbcSupport.getLong(rs, "submittedById"))
                    .submittedByUsername(rs.getString("submittedByUsername")).submittedAt(submittedAt)
                    .approvedById(JdbcSupport.getLong(rs, "approvedById")).approvedAt(approvedAt)
                    .postedTransactionId(JdbcSupport.getLong(rs, "postedTransactionId")).failureReason(rs.getString("failureReason"))
                    .loanTotalOverpaid(rs.getBigDecimal("loanTotalOverpaid")).build();
        }
    }
}
