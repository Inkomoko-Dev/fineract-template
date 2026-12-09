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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import org.apache.fineract.infrastructure.businessdate.service.BusinessDateReadPlatformService;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenantConnection;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.TenantDetailsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.JobDataMap;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Trigger;

@ExtendWith(MockitoExtension.class)
class SchedulerTriggerListenerFailClosedTest {

    @Mock
    private SchedularWritePlatformService schedularService;
    @Mock
    private TenantDetailsService tenantDetailsService;
    @Mock
    private BusinessDateReadPlatformService businessDateReadPlatformService;
    @Mock
    private FineractProperties fineractProperties;

    @InjectMocks
    private SchedulerTriggerListener listener;

    @BeforeEach
    void setUp() {
        FineractPlatformTenantConnection connection = mock(FineractPlatformTenantConnection.class);
        when(connection.getMaxRetriesOnDeadlock()).thenReturn(1);
        when(connection.getMaxIntervalBetweenRetries()).thenReturn(0);

        FineractPlatformTenant tenant = mock(FineractPlatformTenant.class);
        when(tenant.getConnection()).thenReturn(connection);
        when(tenantDetailsService.loadTenantById("default")).thenReturn(tenant);
        when(businessDateReadPlatformService.getBusinessDates()).thenReturn(new HashMap<>());
        when(fineractProperties.getNodeId()).thenReturn("1");
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.clear();
    }

    @Test
    void vetoesExecutionWhenLockAcquisitionKeepsFailing() {
        when(schedularService.processJobDetailForExecution(anyString(), anyString()))
                .thenThrow(new RuntimeException("lock failed"));

        boolean veto = listener.vetoJobExecution(trigger(), context());

        assertThat(veto).isTrue();
        verify(schedularService, times(2)).processJobDetailForExecution(eq("jobName" + SchedulerServiceConstants.JOB_KEY_SEPERATOR + "DEFAULT"),
                eq(SchedulerServiceConstants.TRIGGER_TYPE_CRON));
        verify(schedularService).recordNonExecutionHistory(eq("jobName" + SchedulerServiceConstants.JOB_KEY_SEPERATOR + "DEFAULT"),
                eq(SchedulerServiceConstants.TRIGGER_TYPE_CRON), eq(SchedulerServiceConstants.STATUS_VETOED), anyString(), isNull(), eq(1));
    }

    @Test
    void allowsExecutionWhenLockPathSucceedsWithoutVeto() {
        when(schedularService.processJobDetailForExecution(anyString(), anyString())).thenReturn(false);

        boolean veto = listener.vetoJobExecution(trigger(), context());

        assertThat(veto).isFalse();
        verify(schedularService, times(1)).processJobDetailForExecution(anyString(), anyString());
    }

    @Test
    void recordsVetoedHistoryWhenProcessPathVetoes() {
        when(schedularService.processJobDetailForExecution(anyString(), anyString())).thenReturn(true);

        boolean veto = listener.vetoJobExecution(trigger(), context());

        assertThat(veto).isTrue();
        verify(schedularService).recordNonExecutionHistory(eq("jobName" + SchedulerServiceConstants.JOB_KEY_SEPERATOR + "DEFAULT"),
                eq(SchedulerServiceConstants.TRIGGER_TYPE_CRON), eq(SchedulerServiceConstants.STATUS_VETOED), anyString(), isNull(), eq(1));
    }

    private Trigger trigger() {
        Trigger trigger = mock(Trigger.class);
        JobDataMap data = new JobDataMap();
        data.put(SchedulerServiceConstants.TENANT_IDENTIFIER, "default");
        when(trigger.getJobDataMap()).thenReturn(data);
        when(trigger.getJobKey()).thenReturn(new JobKey("jobName", "DEFAULT"));
        return trigger;
    }

    private JobExecutionContext context() {
        JobExecutionContext context = mock(JobExecutionContext.class);
        when(context.getMergedJobDataMap()).thenReturn(new JobDataMap());
        return context;
    }
}
