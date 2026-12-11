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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetailRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class JobRecoveryServiceTest {

    @Mock
    private ScheduledJobDetailRepository scheduledJobDetailRepository;
    @Mock
    private SchedularWritePlatformService schedularWritePlatformService;
    @Mock
    private FineractProperties fineractProperties;
    @Mock
    private JobRegisterService jobRegisterService;
    @Mock
    private ScheduledJobDetail jobDetail;

    private JobRecoveryService service;

    @BeforeEach
    void setUp() {
        service = new JobRecoveryService(scheduledJobDetailRepository, schedularWritePlatformService, fineractProperties,
                jobRegisterService);
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        when(fineractProperties.getNodeId()).thenReturn("1");
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.clear();
    }

    @Test
    void recoversNodeZeroJobsAndRateLimitsSweep() {
        when(schedularWritePlatformService.clearStaleCurrentlyRunningJobs()).thenReturn(0);
        final List<ScheduledJobDetail> recoverable = new ArrayList<>();
        for (int i = 0; i < SchedulerServiceConstants.JOB_RECOVERY_MAX_PER_SWEEP + 2; i++) {
            final ScheduledJobDetail detail = org.mockito.Mockito.mock(ScheduledJobDetail.class);
            org.mockito.Mockito.lenient().when(detail.isActiveSchedular()).thenReturn(true);
            org.mockito.Mockito.lenient().when(detail.getId()).thenReturn((long) i + 1);
            org.mockito.Mockito.lenient().when(detail.getJobName()).thenReturn("Job-" + i);
            org.mockito.Mockito.lenient().when(detail.getNodeId()).thenReturn(0);
            recoverable.add(detail);
        }
        when(scheduledJobDetailRepository.findRecoverableJobs(1)).thenReturn(recoverable);

        final int first = service.recoverDirtyAndMisfiredJobs();
        assertThat(first).isEqualTo(SchedulerServiceConstants.JOB_RECOVERY_MAX_PER_SWEEP);
        verify(jobRegisterService, times(SchedulerServiceConstants.JOB_RECOVERY_MAX_PER_SWEEP)).executeRecoveredJob(anyLong(), anyString());

        final int second = service.recoverDirtyAndMisfiredJobs();
        assertThat(second).isZero();
        verify(jobRegisterService, times(SchedulerServiceConstants.JOB_RECOVERY_MAX_PER_SWEEP)).executeRecoveredJob(anyLong(), anyString());
        verify(scheduledJobDetailRepository, times(1)).findRecoverableJobs(anyInt());
    }

    @Test
    void inactiveDirtyJobIsClearedWithoutExecution() {
        when(schedularWritePlatformService.clearStaleCurrentlyRunningJobs()).thenReturn(0);
        when(jobDetail.isActiveSchedular()).thenReturn(false);
        when(scheduledJobDetailRepository.findRecoverableJobs(1)).thenReturn(List.of(jobDetail));

        final int recovered = service.recoverDirtyAndMisfiredJobs();

        assertThat(recovered).isZero();
        verify(jobDetail).setIsMismatchedJob(false);
        verify(jobDetail).updateTriggerMisfired(false);
        verify(schedularWritePlatformService).saveOrUpdate(jobDetail);
        verify(jobRegisterService, never()).executeRecoveredJob(anyLong(), anyString());
    }
}
