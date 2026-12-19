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
package org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor;

import java.time.LocalDate;

/**
 * CGLT-819: which rule cancels unearned interest when a repayment is made before an installment's due date.
 * <p>
 * Repayments dated on or after the cutoff save only the unearned interest on the share of the installment that was
 * paid early, and any money left after whole installments are settled reduces principal from the last installment
 * back. Repayments dated before the cutoff keep the earlier rule (the whole unearned interest of every installment
 * the payment touches), so replaying old history does not change past discounts. With no cutoff configured the
 * earlier rule applies to every repayment.
 * <p>
 * Repayment processors are created with {@code new} in many places, so the cutoff is held here and set once at
 * start-up from {@code fineract.loan.early-payment.proportional-cancellation-from}.
 */
public final class EarlyPaymentInterestCancellationPolicy {

    private static volatile LocalDate proportionalCancellationFrom;

    private EarlyPaymentInterestCancellationPolicy() {}

    public static boolean isProportionalCancellation(final LocalDate transactionDate) {
        final LocalDate cutoff = proportionalCancellationFrom;
        return cutoff != null && transactionDate != null && !transactionDate.isBefore(cutoff);
    }

    public static LocalDate getProportionalCancellationFrom() {
        return proportionalCancellationFrom;
    }

    public static void setProportionalCancellationFrom(final LocalDate cutoff) {
        proportionalCancellationFrom = cutoff;
    }
}
