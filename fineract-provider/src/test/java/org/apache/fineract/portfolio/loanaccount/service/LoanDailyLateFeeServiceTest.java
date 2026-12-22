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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.data.CurrencyData;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.account.domain.AccountTransferRepository;
import org.apache.fineract.portfolio.businessevent.domain.loan.LoanApplyOverdueChargeBusinessEvent;
import org.apache.fineract.portfolio.businessevent.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleHistoryWritePlatformService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * What remains of the daily late-fee service after CGLT-852 (18 Dec 2026): the manual-penalty cap, and finishing a run of
 * the per-installment overdue penalty job.
 */
class LoanDailyLateFeeServiceTest {

    private static final BigDecimal DISBURSED_PRINCIPAL = new BigDecimal("5000");
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 12, 18);
    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;
    private LoanRepositoryWrapper loanRepositoryWrapper;
    private JournalEntryWritePlatformService journalEntryWritePlatformService;
    private BusinessEventNotifierService businessEventNotifierService;
    private LoanDailyLateFeeService service;
    private Loan loan;
    private List<LoanRepaymentScheduleInstallment> installments;

    @BeforeEach
    void setUp() {
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE)));

        this.loan = mock(Loan.class);
        this.installments = new ArrayList<>();
        this.installments.add(new LoanRepaymentScheduleInstallment(this.loan, 1, LocalDate.of(2026, 9, 20), LocalDate.of(2026, 10, 20),
                DISBURSED_PRINCIPAL, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, null));
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.isInterestRecalculationEnabled()).thenReturn(false);
        when(this.loan.getCurrency()).thenReturn(KES);
        when(this.loan.getDisbursedAmount()).thenReturn(DISBURSED_PRINCIPAL);
        when(this.loan.repaymentScheduleDetail()).thenReturn(detail);
        when(this.loan.getRepaymentScheduleInstallments()).thenReturn(this.installments);
        when(this.loan.fetchRepaymentScheduleInstallment(1)).thenAnswer(invocation -> this.installments.get(0));
        when(this.loan.fetchInterestRecalculateFromDate()).thenReturn(BUSINESS_DATE);
        when(this.loan.reprocessTransactions()).thenReturn(null);

        final ApplicationCurrency applicationCurrency = mock(ApplicationCurrency.class);
        when(applicationCurrency.toData()).thenReturn(new CurrencyData("KES", "Kenyan Shilling", 2, 0, "KSh", "currency.KES"));
        final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository = mock(ApplicationCurrencyRepositoryWrapper.class);
        when(applicationCurrencyRepository.findOneWithNotFoundDetection(any(MonetaryCurrency.class))).thenReturn(applicationCurrency);

        this.loanRepositoryWrapper = mock(LoanRepositoryWrapper.class);
        this.journalEntryWritePlatformService = mock(JournalEntryWritePlatformService.class);
        this.businessEventNotifierService = mock(BusinessEventNotifierService.class);
        this.service = new LoanDailyLateFeeService(this.loanRepositoryWrapper, mock(LoanTransactionRepository.class),
                applicationCurrencyRepository, this.journalEntryWritePlatformService, mock(AccountTransferRepository.class),
                this.businessEventNotifierService, mock(LoanUtilService.class), mock(LoanScheduleHistoryWritePlatformService.class),
                mock(LoanAccountDomainService.class));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
        ThreadLocalContextUtil.clearTenant();
    }

    @Test
    void manualPenaltyChargeBreachingCapIsRejected() {
        withExistingPenalties(new BigDecimal("4980"));

        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> this.service.validatePenaltyChargeAgainstCap(this.loan, new BigDecimal("30")));
    }

    @Test
    void manualPenaltyChargeUpToCapIsAllowed() {
        withExistingPenalties(new BigDecimal("4980"));

        assertDoesNotThrow(() -> this.service.validatePenaltyChargeAgainstCap(this.loan, new BigDecimal("20")));
    }

    @Test
    void penaltyJobCanAddOnlyWhatIsLeftUnderTheCap() {
        withExistingPenalties(new BigDecimal("4980"));

        assertEquals(0, new BigDecimal("20").compareTo(this.service.remainingPenaltyCap(this.loan)));
    }

    @Test
    void penaltyJobCanAddNothingOnceTheCapIsReached() {
        withExistingPenalties(new BigDecimal("5000"));
        assertEquals(0, BigDecimal.ZERO.compareTo(this.service.remainingPenaltyCap(this.loan)));

        withExistingPenalties(new BigDecimal("6200"));
        assertEquals(0, BigDecimal.ZERO.compareTo(this.service.remainingPenaltyCap(this.loan)));
    }

    @Test
    void finishingAJobRunReplaysSavesPostsGlAndNotifies() {
        this.service.finalizeOverdueCharges(this.loan, new ArrayList<>(), new ArrayList<>(), false, LocalDate.of(2026, 10, 26),
                LocalDate.of(2026, 10, 26));

        verify(this.loan).reprocessTransactions();
        verify(this.loanRepositoryWrapper).save(this.loan);
        verify(this.journalEntryWritePlatformService).createJournalEntriesForLoan(any());
        verify(this.businessEventNotifierService).notifyPostBusinessEvent(any(LoanApplyOverdueChargeBusinessEvent.class));
    }

    @Test
    void penaltyAfterTheLastDueDateGetsARowOfItsOwn() {
        LoanDailyLateFeeService.addInstallmentIfPenaltyAppliedAfterLastDueDate(this.loan, LocalDate.of(2026, 11, 26));

        verify(this.loan).addLoanRepaymentScheduleInstallment(any(LoanRepaymentScheduleInstallment.class));
    }

    @Test
    void penaltyInsideTheScheduleAddsNoRow() {
        LoanDailyLateFeeService.addInstallmentIfPenaltyAppliedAfterLastDueDate(this.loan, LocalDate.of(2026, 10, 20));

        verify(this.loan, never()).addLoanRepaymentScheduleInstallment(any(LoanRepaymentScheduleInstallment.class));
    }

    private void withExistingPenalties(final BigDecimal amount) {
        final LoanCharge existing = mock(LoanCharge.class);
        when(existing.isPenaltyCharge()).thenReturn(true);
        when(existing.isActive()).thenReturn(true);
        when(existing.amount()).thenReturn(amount);
        final Set<LoanCharge> charges = new HashSet<>();
        charges.add(existing);
        when(this.loan.charges()).thenReturn(charges);
    }
}
