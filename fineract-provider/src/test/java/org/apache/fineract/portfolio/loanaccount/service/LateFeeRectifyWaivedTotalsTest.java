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

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * CGLT-852: rectify rebuilds the Schedule and Summary penalty figures from active charges. A fully waived fee was still
 * charged, so it must stay in the Original and Waived totals and owe nothing.
 */
class LateFeeRectifyWaivedTotalsTest {

    private static BigDecimal bd(final String value) {
        return new BigDecimal(value);
    }

    private static void assertFigures(final LoanLateFeeRectifyService.PenaltyFigures figures, final String amount, final String paid,
            final String waived, final String writtenOff, final String outstanding) {
        assertEquals(0, bd(amount).compareTo(figures.amount()), "amount");
        assertEquals(0, bd(paid).compareTo(figures.paid()), "paid");
        assertEquals(0, bd(waived).compareTo(figures.waived()), "waived");
        assertEquals(0, bd(writtenOff).compareTo(figures.writtenOff()), "writtenOff");
        assertEquals(0, bd(outstanding).compareTo(figures.outstanding()), "outstanding");
    }

    @Test
    void aFullyWaivedFeeStaysChargedAndWaived() {
        // 420690: 2% on installment 10 (225) waived in full.
        assertFigures(LoanLateFeeRectifyService.penaltyFigures(bd("225"), bd("0"), bd("225"), bd("0"), bd("0"), true), "225", "0",
                "225", "0", "0");
    }

    @Test
    void aWaivedFeeWithALeftoverBalanceOwesNothing() {
        // Flagged waived but the stored waived figure is short (75 such fees on the snapshot): the rest counts as waived.
        assertFigures(LoanLateFeeRectifyService.penaltyFigures(bd("250"), bd("40"), bd("100"), bd("0"), bd("110"), true), "250", "40",
                "210", "0", "0");
    }

    @Test
    void aWaivedFeeRecordingMoreThanItsAmountIsCappedAtWhatWasLeft() {
        assertFigures(LoanLateFeeRectifyService.penaltyFigures(bd("250"), bd("50"), bd("250"), bd("0"), bd("0"), true), "250", "50",
                "200", "0", "0");
    }

    @Test
    void anUnwaivedFeeKeepsItsStoredFigures() {
        assertFigures(LoanLateFeeRectifyService.penaltyFigures(bd("250"), bd("100"), bd("0"), bd("0"), bd("150"), false), "250", "100",
                "0", "0", "150");
    }
}
