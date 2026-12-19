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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.portfolio.loanaccount.service.LoanLateFeeRectifyService.ScheduleRow;
import org.junit.jupiter.api.Test;

/**
 * CGLT-852: rectify puts a late fee on the schedule row the loan engine would, the row whose period (after the previous
 * due date, up to and including its own) contains the fee date.
 */
class LateFeeRectifyInstallmentPlacementTest {

    private static final LocalDate DISBURSED = LocalDate.of(2026, 6, 20);
    private static final List<ScheduleRow> ROWS = List.of(new ScheduleRow(1L, LocalDate.of(2026, 7, 20)),
            new ScheduleRow(2L, LocalDate.of(2026, 8, 20)), new ScheduleRow(3L, LocalDate.of(2026, 9, 20)));

    @Test
    void feeSixDaysAfterADueDateBelongsToTheNextInstallment() {
        // Fee for the 20 Jul installment, dated 26 Jul: the engine shows it on the installment due 20 Aug.
        assertEquals(2L, LoanLateFeeRectifyService.scheduleRowForChargeDate(ROWS, DISBURSED, LocalDate.of(2026, 7, 26)));
    }

    @Test
    void feeOnADueDateBelongsToThatInstallment() {
        assertEquals(2L, LoanLateFeeRectifyService.scheduleRowForChargeDate(ROWS, DISBURSED, LocalDate.of(2026, 8, 20)));
    }

    @Test
    void feeInTheFirstPeriodBelongsToTheFirstInstallment() {
        assertEquals(1L, LoanLateFeeRectifyService.scheduleRowForChargeDate(ROWS, DISBURSED, LocalDate.of(2026, 7, 1)));
    }

    @Test
    void feeAfterTheLastDueDateFallsOnTheLastRow() {
        assertEquals(3L, LoanLateFeeRectifyService.scheduleRowForChargeDate(ROWS, DISBURSED, LocalDate.of(2026, 10, 26)));
    }

    @Test
    void rowAddedForALatePenaltyTakesFeesUpToItsDate() {
        final List<ScheduleRow> withExtraRow = List.of(ROWS.get(0), ROWS.get(1), ROWS.get(2),
                new ScheduleRow(4L, LocalDate.of(2026, 11, 26)));
        assertEquals(4L, LoanLateFeeRectifyService.scheduleRowForChargeDate(withExtraRow, DISBURSED, LocalDate.of(2026, 10, 26)));
    }

    @Test
    void loanWithoutScheduleHasNoRow() {
        assertNull(LoanLateFeeRectifyService.scheduleRowForChargeDate(List.of(), DISBURSED, LocalDate.of(2026, 7, 26)));
    }
}
