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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.LoanOverdueReminderData;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.test.util.ReflectionTestUtils;

class OverdueReminderAdvanceCoverTest {

    private final List<String[]> rows = new ArrayList<>();

    @Test
    void advanceMoneyCoversOverdueInstallmentsOnlyOnce() throws Exception {
        overdue(1, 1, "100", "150");
        overdue(1, 2, "100", "150");
        overdue(1, 3, "100", "150");

        assertEquals(List.of("1/2", "1/3"), reminders());
    }

    @Test
    void advanceMoneyThatCoversEveryOverdueInstallmentSendsNoReminder() throws Exception {
        overdue(1, 1, "100", "200");
        overdue(1, 2, "100", "200");

        assertEquals(List.of(), reminders());
    }

    @Test
    void eachLoanHasItsOwnAdvanceMoney() throws Exception {
        overdue(1, 1, "100", "100");
        overdue(2, 1, "100", "100");
        overdue(3, 1, "100", "0");

        assertEquals(List.of("3/1"), reminders());
    }

    @Test
    void installmentWithNothingOutstandingSendsNoReminder() throws Exception {
        overdue(1, 1, "0", "0");
        overdue(1, 2, "100", "0");

        assertEquals(List.of("1/2"), reminders());
    }

    private void overdue(final int loanId, final int installment, final String outstanding, final String paidInAdvanceLater) {
        this.rows.add(new String[] { String.valueOf(loanId), String.valueOf(installment), outstanding, paidInAdvanceLater });
    }

    @SuppressWarnings("unchecked")
    private List<String> reminders() throws Exception {
        final AtomicInteger row = new AtomicInteger(-1);
        final ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenAnswer(call -> row.incrementAndGet() < this.rows.size());
        when(rs.getLong("loanId")).thenAnswer(call -> Long.valueOf(this.rows.get(row.get())[0]));
        when(rs.getInt("installmentNumber")).thenAnswer(call -> Integer.valueOf(this.rows.get(row.get())[1]));
        when(rs.getBigDecimal("totalAmountOutStanding")).thenAnswer(call -> new BigDecimal(this.rows.get(row.get())[2]));
        when(rs.getBigDecimal("paidInAdvanceLater")).thenAnswer(call -> new BigDecimal(this.rows.get(row.get())[3]));

        final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class)))
                .thenAnswer(call -> ((ResultSetExtractor<?>) call.getArgument(1)).extractData(rs));
        final LoanReadPlatformServiceImpl service = mock(LoanReadPlatformServiceImpl.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service, "jdbcTemplate", jdbcTemplate);
        ReflectionTestUtils.setField(service, "sqlGenerator", mock(DatabaseSpecificSQLGenerator.class));

        final List<String> sent = new ArrayList<>();
        for (final LoanOverdueReminderData reminder : service.findLoanOverdueReminderData(0)) {
            sent.add(reminder.getLoanId() + "/" + reminder.getInstallmentNumber());
        }
        return sent;
    }
}
