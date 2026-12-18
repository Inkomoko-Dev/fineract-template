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

import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** CGLT-852: a second rectify of the same loan must not fail on the external id of a removed gap-fill charge. */
class LateFeeRectifyRerunExternalIdTest {

    private static final LocalDate POSTING_DATE = LocalDate.of(2026, 9, 6);

    @Test
    void firstGapFillOnADateUsesThePlainExternalId() {
        assertEquals("CGLT-852-GAPFILL:410529:2026-09-06",
                LoanLateFeeRectifyService.uniqueGapFillExternalId(410529L, POSTING_DATE, id -> false));
    }

    @Test
    void removedChargeKeepingTheExternalIdGetsASuffixedReplacement() {
        final Set<String> used = Set.of("CGLT-852-GAPFILL:410529:2026-09-06");
        assertEquals("CGLT-852-GAPFILL:410529:2026-09-06:2",
                LoanLateFeeRectifyService.uniqueGapFillExternalId(410529L, POSTING_DATE, used::contains));
    }

    @Test
    void suffixKeepsCountingPastEarlierReplacements() {
        final Set<String> used = Set.of("CGLT-852-GAPFILL:410529:2026-09-06", "CGLT-852-GAPFILL:410529:2026-09-06:2");
        assertEquals("CGLT-852-GAPFILL:410529:2026-09-06:3",
                LoanLateFeeRectifyService.uniqueGapFillExternalId(410529L, POSTING_DATE, used::contains));
    }
}
