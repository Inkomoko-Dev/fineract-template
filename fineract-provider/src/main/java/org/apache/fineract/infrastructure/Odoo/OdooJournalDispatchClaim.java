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
package org.apache.fineract.infrastructure.Odoo;

import java.time.LocalDateTime;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class OdooJournalDispatchClaim {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate requiresNew;
    private final long graceMinutes;

    public OdooJournalDispatchClaim(final JdbcTemplate jdbcTemplate, final PlatformTransactionManager transactionManager,
            @Value("${fineract.integrations.odoo.dispatch-grace-minutes:120}") final long graceMinutes) {
        this.jdbcTemplate = jdbcTemplate;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.graceMinutes = graceMinutes;
    }

    public boolean claim(final Long loanTransactionId) {
        final LocalDateTime now = DateUtils.getLocalDateTimeOfSystem();
        final Integer claimed = this.requiresNew.execute(status -> this.jdbcTemplate.update(
                "UPDATE acc_gl_journal_entry SET odoo_dispatched_on = ? WHERE loan_transaction_id = ? AND is_oddo_posted = false "
                        + "AND (odoo_dispatched_on IS NULL OR odoo_dispatched_on < ?)",
                now, loanTransactionId, now.minusMinutes(this.graceMinutes)));
        return claimed != null && claimed > 0;
    }

    public void release(final Long loanTransactionId) {
        this.requiresNew.executeWithoutResult(status -> this.jdbcTemplate.update(
                "UPDATE acc_gl_journal_entry SET odoo_dispatched_on = NULL WHERE loan_transaction_id = ? AND is_oddo_posted = false",
                loanTransactionId));
    }
}
