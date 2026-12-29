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

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Finds the reversed payment behind a replacement, and the live replacement of a reversed payment.
 * Replay copies keep the same payment detail. An edited repayment points at the transaction it replaced.
 * Interest-cancellation rows also point at a payment, so a match must be the same transaction type and
 * must be a reversed payment or a live replacement.
 */
public class LoanReplayAllocationLookup {

    private final JdbcTemplate jdbcTemplate;

    public LoanReplayAllocationLookup(final JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long findPreviousTransactionId(final Long transactionId) {
        if (transactionId == null) {
            return null;
        }
        final List<Long> predecessors = this.jdbcTemplate.query(
                "select reversed.id from m_loan_transaction current_txn "
                        + "join m_loan_transaction reversed on reversed.loan_id = current_txn.loan_id "
                        + "and reversed.id < current_txn.id and reversed.is_reversed = 1 "
                        + "and reversed.transaction_type_enum = current_txn.transaction_type_enum "
                        + "and (current_txn.original_transaction_id = reversed.id "
                        + "or (current_txn.original_transaction_id is null "
                        + "and current_txn.payment_detail_id is not null "
                        + "and reversed.payment_detail_id = current_txn.payment_detail_id "
                        + "and reversed.transaction_date = current_txn.transaction_date "
                        + "and reversed.amount = current_txn.amount)) "
                        + "where current_txn.id = ? order by reversed.id desc limit 1",
                (rs, rowNum) -> rs.getLong("id"), transactionId);
        return predecessors.isEmpty() ? null : predecessors.get(0);
    }

    public Long findReplacementTransactionId(final Long transactionId) {
        if (transactionId == null) {
            return null;
        }
        final List<Long> replacements = this.jdbcTemplate.query(
                "select replacement.id from m_loan_transaction reversed "
                        + "join m_loan_transaction replacement on replacement.loan_id = reversed.loan_id "
                        + "and replacement.id > reversed.id and replacement.is_reversed = 0 "
                        + "and ifnull(replacement.is_reversal, 0) = 0 "
                        + "and replacement.transaction_type_enum = reversed.transaction_type_enum "
                        + "and (replacement.original_transaction_id = reversed.id "
                        + "or (replacement.original_transaction_id is null "
                        + "and reversed.payment_detail_id is not null "
                        + "and replacement.payment_detail_id = reversed.payment_detail_id "
                        + "and replacement.transaction_date = reversed.transaction_date "
                        + "and replacement.amount = reversed.amount)) "
                        + "where reversed.id = ? and reversed.is_reversed = 1 order by replacement.id asc limit 1",
                (rs, rowNum) -> rs.getLong("id"), transactionId);
        return replacements.isEmpty() ? null : replacements.get(0);
    }
}
