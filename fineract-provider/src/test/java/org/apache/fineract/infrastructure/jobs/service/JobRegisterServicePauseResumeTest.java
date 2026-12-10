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

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Map;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.Scheduler;

/**
 * Replaces flaky pause/resume integration coverage with a focused unit check that Quartz pauseAll/resumeAll are
 * invoked for real schedulers (and skipped for temp one-shot schedulers).
 */
@ExtendWith(MockitoExtension.class)
class JobRegisterServicePauseResumeTest {

    @Mock
    private SchedularWritePlatformService schedularWritePlatformService;
    @Mock
    private FineractProperties fineractProperties;

    private JobRegisterServiceImpl service;
    private Scheduler realScheduler;
    private Scheduler tempScheduler;

    @BeforeEach
    void setUp() throws Exception {
        service = new JobRegisterServiceImpl();
        setField(service, "schedularWritePlatformService", schedularWritePlatformService);
        setField(service, "fineractProperties", fineractProperties);

        realScheduler = mock(Scheduler.class);
        tempScheduler = mock(Scheduler.class);
        @SuppressWarnings("unchecked")
        final Map<String, Scheduler> schedulers = (Map<String, Scheduler>) getField(service, "schedulers");
        schedulers.clear();
        schedulers.put("DEFAULT", realScheduler);
        schedulers.put("tempManual", tempScheduler);
    }

    @Test
    void pauseSchedulerPausesQuartzExceptTemp() throws Exception {
        final SchedulerDetail detail = mock(SchedulerDetail.class);
        when(detail.isSuspended()).thenReturn(false);
        when(schedularWritePlatformService.retriveSchedulerDetail()).thenReturn(detail);

        service.pauseScheduler();

        verify(realScheduler).pauseAll();
        verify(tempScheduler, never()).pauseAll();
        verify(detail).updateSuspendedState(true);
        verify(schedularWritePlatformService).updateSchedulerDetail(detail);
    }

    @Test
    void startSchedulerResumesQuartzExceptTemp() throws Exception {
        final SchedulerDetail detail = mock(SchedulerDetail.class);
        when(detail.isSuspended()).thenReturn(true);
        when(detail.isExecuteInstructionForMisfiredJobs()).thenReturn(false);
        when(schedularWritePlatformService.retriveSchedulerDetail()).thenReturn(detail);

        service.startScheduler();

        verify(realScheduler).resumeAll();
        verify(tempScheduler, never()).resumeAll();
        verify(detail).updateSuspendedState(false);
        verify(schedularWritePlatformService).updateSchedulerDetail(detail);
    }

    private static void setField(final Object target, final String name, final Object value) throws Exception {
        final Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(final Object target, final String name) throws Exception {
        final Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Field findField(final Class<?> type, final String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (final NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }
}
