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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class LoanReplayAllocationLookupTest {

    @Test
    void previousAllocationUsesTheReversedPaymentAndIgnoresOtherLinks() {
        final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(22L))).thenReturn(List.of(11L));

        final Long previousId = new LoanReplayAllocationLookup(jdbcTemplate).findPreviousTransactionId(22L);

        assertEquals(11L, previousId);
        final ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbcTemplate).query(sql.capture(), any(RowMapper.class), eq(22L));
        assertTrue(sql.getValue().contains("reversed.is_reversed = 1"));
        assertTrue(sql.getValue().contains("reversed.transaction_type_enum = current_txn.transaction_type_enum"));
        assertTrue(sql.getValue().contains("current_txn.original_transaction_id = reversed.id"));
        assertTrue(sql.getValue().contains("reversed.payment_detail_id = current_txn.payment_detail_id"));
    }

    @Test
    void replacementLookupRequiresTheSamePaymentTypeAndALiveRow() {
        final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(11L))).thenReturn(List.of());

        assertNull(new LoanReplayAllocationLookup(jdbcTemplate).findReplacementTransactionId(11L));

        final ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbcTemplate).query(sql.capture(), any(RowMapper.class), eq(11L));
        assertTrue(sql.getValue().contains("replacement.transaction_type_enum = reversed.transaction_type_enum"));
        assertTrue(sql.getValue().contains("replacement.is_reversed = 0"));
        assertTrue(sql.getValue().contains("reversed.is_reversed = 1"));
    }
}
