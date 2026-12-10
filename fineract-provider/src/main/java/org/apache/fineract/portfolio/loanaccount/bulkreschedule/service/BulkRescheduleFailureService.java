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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.service;

import javax.persistence.EntityManager;
import javax.persistence.LockModeType;
import javax.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists a failure after the failed loan transaction has ended. */
@Slf4j
@Service
@RequiredArgsConstructor
public class BulkRescheduleFailureService {

    @PersistenceContext
    private EntityManager entityManager;
    private final BulkRescheduleResultRepository resultRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(final Long resultId, final Long executionId, final Long loanId, final Exception failure) {
        final BulkRescheduleResult result = entityManager.find(BulkRescheduleResult.class, resultId, LockModeType.PESSIMISTIC_WRITE);
        if (result == null || !executionId.equals(result.getExecution().getId()) || !loanId.equals(result.getLoanId())) {
            log.error("Could not persist failure for execution {} loan {}", executionId, loanId, failure);
            return;
        }
        if (result.getStatus() != BulkRescheduleResultStatus.PREVIEW_MATCHED) {
            return;
        }
        result.setRetryableFailure(BulkRescheduleLockRetry.isRetryable(failure));
        result.setStatus(BulkRescheduleResultStatus.FAILED);
        result.setErrorMessage(BulkRescheduleExceptionMessages.describe(failure));
        resultRepository.save(result);
    }

}
