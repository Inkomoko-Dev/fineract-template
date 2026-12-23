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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.organisation.holiday.domain.Holiday;
import org.apache.fineract.organisation.holiday.domain.HolidayRepositoryWrapper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

class ApplyHolidaysToLoansJobTest {

    private static final Long HOLIDAY_ID = 9L;
    private static final Long OFFICE_ID = 1L;
    private static final LocalDate HOLIDAY_FROM_DATE = LocalDate.of(2026, 12, 25);
    private static final List<Integer> LOAN_STATUSES = List.of(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue(),
            LoanStatus.APPROVED.getValue(), LoanStatus.ACTIVE.getValue());

    private LoanWritePlatformServiceJpaRepositoryImpl service;
    private ConfigurationDomainService configurationDomainService;
    private HolidayRepositoryWrapper holidayRepository;
    private LoanRepository loanRepository;
    private LoanRepositoryWrapper loanRepositoryWrapper;
    private LoanUtilService loanUtilService;
    private PlatformTransactionManager transactionManager;
    private TransactionStatus transactionStatus;
    private Holiday holiday;

    @BeforeEach
    void setUp() {
        this.service = mock(LoanWritePlatformServiceJpaRepositoryImpl.class, CALLS_REAL_METHODS);
        this.configurationDomainService = mock(ConfigurationDomainService.class);
        this.holidayRepository = mock(HolidayRepositoryWrapper.class);
        this.loanRepository = mock(LoanRepository.class);
        this.loanRepositoryWrapper = mock(LoanRepositoryWrapper.class);
        this.loanUtilService = mock(LoanUtilService.class);
        this.transactionManager = mock(PlatformTransactionManager.class);
        this.transactionStatus = mock(TransactionStatus.class);
        this.holiday = mock(Holiday.class);

        final Office office = mock(Office.class);
        when(office.getId()).thenReturn(OFFICE_ID);
        when(this.holiday.getId()).thenReturn(HOLIDAY_ID);
        when(this.holiday.getOffices()).thenReturn(Set.of(office));
        when(this.holiday.getFromDateLocalDate()).thenReturn(HOLIDAY_FROM_DATE);
        when(this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled()).thenReturn(true);
        when(this.holidayRepository.findUnprocessed()).thenReturn(List.of(this.holiday));
        when(this.holidayRepository.findOneWithNotFoundDetection(HOLIDAY_ID)).thenReturn(this.holiday);
        when(this.transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(this.transactionStatus);

        ReflectionTestUtils.setField(this.service, "configurationDomainService", this.configurationDomainService);
        ReflectionTestUtils.setField(this.service, "holidayRepository", this.holidayRepository);
        ReflectionTestUtils.setField(this.service, "loanRepository", this.loanRepository);
        ReflectionTestUtils.setField(this.service, "loanRepositoryWrapper", this.loanRepositoryWrapper);
        ReflectionTestUtils.setField(this.service, "loanUtilService", this.loanUtilService);
        ReflectionTestUtils.setField(this.service, "transactionManager", this.transactionManager);
    }

    @Test
    void applyHolidaysToLoansPagesCandidateLoansAndMarksHolidayProcessedAfterTheLastPage() {
        final Loan firstLoan = mock(Loan.class);
        final Loan secondLoan = mock(Loan.class);
        when(this.loanRepository.findHolidayCandidateLoanIds(eq(List.of(OFFICE_ID)), eq(LOAN_STATUSES), eq(HOLIDAY_FROM_DATE), eq(0L),
                eq(PageRequest.of(0, 200)))).thenReturn(List.of(10L, 20L));
        when(this.loanRepository.findHolidayCandidateLoanIds(eq(List.of(OFFICE_ID)), eq(LOAN_STATUSES), eq(HOLIDAY_FROM_DATE), eq(20L),
                eq(PageRequest.of(0, 200)))).thenReturn(List.of(30L));
        when(this.loanRepository.findHolidayCandidateLoanIds(eq(List.of(OFFICE_ID)), eq(LOAN_STATUSES), eq(HOLIDAY_FROM_DATE), eq(30L),
                eq(PageRequest.of(0, 200)))).thenReturn(List.of());
        when(this.loanRepositoryWrapper.findByIdsWithRepaymentSchedule(List.of(10L, 20L))).thenReturn(List.of(firstLoan, secondLoan));
        when(this.loanRepositoryWrapper.findByIdsWithRepaymentSchedule(List.of(30L))).thenReturn(List.of(mock(Loan.class)));

        this.service.applyHolidaysToLoans();

        verify(this.loanRepositoryWrapper, never()).findByClientOfficeIdsAndLoanStatus(anyCollection(), anyCollection());
        verify(this.loanRepositoryWrapper, never()).findByGroupOfficeIdsAndLoanStatus(anyCollection(), anyCollection());
        verify(firstLoan).applyHolidayToRepaymentScheduleDates(this.holiday, this.loanUtilService);
        verify(secondLoan).applyHolidayToRepaymentScheduleDates(this.holiday, this.loanUtilService);

        final InOrder order = inOrder(this.loanRepositoryWrapper, this.holiday, this.holidayRepository);
        order.verify(this.loanRepositoryWrapper).save(List.of(firstLoan, secondLoan));
        order.verify(this.loanRepositoryWrapper).flushAndClear();
        order.verify(this.loanRepositoryWrapper).save(any());
        order.verify(this.loanRepositoryWrapper).flushAndClear();
        order.verify(this.holiday).processed();
        order.verify(this.holidayRepository).save(this.holiday);
        verify(this.transactionManager).commit(this.transactionStatus);
    }

    @Test
    void applyHolidaysToLoansDoesNotMarkHolidayProcessedWhenALaterPageFails() {
        final Loan firstLoan = mock(Loan.class);
        when(this.loanRepository.findHolidayCandidateLoanIds(eq(List.of(OFFICE_ID)), eq(LOAN_STATUSES), eq(HOLIDAY_FROM_DATE), eq(0L),
                eq(PageRequest.of(0, 200)))).thenReturn(List.of(10L));
        when(this.loanRepository.findHolidayCandidateLoanIds(eq(List.of(OFFICE_ID)), eq(LOAN_STATUSES), eq(HOLIDAY_FROM_DATE), eq(10L),
                eq(PageRequest.of(0, 200)))).thenThrow(new IllegalStateException("page load failed"));
        when(this.loanRepositoryWrapper.findByIdsWithRepaymentSchedule(List.of(10L))).thenReturn(List.of(firstLoan));

        assertThrows(IllegalStateException.class, () -> this.service.applyHolidaysToLoans());

        verify(firstLoan).applyHolidayToRepaymentScheduleDates(this.holiday, this.loanUtilService);
        verify(this.holiday, never()).processed();
        verify(this.holidayRepository, never()).save(this.holiday);
        verify(this.transactionManager).rollback(this.transactionStatus);
        verify(this.transactionManager, never()).commit(this.transactionStatus);
    }

    @Test
    void applyHolidaysToLoansSkipsWorkWhenHolidayRescheduleIsDisabled() {
        when(this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled()).thenReturn(false);

        this.service.applyHolidaysToLoans();

        verify(this.holidayRepository, never()).findUnprocessed();
        verify(this.loanRepository, never()).findHolidayCandidateLoanIds(anyCollection(), anyCollection(), any(), anyLong(), any());
    }
}
