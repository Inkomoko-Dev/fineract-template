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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.AbstractPersistableCustom;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.service.OfficeHierarchyService;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.excessrefund.domain.LoanExcessRefund;
import org.apache.fineract.portfolio.loanaccount.excessrefund.domain.LoanExcessRefundStatus;
import org.apache.fineract.portfolio.loanaccount.excessrefund.repository.LoanExcessRefundRepository;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ExcessRefundWritePlatformServiceTest {

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private LoanRepositoryWrapper loanRepository;
    @Mock
    private LoanExcessRefundRepository refundRepository;
    @Mock
    private NoteRepository noteRepository;
    @Mock
    private FromJsonHelper fromJsonHelper;
    @Mock
    private ExcessRefundGlPoster glPoster;
    @Mock
    private ExcessRefundPaymentHubService paymentHubService;
    @Mock
    private OfficeHierarchyService officeHierarchyService;
    @Mock
    private AppUser checker;

    @InjectMocks
    private ExcessRefundWritePlatformService service;

    private static final Long LOAN_ID = 5L;
    private static final Long LOAN_CLIENT_ID = 42L;
    private static final Long OTHER_CLIENT_ID = 999L;
    private static final Long OTHER_LOAN_ID = 77L;

    @BeforeEach
    void setUp() {
        when(this.context.authenticatedUser()).thenReturn(this.checker);
        lenient().when(this.checker.getId()).thenReturn(2L);
        lenient().when(this.checker.getUsername()).thenReturn("checker");
    }

    @AfterEach
    void clearTenant() {
        ThreadLocalContextUtil.clear();
    }

    @Test
    void approveRejectsWhenSameAsMaker() throws Exception {
        final LoanExcessRefund refund = new LoanExcessRefund();
        setEntityId(refund, 10L);
        refund.setLoanId(5L);
        refund.setStatus(LoanExcessRefundStatus.PENDING_APPROVAL);
        refund.setSubmittedBy(this.checker);
        refund.setSubmittedAt(LocalDateTime.of(2026, 9, 30, 12, 0));
        when(this.refundRepository.findById(10L)).thenReturn(java.util.Optional.of(refund));

        final JsonCommand command = JsonCommand.fromExistingCommand(1L, "{}", JsonParser.parseString("{}"), this.fromJsonHelper,
                "EXCESS_REFUND", 10L, null, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> this.service.approve(command)).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasMessageContaining("Maker and checker");
        verify(this.refundRepository, never()).saveAndFlush(any());
    }

    @Test
    void postRejectsWhenNotPaid() throws Exception {
        final LoanExcessRefund refund = new LoanExcessRefund();
        setEntityId(refund, 11L);
        refund.setLoanId(5L);
        refund.setStatus(LoanExcessRefundStatus.APPROVED);
        when(this.refundRepository.findById(11L)).thenReturn(java.util.Optional.of(refund));

        final JsonCommand command = JsonCommand.fromExistingCommand(1L, "{}", JsonParser.parseString("{}"), this.fromJsonHelper,
                "EXCESS_REFUND", 11L, null, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> this.service.post(command)).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasMessageContaining("invalid status");
        verify(this.glPoster, never()).post(any(), any(), any(), any(), any());
    }

    @Test
    void approveRejectsWhenAlreadyPaid() throws Exception {
        final LoanExcessRefund refund = new LoanExcessRefund();
        setEntityId(refund, 12L);
        refund.setLoanId(5L);
        refund.setStatus(LoanExcessRefundStatus.PAID);
        when(this.refundRepository.findById(12L)).thenReturn(java.util.Optional.of(refund));

        final JsonCommand command = JsonCommand.fromExistingCommand(1L, "{}", JsonParser.parseString("{}"), this.fromJsonHelper,
                "EXCESS_REFUND", 12L, null, null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> this.service.approve(command)).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasMessageContaining("invalid status");
        verify(this.refundRepository, never()).saveAndFlush(any());
    }

    @Test
    void createKeepsExcessOnThatLoansCustomerAndDoesNotDeposit() throws Exception {
        useTenant();
        stubJsonReads();
        closedOverpaidLoan(new BigDecimal("100.00"));

        final String json = "{" + "\"loanId\":5,\"clientId\":999,\"savingsAccountId\":888,\"targetLoanId\":77,"
                + "\"amount\":40.00,\"locale\":\"en\",\"paymentMode\":\"MANUAL\",\"paymentTypeId\":1,"
                + "\"beneficiary\":{\"channel\":\"MOBILE_MONEY\",\"msisdn\":\"250788000000\",\"beneficiaryName\":\"Loan Customer\"}"
                + "}";

        final CommandProcessingResult result = this.service.create(command(json, null));

        final ArgumentCaptor<LoanExcessRefund> saved = ArgumentCaptor.forClass(LoanExcessRefund.class);
        verify(this.refundRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getLoanId()).isEqualTo(LOAN_ID);
        assertThat(saved.getValue().getClientId()).isEqualTo(LOAN_CLIENT_ID);
        assertThat(saved.getValue().getClientId()).isNotEqualTo(OTHER_CLIENT_ID);
        assertThat(saved.getValue().getLoanId()).isNotEqualTo(OTHER_LOAN_ID);
        assertThat(saved.getValue().getAmount()).isEqualByComparingTo("40.00");
        assertThat(saved.getValue().getStatus()).isEqualTo(LoanExcessRefundStatus.PENDING_APPROVAL);
        assertThat(saved.getValue().getBeneficiaryJson()).contains("MOBILE_MONEY").doesNotContain("savings");
        assertThat(result.getLoanId()).isEqualTo(LOAN_ID);
        assertThat(result.getClientId()).isEqualTo(LOAN_CLIENT_ID);
        assertThat(result.getChanges()).containsEntry("status", "PENDING_APPROVAL");
        verifyNoInteractions(this.glPoster);
        verifyNoInteractions(this.paymentHubService);
    }

    @Test
    void createRejectsAmountAboveThatLoansOverpayment() {
        stubJsonReads();
        closedOverpaidLoan(new BigDecimal("100.00"));

        final String json = refundJson("150.00", "MOBILE_MONEY");

        assertThatThrownBy(() -> this.service.create(command(json, null))).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasMessageContaining("overpayment");
        verify(this.refundRepository, never()).saveAndFlush(any());
        verifyNoInteractions(this.glPoster);
    }

    @Test
    void createRejectsWhenThatLoanHasNoOverpayment() {
        stubJsonReads();
        closedOverpaidLoan(null);

        assertThatThrownBy(() -> this.service.create(command(refundJson("10.00", "MOBILE_MONEY"), null)))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("overpayment");
        verify(this.refundRepository, never()).saveAndFlush(any());
        verifyNoInteractions(this.glPoster);
    }

    @Test
    void createRejectsASavingsDepositChannel() {
        stubJsonReads();
        closedOverpaidLoan(new BigDecimal("100.00"));

        assertThatThrownBy(() -> this.service.create(command(refundJson("10.00", "SAVINGS"), null)))
                .isInstanceOf(GeneralPlatformDomainRuleException.class).hasMessageContaining("BANK_TRANSFER");
        verify(this.refundRepository, never()).saveAndFlush(any());
        verifyNoInteractions(this.glPoster);
        verifyNoInteractions(this.paymentHubService);
    }

    @Test
    void approveByDifferentUserDoesNotPostToGeneralLedger() throws Exception {
        useTenant();
        final Loan loan = closedOverpaidLoan(new BigDecimal("100.00"));
        when(this.officeHierarchyService.validateUserAccessToOffice(this.checker, 7L)).thenReturn(true);

        final AppUser maker = mock(AppUser.class);
        when(maker.getId()).thenReturn(1L);
        final LoanExcessRefund refund = pendingRefund(10L, maker);
        when(this.refundRepository.findById(10L)).thenReturn(java.util.Optional.of(refund));

        final CommandProcessingResult result = this.service.approve(command("{}", 10L));

        assertThat(refund.getStatus()).isEqualTo(LoanExcessRefundStatus.APPROVED);
        assertThat(refund.getApprovedBy()).isSameAs(this.checker);
        assertThat(result.getClientId()).isEqualTo(loan.getClientId());
        assertThat(result.getLoanId()).isEqualTo(LOAN_ID);
        verify(this.refundRepository).saveAndFlush(refund);
        verifyNoInteractions(this.glPoster);
        verifyNoInteractions(this.paymentHubService);
    }

    @Test
    void recordPaymentDoesNotPostToGeneralLedger() throws Exception {
        useTenant();
        stubJsonReads();
        closedOverpaidLoan(new BigDecimal("100.00"));
        final LoanExcessRefund refund = pendingRefund(11L, mock(AppUser.class));
        refund.setStatus(LoanExcessRefundStatus.APPROVED);
        when(this.refundRepository.findById(11L)).thenReturn(java.util.Optional.of(refund));

        final String json = "{\"paymentReference\":\"CASH-1\",\"paidOn\":\"2026-09-30\"}";
        final CommandProcessingResult result = this.service.recordPayment(command(json, 11L));

        assertThat(refund.getStatus()).isEqualTo(LoanExcessRefundStatus.PAID);
        assertThat(refund.getManualPaymentRef()).isEqualTo("CASH-1");
        assertThat(result.getLoanId()).isEqualTo(LOAN_ID);
        assertThat(result.getClientId()).isEqualTo(LOAN_CLIENT_ID);
        verifyNoInteractions(this.glPoster);
        verifyNoInteractions(this.paymentHubService);
    }

    @Test
    void postWhilePendingApprovalDoesNotPostToGeneralLedger() throws Exception {
        final LoanExcessRefund refund = pendingRefund(13L, mock(AppUser.class));
        when(this.refundRepository.findById(13L)).thenReturn(java.util.Optional.of(refund));

        assertThatThrownBy(() -> this.service.post(command("{}", 13L))).isInstanceOf(GeneralPlatformDomainRuleException.class)
                .hasMessageContaining("invalid status");
        verify(this.glPoster, never()).post(any(), any(), any(), any(), any());
        verifyNoInteractions(this.paymentHubService);
    }

    @Test
    void postAfterPaymentPostsOnlyThatLoansCreditBalance() throws Exception {
        useTenant();
        stubJsonReads();
        closedOverpaidLoan(new BigDecimal("100.00"));
        final LoanExcessRefund refund = pendingRefund(14L, mock(AppUser.class));
        refund.setStatus(LoanExcessRefundStatus.PAID);
        refund.setAmount(new BigDecimal("40.00"));
        refund.setPaidOn(LocalDate.of(2026, 9, 30));
        refund.setClientId(LOAN_CLIENT_ID);
        when(this.refundRepository.findById(14L)).thenReturn(java.util.Optional.of(refund));
        when(this.glPoster.post(eq(LOAN_ID), eq(LocalDate.of(2026, 10, 1)),
                argThat(amount -> amount != null && amount.compareTo(new BigDecimal("40.00")) == 0), anyString(), isNull()))
                        .thenReturn(77L);

        final String json = "{\"loanId\":77,\"clientId\":999,\"savingsAccountId\":888,\"amount\":1.00,"
                + "\"transactionDate\":\"2026-10-01\",\"dateFormat\":\"yyyy-MM-dd\",\"locale\":\"en\"}";
        final CommandProcessingResult result = this.service.post(command(json, 14L));

        assertThat(refund.getStatus()).isEqualTo(LoanExcessRefundStatus.POSTED);
        assertThat(refund.getPostedTransactionId()).isEqualTo(77L);
        assertThat(result.getLoanId()).isEqualTo(LOAN_ID);
        assertThat(result.getClientId()).isEqualTo(LOAN_CLIENT_ID);
        verify(this.glPoster).post(eq(LOAN_ID), eq(LocalDate.of(2026, 10, 1)),
                argThat(amount -> amount.compareTo(new BigDecimal("40.00")) == 0), anyString(), isNull());
        verify(this.loanRepository, never()).findOneWithNotFoundDetection(OTHER_LOAN_ID);
        verifyNoInteractions(this.paymentHubService);
    }

    private Loan closedOverpaidLoan(final BigDecimal totalOverpaid) {
        final Loan loan = mock(Loan.class);
        lenient().when(loan.getId()).thenReturn(LOAN_ID);
        lenient().when(loan.getClientId()).thenReturn(LOAN_CLIENT_ID);
        lenient().when(loan.getOfficeId()).thenReturn(7L);
        lenient().when(loan.getCurrencyCode()).thenReturn("RWF");
        lenient().when(loan.getTotalOverpaid()).thenReturn(totalOverpaid);
        lenient().when(this.loanRepository.findOneWithNotFoundDetection(LOAN_ID)).thenReturn(loan);
        return loan;
    }

    private LoanExcessRefund pendingRefund(final Long refundId, final AppUser maker) throws Exception {
        final LoanExcessRefund refund = new LoanExcessRefund();
        setEntityId(refund, refundId);
        refund.setLoanId(LOAN_ID);
        refund.setClientId(LOAN_CLIENT_ID);
        refund.setAmount(new BigDecimal("40.00"));
        refund.setStatus(LoanExcessRefundStatus.PENDING_APPROVAL);
        refund.setSubmittedBy(maker);
        refund.setSubmittedAt(LocalDateTime.of(2026, 9, 30, 12, 0));
        return refund;
    }

    private void stubJsonReads() {
        lenient().when(this.fromJsonHelper.parameterExists(anyString(), any())).thenAnswer(invocation -> {
            final JsonElement element = invocation.getArgument(1);
            final String name = invocation.getArgument(0);
            return element != null && element.isJsonObject() && element.getAsJsonObject().has(name);
        });
        lenient().when(this.fromJsonHelper.extractStringNamed(anyString(), any())).thenAnswer(
                invocation -> readPrimitive(invocation.getArgument(1), invocation.getArgument(0)));
        lenient().when(this.fromJsonHelper.extractLongNamed(anyString(), any())).thenAnswer(invocation -> {
            final String raw = readPrimitive(invocation.getArgument(1), invocation.getArgument(0));
            return raw == null ? null : new BigDecimal(raw).longValue();
        });
        lenient().when(this.fromJsonHelper.extractBigDecimalWithLocaleNamed(anyString(), any())).thenAnswer(invocation -> {
            final String raw = readPrimitive(invocation.getArgument(1), invocation.getArgument(0));
            return raw == null ? null : new BigDecimal(raw);
        });
        lenient().when(this.fromJsonHelper.extractLocalDateNamed(anyString(), any())).thenAnswer(invocation -> {
            final String raw = readPrimitive(invocation.getArgument(1), invocation.getArgument(0));
            return raw == null ? null : LocalDate.parse(raw);
        });
    }

    private static String readPrimitive(final JsonElement element, final String name) {
        if (element == null || !element.isJsonObject() || !element.getAsJsonObject().has(name)
                || element.getAsJsonObject().get(name).isJsonNull() || !element.getAsJsonObject().get(name).isJsonPrimitive()) {
            return null;
        }
        return element.getAsJsonObject().get(name).getAsString();
    }

    private static String refundJson(final String amount, final String channel) {
        return "{\"loanId\":5,\"clientId\":999,\"savingsAccountId\":888,\"amount\":" + amount
                + ",\"locale\":\"en\",\"paymentMode\":\"MANUAL\",\"paymentTypeId\":1," + "\"beneficiary\":{\"channel\":\"" + channel
                + "\",\"msisdn\":\"250788000000\",\"beneficiaryName\":\"Loan Customer\"}}";
    }

    private JsonCommand command(final String json, final Long resourceId) {
        return JsonCommand.fromExistingCommand(1L, json, JsonParser.parseString(json), this.fromJsonHelper, "EXCESS_REFUND", resourceId,
                null, null, null, null, null, null, null, null, null, null);
    }

    private static void useTenant() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
    }

    private static void setEntityId(final AbstractPersistableCustom entity, final Long id) throws Exception {
        final Method setId = AbstractPersistableCustom.class.getDeclaredMethod("setId", Long.class);
        setId.setAccessible(true);
        setId.invoke(entity, id);
    }
}
