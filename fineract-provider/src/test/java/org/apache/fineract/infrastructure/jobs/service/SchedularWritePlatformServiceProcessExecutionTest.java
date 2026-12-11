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
package org.apache.fineract.infrastructure.jobs.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.infrastructure.ingestion.LogReporter;
import org.apache.fineract.infrastructure.jobs.data.JobDetailDataValidator;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetailRepository;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobRunHistoryRepository;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetail;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetailRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SchedularWritePlatformServiceProcessExecutionTest {

    @Mock
    private ScheduledJobDetailRepository scheduledJobDetailsRepository;
    @Mock
    private ScheduledJobRunHistoryRepository scheduledJobRunHistoryRepository;
    @Mock
    private JobDetailDataValidator dataValidator;
    @Mock
    private SchedulerDetailRepository schedulerDetailRepository;
    @Mock
    private LogReporter logReporter;
    @Mock
    private ScheduledJobDetail scheduledJobDetail;
    @Mock
    private SchedulerDetail schedulerDetail;

    private SchedularWritePlatformServiceJpaRepositoryImpl service;

    @BeforeEach
    void setUp() {
        service = new SchedularWritePlatformServiceJpaRepositoryImpl(scheduledJobDetailsRepository, scheduledJobRunHistoryRepository,
                dataValidator, schedulerDetailRepository, logReporter);
    }

    @Test
    void nullNextRunTimeDoesNotThrowAndAllowsCronRunWhenNotRunning() {
        when(scheduledJobDetailsRepository.findByJobKeyWithLock("jobKey")).thenReturn(scheduledJobDetail);
        when(scheduledJobDetail.isCurrentlyRunning()).thenReturn(false);
        when(scheduledJobDetail.getNextRunTime()).thenReturn(null);
        when(schedulerDetailRepository.findAll()).thenReturn(java.util.List.of(schedulerDetail));
        when(schedulerDetail.isSuspended()).thenReturn(false);

        boolean stop = service.processJobDetailForExecution("jobKey", SchedulerServiceConstants.TRIGGER_TYPE_CRON);

        assertThat(stop).isFalse();
        verify(scheduledJobDetail).updateCurrentlyRunningStatus(true);
        verify(scheduledJobDetailsRepository).save(scheduledJobDetail);
    }

    @Test
    void missingJobDetailVetoesExecution() {
        when(scheduledJobDetailsRepository.findByJobKeyWithLock("missing")).thenReturn(null);

        boolean stop = service.processJobDetailForExecution("missing", SchedulerServiceConstants.TRIGGER_TYPE_CRON);

        assertThat(stop).isTrue();
    }

    @Test
    void clearsStaleCurrentlyRunningLockAndAllowsNewRun() {
        when(scheduledJobDetailsRepository.findByJobKeyWithLock("jobKey")).thenReturn(scheduledJobDetail);
        when(scheduledJobDetail.isCurrentlyRunning()).thenReturn(true);
        when(scheduledJobDetail.getPreviousRunStartTime())
                .thenReturn(new java.util.Date(System.currentTimeMillis() - SchedulerServiceConstants.STALE_RUNNING_JOB_TTL_MS - 1));
        when(scheduledJobDetail.getNextRunTime()).thenReturn(null);
        when(scheduledJobDetail.getId()).thenReturn(12L);
        when(scheduledJobDetail.getJobName()).thenReturn("Sample Job");
        when(scheduledJobDetailsRepository.findByJobIdWithLock(12L)).thenReturn(scheduledJobDetail);
        when(scheduledJobRunHistoryRepository.findMaxVersionByJobId(12L)).thenReturn(3L);
        when(schedulerDetailRepository.findAll()).thenReturn(java.util.List.of(schedulerDetail));
        when(schedulerDetail.isSuspended()).thenReturn(false);

        boolean stop = service.processJobDetailForExecution("jobKey", SchedulerServiceConstants.TRIGGER_TYPE_CRON);

        assertThat(stop).isFalse();
        verify(scheduledJobDetail).updateCurrentlyRunningStatus(false);
        verify(scheduledJobDetail).updateCurrentlyRunningStatus(true);
        verify(scheduledJobRunHistoryRepository).saveAndFlush(org.mockito.ArgumentMatchers.any());
        verify(logReporter).jobFailed(org.mockito.ArgumentMatchers.eq("Sample Job"), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void allocateNextHistoryVersionUsesLockedJobMaxPlusOne() {
        when(scheduledJobDetailsRepository.findByJobIdWithLock(7L)).thenReturn(scheduledJobDetail);
        when(scheduledJobRunHistoryRepository.findMaxVersionByJobId(7L)).thenReturn(9L);

        assertThat(service.allocateNextHistoryVersion(7L)).isEqualTo(10L);
    }

    @Test
    void purgeOldJobRunHistoryClearsFkThenDeletes() {
        when(scheduledJobRunHistoryRepository.clearLastRunHistoryBefore(org.mockito.ArgumentMatchers.any())).thenReturn(2);
        when(scheduledJobRunHistoryRepository.deleteOlderThan(org.mockito.ArgumentMatchers.any())).thenReturn(5);

        assertThat(service.purgeOldJobRunHistory()).isEqualTo(5);
        verify(scheduledJobRunHistoryRepository).clearLastRunHistoryBefore(org.mockito.ArgumentMatchers.any());
        verify(scheduledJobRunHistoryRepository).deleteOlderThan(org.mockito.ArgumentMatchers.any());
    }
}
