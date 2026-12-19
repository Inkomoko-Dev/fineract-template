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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PenaltyGraceDateTest {

    @Test
    void dueOnThe15thWithFiveFreeDaysIsChargedOnThe21st() {
        LocalDate due = LocalDate.of(2026, 11, 15);
        assertEquals(LocalDate.of(2026, 11, 21), LoanLateFeeRectifyService.firstPenaltyDateAfterGrace(due, 5));
    }

    @Test
    void theFiveDaysAfterTheDueDateAreNotTheChargeDate() {
        LocalDate due = LocalDate.of(2026, 11, 15);
        LocalDate chargeDate = LoanLateFeeRectifyService.firstPenaltyDateAfterGrace(due, 5);
        for (int day = 16; day <= 20; day++) {
            assertNotEquals(LocalDate.of(2026, 11, day), chargeDate);
        }
    }

    @Test
    void datedSmsChangesetUsesTheInstallmentDueThatDay() throws Exception {
        String path = "/db/changelog/tenant/custom-changelog/sms-installment-due-on-named-date.xml";
        try (InputStream in = PenaltyGraceDateTest.class.getResourceAsStream(path)) {
            assertTrue(in != null, "changeset must be on the classpath");
            String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(xml.contains("AND ROUND(s.currentDue, IFNULL(oc.decimal_places, 2)) > 0"));
            assertTrue(xml.contains("interest_cancelled_derived"));
            assertTrue(xml.contains("REPLACE(message, '{{totalDue}}', '{{currentInstallmentDue}}')"));
            assertTrue(xml.contains("message LIKE '%{{paymentDueDate}}%'"));
            // The quoted amount keeps the thousands separator {{totalDue}} had.
            assertTrue(xml.contains("'FORMAT(s.currentDue, IFNULL(oc.decimal_places, 2)) AS `currentInstallmentDue`'"));
        }
    }
}
