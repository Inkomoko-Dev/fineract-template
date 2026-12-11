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

import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.junit.jupiter.api.Test;

class JobResultTest {

    @Test
    void throwIfFailuresAggregatesSummaryAndErrors() {
        final JobResult result = new JobResult();
        result.processedOne();
        result.skippedOne();
        result.failedOne(new IllegalStateException("loan-1"));
        result.failedOne(new IllegalStateException("loan-2"));

        assertThat(result.summary()).isEqualTo("processed=1 failed=2 skipped=1");
        assertThatThrownBy(result::throwIfFailures).isInstanceOf(JobExecutionException.class)
                .hasMessageContaining("JobResult processed=1 failed=2 skipped=1");
    }

    @Test
    void throwIfFailuresIsNoOpWhenClean() throws JobExecutionException {
        final JobResult result = new JobResult();
        result.processedOne();
        result.throwIfFailures();
        assertThat(result.getFailed()).isZero();
    }
}
