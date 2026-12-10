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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JobExecuterTest {

    private final JobExecuter jobExecuter = new JobExecuter();

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        final HashMap<BusinessDateType, LocalDate> dates = new HashMap<>();
        dates.put(BusinessDateType.BUSINESS_DATE, LocalDate.of(2026, 3, 10));
        ThreadLocalContextUtil.setBusinessDates(dates);
        ThreadLocalContextUtil.setJobParams(Map.of("number-of-threads", "2"));
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.clear();
    }

    @Test
    void workersReceiveBusinessDatesAndParentFailsOnPartitionError() {
        final CopyOnWriteArrayList<LocalDate> seenDates = new CopyOnWriteArrayList<>();
        final AtomicReference<Boolean> sawNullDates = new AtomicReference<>(false);

        assertThatThrownBy(() -> jobExecuter.executeJob(List.of(1L, 2L, 3L, 4L), (ids, sb) -> {
            try {
                seenDates.add(ThreadLocalContextUtil.getBusinessDates().get(BusinessDateType.BUSINESS_DATE));
            } catch (final Exception ex) {
                sawNullDates.set(true);
                throw ex;
            }
            if (ids.contains(3L)) {
                throw new IllegalStateException("boom-partition");
            }
        })).isInstanceOf(JobExecutionException.class);

        assertThat(sawNullDates.get()).isFalse();
        assertThat(seenDates).isNotEmpty();
        assertThat(seenDates).allMatch(d -> LocalDate.of(2026, 3, 10).equals(d));
    }
}
