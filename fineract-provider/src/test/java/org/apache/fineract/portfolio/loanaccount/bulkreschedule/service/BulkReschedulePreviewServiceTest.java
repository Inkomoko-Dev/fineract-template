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

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.junit.jupiter.api.Test;

class BulkReschedulePreviewServiceTest {

    @Test
    void mismatchedInterestMethodIsReportedAsSkipped() {
        final BulkRescheduleResult result = new BulkRescheduleResult();

        BulkReschedulePreviewService.applyInitialResultStatus(result, false, InterestMethod.FLAT, InterestMethod.DECLINING_BALANCE);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.SKIPPED);
        assertThat(result.getExcludeReason()).isEqualTo(BulkRescheduleValidationService.SKIP_INTEREST_METHOD_MISMATCH);
    }

    @Test
    void manualExclusionTakesPrecedenceOverInterestMethodMismatch() {
        final BulkRescheduleResult result = new BulkRescheduleResult();

        BulkReschedulePreviewService.applyInitialResultStatus(result, true, InterestMethod.FLAT, InterestMethod.DECLINING_BALANCE);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.EXCLUDED);
        assertThat(result.getExcludeReason()).isEqualTo("In manual exclusion list");
    }

    @Test
    void matchingInterestMethodRemainsEligibleForEnrichment() {
        final BulkRescheduleResult result = new BulkRescheduleResult();

        BulkReschedulePreviewService.applyInitialResultStatus(result, false, InterestMethod.FLAT, InterestMethod.FLAT);

        assertThat(result.getStatus()).isEqualTo(BulkRescheduleResultStatus.PREVIEW_MATCHED);
        assertThat(result.getExcludeReason()).isNull();
    }
}
