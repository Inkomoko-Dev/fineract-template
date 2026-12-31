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

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * Decides which overdue installments are covered by money paid in advance on later installments of the same loan.
 * Installments of a loan must be offered oldest first. Advance money used for one installment is not available again.
 */
final class OverdueReminderAdvanceCover {

    private final Map<Long, BigDecimal> usedByLoan = new HashMap<>();

    boolean covers(final Long loanId, final BigDecimal outstanding, final BigDecimal paidInAdvanceOnLaterInstallments) {
        if (outstanding.signum() <= 0) {
            return true;
        }
        final BigDecimal used = this.usedByLoan.getOrDefault(loanId, BigDecimal.ZERO);
        final BigDecimal available = paidInAdvanceOnLaterInstallments.subtract(used).max(BigDecimal.ZERO);
        this.usedByLoan.put(loanId, used.add(available.min(outstanding)));
        return available.compareTo(outstanding) >= 0;
    }
}
