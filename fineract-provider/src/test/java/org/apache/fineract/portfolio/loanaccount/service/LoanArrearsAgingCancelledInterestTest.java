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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * FS 12623: interest cancelled for an early payment is not overdue. The arrears job must subtract
 * {@code interest_cancelled_derived} from interest overdue and from total overdue (loan 422065 showed 14.44 of fully
 * cancelled interest as overdue). Regression guard on the statement the job sends; the live check is in the handover pack.
 */
class LoanArrearsAgingCancelledInterestTest {

    private static final String CANCELLED = "coalesce(mr.interest_cancelled_derived, 0)";

    @Test
    void arrearsJobSubtractsCancelledInterestFromInterestAndTotalOverdue() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        final List<String> sent = new ArrayList<>();
        final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class, invocation -> {
            if ("batchUpdate".equals(invocation.getMethod().getName())) {
                for (final Object argument : invocation.getArguments()) {
                    if (argument instanceof String[]) {
                        sent.addAll(Arrays.asList((String[]) argument));
                    } else if (argument instanceof String) {
                        sent.add((String) argument);
                    }
                }
                return new int[] { 1 };
            }
            return RETURNS_DEFAULTS.answer(invocation);
        });
        final LoanArrearsAgingServiceImpl service = new LoanArrearsAgingServiceImpl(jdbcTemplate, null,
                mock(DatabaseSpecificSQLGenerator.class));

        service.updateLoanArrearsAgeingDetails();

        assertEquals(1, sent.size(), "only the current-schedule statement when no loan ages on its original schedule");
        final String insert = sent.get(0);
        final String select = insert.substring(insert.indexOf("select ml.id"), insert.indexOf(" FROM m_loan ml"));
        // interest_overdue_derived, and again inside total_overdue_derived.
        assertEquals(2, occurrences(select, CANCELLED), select);
        assertTrue(select.contains("coalesce(mr.interest_completed_derived, 0) - " + CANCELLED), select);
    }

    private static int occurrences(final String text, final String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) {
            count++;
        }
        return count;
    }
}
