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
 * <p>
 * Past discounts: under the earlier rule, a replay counted interest accrued after a payment as already earned and
 * shrank the discount the payment had been given. A payment first entered on or after
 * {@code fineract.loan.early-payment.keep-first-discount-from} (the day early-payment cancellation went live on
 * production, 8 Oct 2026) keeps on replay the discount it got when entered: only accruals dated by then count. A payment
 * entered earlier got no discount when it was entered and replays as before, so no discount is created for it.
 */
public final class EarlyPaymentInterestCancellationPolicy {

    private static volatile LocalDate proportionalCancellationFrom;
    private static volatile LocalDate keepFirstDiscountFrom;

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

    /**
     * The date whose accruals count as already earned when the earlier rule replays a payment first entered on
     * {@code firstSubmittedOn}: that date itself from {@link #getKeepFirstDiscountFrom()} on, otherwise null (every
     * accrual counts, as before).
     */
    public static LocalDate earnedInterestKnownOn(final LocalDate firstSubmittedOn) {
        final LocalDate from = keepFirstDiscountFrom;
        return from != null && firstSubmittedOn != null && !firstSubmittedOn.isBefore(from) ? firstSubmittedOn : null;
    }

    public static LocalDate getKeepFirstDiscountFrom() {
        return keepFirstDiscountFrom;
    }

    public static void setKeepFirstDiscountFrom(final LocalDate from) {
        keepFirstDiscountFrom = from;
    }
}
