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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.junit.jupiter.api.Test;

class ThirdPartyDisbursementLoanReadPlatformServiceImplTest {

    @Test
    void returnsTheHistoricalCancellationAsNonCash() throws SQLException {
        final ResultSet row = mock(ResultSet.class);
        when(row.getInt("transactionType")).thenReturn(LoanTransactionType.FUTURE_INTEREST_CANCELLATION.getValue());
        when(row.getLong("transactionId")).thenReturn(3554241L);
        when(row.findColumn("originalTransactionId")).thenReturn(2);
        when(row.getLong(2)).thenReturn(3554240L);
        when(row.getBigDecimal("amount")).thenReturn(new BigDecimal("682.59"));
        when(row.getBigDecimal("interestPortion")).thenReturn(new BigDecimal("682.59"));

        final var entry = ThirdPartyDisbursementLoanReadPlatformServiceImpl.mapRepayment(row);
        assertEquals("FUTURE_INTEREST_CANCELLATION", entry.getTransactionType());
        assertEquals(3554241L, entry.getTransactionId());
        assertEquals(3554240L, entry.getOriginalTransactionId());
        assertEquals(BigDecimal.ZERO, entry.getAmount());
        assertEquals(BigDecimal.ZERO, entry.getInterestPortion());
        assertEquals(new BigDecimal("682.59"), entry.getInterestCancelled());
    }

    @Test
    void parsesNumericStatus() {
        assertEquals(LoanStatus.APPROVED.getValue(), ThirdPartyDisbursementLoanReadPlatformServiceImpl.parseStatusId("200"));
    }

    @Test
    void parsesNamedStatus() {
        assertEquals(LoanStatus.APPROVED.getValue(), ThirdPartyDisbursementLoanReadPlatformServiceImpl.parseStatusId("APPROVED"));
    }

    @Test
    void returnsNullForBlankStatus() {
        assertNull(ThirdPartyDisbursementLoanReadPlatformServiceImpl.parseStatusId(" "));
    }

    @Test
    void rejectsUnknownStatus() {
        assertThrows(PlatformApiDataValidationException.class,
                () -> ThirdPartyDisbursementLoanReadPlatformServiceImpl.parseStatusId("NOT_A_STATUS"));
    }
}
