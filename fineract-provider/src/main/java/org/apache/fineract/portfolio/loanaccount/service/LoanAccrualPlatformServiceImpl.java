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

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.core.exception.MultiException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.jobs.annotation.CronTarget;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.apache.fineract.portfolio.loanaccount.data.LoanScheduleAccrualData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class LoanAccrualPlatformServiceImpl implements LoanAccrualPlatformService {

    private static final Logger LOG = LoggerFactory.getLogger(LoanAccrualPlatformServiceImpl.class);

    private static final int ACCRUAL_LOAN_BATCH_SIZE = 500;

    private final LoanReadPlatformService loanReadPlatformService;
    private final LoanAccrualWritePlatformService loanAccrualWritePlatformService;

    @Autowired
    public LoanAccrualPlatformServiceImpl(final LoanReadPlatformService loanReadPlatformService,
            final LoanAccrualWritePlatformService loanAccrualWritePlatformService) {
        this.loanReadPlatformService = loanReadPlatformService;
        this.loanAccrualWritePlatformService = loanAccrualWritePlatformService;
    }

    @Override
    @CronTarget(jobName = JobName.ADD_ACCRUAL_ENTRIES)
    public void addAccrualAccounting() throws JobExecutionException {
        List<Throwable> errors = new ArrayList<>();
        long maxLoanId = 0L;
        while (true) {
            final Collection<LoanScheduleAccrualData> loanScheduleAccrualDatas = this.loanReadPlatformService
                    .retriveScheduleAccrualData(maxLoanId, ACCRUAL_LOAN_BATCH_SIZE);
            if (loanScheduleAccrualDatas.isEmpty()) {
                break;
            }
            LOG.info("Add accrual entries batch requested={}, fetched schedule rows={}, afterLoanId={}", ACCRUAL_LOAN_BATCH_SIZE,
                    loanScheduleAccrualDatas.size(), maxLoanId);
            errors.addAll(processScheduleAccrualBatch(loanScheduleAccrualDatas));
            maxLoanId = loanScheduleAccrualDatas.stream().mapToLong(LoanScheduleAccrualData::getLoanId).max().orElse(maxLoanId);
        }
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    @Override
    @CronTarget(jobName = JobName.ADD_PERIODIC_ACCRUAL_ENTRIES)
    public void addPeriodicAccruals() throws JobExecutionException {
        try {
            addPeriodicAccruals(DateUtils.getBusinessLocalDate());
        } catch (MultiException e) {
            throw new JobExecutionException(e);
        }
    }

    @Override
    public void addPeriodicAccruals(final LocalDate tilldate) throws JobExecutionException {
        List<Throwable> errors = new ArrayList<>();
        long maxLoanId = 0L;
        while (true) {
            final Collection<LoanScheduleAccrualData> loanScheduleAccrualDatas = this.loanReadPlatformService
                    .retrivePeriodicAccrualData(tilldate, maxLoanId, ACCRUAL_LOAN_BATCH_SIZE);
            if (loanScheduleAccrualDatas.isEmpty()) {
                break;
            }
            LOG.info("Add periodic accrual entries batch requested={}, fetched schedule rows={}, tillDate={}, afterLoanId={}",
                    ACCRUAL_LOAN_BATCH_SIZE, loanScheduleAccrualDatas.size(), tilldate, maxLoanId);
            errors.addAll(processPeriodicAccrualBatch(tilldate, loanScheduleAccrualDatas));
            maxLoanId = loanScheduleAccrualDatas.stream().mapToLong(LoanScheduleAccrualData::getLoanId).max().orElse(maxLoanId);
        }
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    @Override
    public void addPeriodicAccruals(final LocalDate tilldate, Collection<LoanScheduleAccrualData> loanScheduleAccrualDatas)
            throws JobExecutionException {
        final List<Throwable> errors = processPeriodicAccrualBatch(tilldate, loanScheduleAccrualDatas);
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    private List<Throwable> processScheduleAccrualBatch(final Collection<LoanScheduleAccrualData> loanScheduleAccrualDatas) {
        final Map<Long, Collection<LoanScheduleAccrualData>> loanDataMap = groupAccrualDataByLoan(loanScheduleAccrualDatas);
        final List<Throwable> errors = new ArrayList<>();
        for (Map.Entry<Long, Collection<LoanScheduleAccrualData>> mapEntry : loanDataMap.entrySet()) {
            try {
                this.loanAccrualWritePlatformService.addAccrualAccounting(mapEntry.getKey(), mapEntry.getValue());
            } catch (Exception e) {
                LOG.error("Failed to add accural transaction for loan {}", mapEntry.getKey(), e);
                errors.add(e);
            }
        }
        return errors;
    }

    private List<Throwable> processPeriodicAccrualBatch(final LocalDate tilldate,
            final Collection<LoanScheduleAccrualData> loanScheduleAccrualDatas) {
        final Map<Long, Collection<LoanScheduleAccrualData>> loanDataMap = groupAccrualDataByLoan(loanScheduleAccrualDatas);
        final List<Throwable> errors = new ArrayList<>();
        for (Map.Entry<Long, Collection<LoanScheduleAccrualData>> mapEntry : loanDataMap.entrySet()) {
            try {
                this.loanAccrualWritePlatformService.addPeriodicAccruals(tilldate, mapEntry.getKey(), mapEntry.getValue());
            } catch (Exception e) {
                LOG.error("Failed to add accural transaction for loan {}", mapEntry.getKey(), e);
                errors.add(e);
            }
        }
        return errors;
    }

    private static Map<Long, Collection<LoanScheduleAccrualData>> groupAccrualDataByLoan(
            final Collection<LoanScheduleAccrualData> loanScheduleAccrualDatas) {
        final Map<Long, Collection<LoanScheduleAccrualData>> loanDataMap = new HashMap<>();
        for (final LoanScheduleAccrualData accrualData : loanScheduleAccrualDatas) {
            loanDataMap.computeIfAbsent(accrualData.getLoanId(), id -> new ArrayList<>()).add(accrualData);
        }
        return loanDataMap;
    }

    @Override
    @CronTarget(jobName = JobName.ADD_PERIODIC_ACCRUAL_ENTRIES_FOR_LOANS_WITH_INCOME_POSTED_AS_TRANSACTIONS)
    public void addPeriodicAccrualsForLoansWithIncomePostedAsTransactions() throws JobExecutionException {
        Collection<Long> loanIds = this.loanReadPlatformService.retrieveLoanIdsWithPendingIncomePostingTransactions();
        if (loanIds != null && loanIds.size() > 0) {
            List<Throwable> errors = new ArrayList<>();
            for (Long loanId : loanIds) {
                try {
                    this.loanAccrualWritePlatformService.addIncomeAndAccrualTransactions(loanId);
                } catch (Exception e) {
                    LOG.error("Failed to add income and accrual transaction for loan {}", loanId, e);
                    errors.add(e);
                }
            }
            if (!errors.isEmpty()) {
                throw new JobExecutionException(errors);
            }
        }
    }
}
