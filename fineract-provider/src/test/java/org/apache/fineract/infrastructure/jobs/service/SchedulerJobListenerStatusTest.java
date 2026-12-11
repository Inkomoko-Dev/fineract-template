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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.List;
import org.apache.fineract.infrastructure.businessdate.service.BusinessDateReadPlatformService;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.ingestion.LogReporter;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobRunHistory;
import org.apache.fineract.useradministration.domain.AppUserRepositoryWrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.Trigger;

/**
 * Listener must mark FAILED for business JobExecutionException (e.g. SI insufficient-balance) — never mask as SUCCESS.
 */
@ExtendWith(MockitoExtension.class)
class SchedulerJobListenerStatusTest {

    @Mock
    private SchedularWritePlatformService schedularService;
    @Mock
    private AppUserRepositoryWrapper userRepository;
    @Mock
    private BusinessDateReadPlatformService businessDateReadPlatformService;
    @Mock
    private LogReporter logReporter;
    @Mock
    private FineractProperties fineractProperties;

    @InjectMocks
    private SchedulerJobListener listener;

    @Test
    void recordsFailedStatusWhenJobThrowsExecutionException() {
        when(fineractProperties.getNodeId()).thenReturn("1");
        final ScheduledJobDetail detail = mock(ScheduledJobDetail.class);
        when(detail.getId()).thenReturn(9L);
        when(detail.getJobName()).thenReturn("Execute Standing Instruction");
        when(schedularService.findByJobKey(any())).thenReturn(detail);
        when(schedularService.allocateNextHistoryVersion(9L)).thenReturn(3L);

        final JobExecutionContext context = mock(JobExecutionContext.class);
        final JobDetail jobDetail = mock(JobDetail.class);
        final Trigger trigger = mock(Trigger.class);
        when(context.getJobDetail()).thenReturn(jobDetail);
        when(jobDetail.getKey()).thenReturn(new JobKey("jobName", "DEFAULT"));
        when(context.getTrigger()).thenReturn(trigger);
        when(context.getMergedJobDataMap()).thenReturn(new JobDataMap());
        when(context.getFireTime()).thenReturn(new Date());

        final JobExecutionException quartzEx = new JobExecutionException(
                new org.apache.fineract.infrastructure.jobs.exception.JobExecutionException(
                        List.of(new IllegalStateException("insufficient balance"))));

        listener.jobWasExecuted(context, quartzEx);

        final ArgumentCaptor<ScheduledJobRunHistory> historyCaptor = ArgumentCaptor.forClass(ScheduledJobRunHistory.class);
        verify(schedularService).saveOrUpdate(any(ScheduledJobDetail.class), historyCaptor.capture());
        final ScheduledJobRunHistory history = historyCaptor.getValue();
        assertThat(readField(history, "status")).isEqualTo(SchedulerServiceConstants.STATUS_FAILED);
        assertThat((String) readField(history, "errorMessage")).contains("insufficient balance");
        verify(logReporter).jobFailed(any(), any());
    }

    private static Object readField(final Object target, final String name) {
        try {
            final var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (final ReflectiveOperationException e) {
            throw new LinkageError(e.getMessage(), e);
        }
    }
}
