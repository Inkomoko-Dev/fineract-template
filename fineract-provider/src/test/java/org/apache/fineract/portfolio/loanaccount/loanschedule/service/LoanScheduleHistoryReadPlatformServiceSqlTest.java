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
package org.apache.fineract.portfolio.loanaccount.loanschedule.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Dated As at snapshots must not change the original schedule a loan shows or the period count its schedule is built
 * on.
 */
@Testcontainers(disabledWithoutDocker = true)
class LoanScheduleHistoryReadPlatformServiceSqlTest {

    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0");

    private static JdbcTemplate jdbc;
    private static LoanScheduleHistoryReadPlatformServiceImpl service;

    @BeforeAll
    static void createSchemaAndFixtures() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        jdbc.execute("CREATE TABLE m_loan_repayment_schedule_history (id BIGINT AUTO_INCREMENT PRIMARY KEY, loan_id BIGINT,"
                + " loan_reschedule_request_id BIGINT, version INT, superseded_on_date DATE)");
        // Loan 1: original archive, then two recalculation snapshots.
        archive(1, null, 1, null);
        archive(1, null, 2, "2026-03-10");
        archive(1, null, 3, "2026-04-10");
        // Loan 2: original archive, a reschedule archive, then a recalculation snapshot.
        archive(2, null, 1, null);
        archive(2, 7L, 2, "2026-02-01");
        archive(2, null, 3, "2026-04-10");
        // Loan 3: only snapshots.
        archive(3, null, 1, "2026-04-10");
        service = new LoanScheduleHistoryReadPlatformServiceImpl(jdbc, mock(PlatformSecurityContext.class));
    }

    @Test
    void recalculationSnapshotsDoNotAddToTheOriginalPeriodCount() {
        assertEquals(3, service.totalInstallmentsFromOriginalSchedule(1L));
        assertEquals(6, service.totalInstallmentsFromOriginalSchedule(2L));
        assertEquals(0, service.totalInstallmentsFromOriginalSchedule(3L));
    }

    @Test
    void originalScheduleViewSkipsRecalculationSnapshots() {
        assertEquals(1, originalVersion(1L));
        assertEquals(2, originalVersion(2L));
        assertEquals(0, originalVersion(3L));
    }

    @Test
    void newArchiveVersionsStillCountEverySnapshot() {
        assertEquals(3, service.fetchCurrentVersionNumber(1L));
        assertEquals(3, service.fetchCurrentVersionNumber(2L));
        assertEquals(1, service.fetchCurrentVersionNumber(3L));
    }

    private static int originalVersion(final long loanId) {
        final Integer version = ReflectionTestUtils.invokeMethod(service, "fetchOriginalScheduleVersionNumber", loanId);
        return version == null ? 0 : version;
    }

    private static void archive(final long loanId, final Long requestId, final int version, final String supersededOn) {
        for (int installment = 1; installment <= 3; installment++) {
            jdbc.update("INSERT INTO m_loan_repayment_schedule_history (loan_id, loan_reschedule_request_id, version, superseded_on_date)"
                    + " VALUES (?, ?, ?, ?)", loanId, requestId, version, supersededOn);
        }
    }
}
