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
package org.apache.fineract.portfolio.creditdecision.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionCatalogue;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class CreditDecisionCrbFieldsTest {

    @Test
    void catalogueExposesAllCglt881CreditBureauFieldsWithExplicitApiNames() {
        final CreditDecisionData.CatalogueGroup bureau = CreditDecisionCatalogue.groups().stream()
                .filter(g -> "Credit bureau".equals(g.getName())).findFirst().orElseThrow();
        assertEquals(18, bureau.getItems().size());

        final Map<String, String> expected = Map.ofEntries(Map.entry("bmaxLate", "maxHistoricalLatePayoffDays"),
                Map.entry("bextOut", "externalOutstandingAmount"), Map.entry("bextOutUsd", "externalOutstandingUSD"),
                Map.entry("bextMth", "existingExternalMonthlyRepayment"), Map.entry("btotDebt", "totalMonthlyDebtRepayment"),
                Map.entry("bdsr", "debtServiceRatio"), Map.entry("refName", "refereeName"), Map.entry("refIdNo", "refereeIdNumber"),
                Map.entry("refType", "refereeType"), Map.entry("refConf", "refereeConfirmationOutcome"),
                Map.entry("psychScore", "psychometricAssessmentScore"));

        expected.forEach((key, apiField) -> {
            assertTrue(CreditDecisionCatalogue.isKnown(key), "Expected catalogue key " + key);
            final CreditDecisionData.CatalogueItem item = CreditDecisionCatalogue.find(key);
            assertNotNull(item);
            assertEquals(apiField, item.getDefaultField(), "API field mismatch for " + key);
        });
    }

    @Test
    void resolvesExternalBalancesRepaymentsAndMaxLateDaysFromFreshBureauAccounts() {
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final LocalDate today = LocalDate.of(2026, 12, 1);

        when(jdbc.queryForList(anyString(), eq(101L))).thenAnswer(inv -> {
            final String sql = inv.getArgument(0, String.class);
            if (sql.contains("FROM m_loan WHERE id = ?")) {
                return List.of(Map.of("client_id", 55L));
            }
            if (sql.contains("FROM m_transunion_crb_header WHERE loan_id = ?")) {
                return List.of(Map.of("id", 900L, "report_date", "2026-11-25"));
            }
            return List.of();
        });
        when(jdbc.queryForList(anyString(), eq(900L))).thenAnswer(inv -> {
            final String sql = inv.getArgument(0, String.class);
            if (sql.contains("FROM m_transunion_crb_account WHERE header_id = ?")) {
                return List.of(
                        accountRow("45", "10", new BigDecimal("15000.00"), new BigDecimal("1200.50"), "false"),
                        accountRow(null, "12", new BigDecimal("5000"), new BigDecimal("300"), null),
                        // internal account should be excluded from external sums, still contributes to max late days
                        accountRow("60", "5", new BigDecimal("99999"), new BigDecimal("8888"), "true"));
            }
            return List.of();
        });

        final CreditDecisionLoanFacts facts = new CreditDecisionLoanFacts(jdbc);
        final Map<String, Object> collected = facts.resolve(101L,
                List.of("bmaxLate", "bextOut", "bextMth", "bextOutUsd", "btotDebt", "bdsr", "refName", "refIdNo", "refType", "refConf",
                        "psychScore"),
                today);

        assertEquals(60, collected.get("bmaxLate"));
        assertEquals("20000", collected.get("bextOut"));
        assertEquals("1500.5", collected.get("bextMth"));

        // Unconfirmed derived formulas & unmapped CBS sources must never fabricate values
        assertNull(collected.get("bextOutUsd"));
        assertNull(collected.get("btotDebt"));
        assertNull(collected.get("bdsr"));
        assertNull(collected.get("refName"));
        assertNull(collected.get("refIdNo"));
        assertNull(collected.get("refType"));
        assertNull(collected.get("refConf"));
        assertNull(collected.get("psychScore"));
    }

    @Test
    void preservesExplicitZeroAndReturnsNullWhenNoFreshReportExists() {
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final LocalDate today = LocalDate.of(2026, 12, 1);

        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            final String sql = inv.getArgument(0, String.class);
            final Object arg = inv.getArgument(1);
            if (sql.contains("FROM m_loan WHERE id = ?")) {
                return List.of(Map.of("client_id", 77L));
            }
            if (sql.contains("FROM m_transunion_crb_header WHERE loan_id = ?") && Long.valueOf(201L).equals(arg)) {
                return List.of(Map.of("id", 901L, "report_date", "2026-11-30"));
            }
            if (sql.contains("FROM m_transunion_crb_account WHERE header_id = ?") && Long.valueOf(901L).equals(arg)) {
                return List.of(accountRow("0", "0", BigDecimal.ZERO, BigDecimal.ZERO, "false"));
            }
            return List.of();
        });

        final CreditDecisionLoanFacts facts = new CreditDecisionLoanFacts(jdbc);
        final Map<String, Object> withZero = facts.resolve(201L, List.of("bmaxLate", "bextOut", "bextMth"), today);
        assertEquals(0, withZero.get("bmaxLate"));
        assertEquals("0", withZero.get("bextOut"));
        assertEquals("0", withZero.get("bextMth"));

        final Map<String, Object> withoutReport = facts.resolve(202L, List.of("bmaxLate", "bextOut", "bextMth"), today);
        assertNull(withoutReport.get("bmaxLate"));
        assertNull(withoutReport.get("bextOut"));
        assertNull(withoutReport.get("bextMth"));
    }

    private static Map<String, Object> accountRow(final Object worstArrear, final Object arrearDays, final Object balance,
            final Object scheduledPayment, final Object isMyAccount) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("worst_arrear", worstArrear);
        row.put("arrear_days", arrearDays);
        row.put("balance_amount", balance);
        row.put("scheduled_payment_amount", scheduledPayment);
        row.put("is_my_account", isMyAccount);
        return row;
    }
}
