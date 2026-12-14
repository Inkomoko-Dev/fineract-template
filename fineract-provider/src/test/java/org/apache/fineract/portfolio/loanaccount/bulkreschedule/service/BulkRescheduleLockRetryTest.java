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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.fineract.infrastructure.core.exception.PlatformDataIntegrityException;
import org.junit.jupiter.api.Test;

class BulkRescheduleLockRetryTest {

    @Test
    void retriesWrappedDeadlocksUntilTheAttemptCommits() {
        final AtomicInteger attempts = new AtomicInteger();
        final List<Long> delays = new ArrayList<>();
        final var deadlock = new PlatformDataIntegrityException("reschedule.error", "Approval failed",
                new SQLException("Deadlock", "40001", 1213));

        BulkRescheduleLockRetry.run(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw deadlock;
            }
        }, delays::add);

        assertThat(attempts.get()).isEqualTo(3);
        assertThat(delays).hasSize(2);
        assertThat(delays.get(0)).isBetween(50L, 99L);
        assertThat(delays.get(1)).isBetween(100L, 199L);
    }

    @Test
    void stopsAfterThreeRetriesAndRetainsTheRetryableCause() {
        final AtomicInteger attempts = new AtomicInteger();
        final List<Long> delays = new ArrayList<>();
        final var timeout = new IllegalStateException(new SQLException("Lock timeout", "HY000", 1205));

        assertThatThrownBy(() -> BulkRescheduleLockRetry.run(() -> {
            attempts.incrementAndGet();
            throw timeout;
        }, delays::add)).isSameAs(timeout);
        assertThat(BulkRescheduleLockRetry.isRetryable(timeout)).isTrue();
        assertThat(attempts.get()).isEqualTo(4);
        assertThat(delays).hasSize(3);
        assertThat(delays.get(2)).isBetween(200L, 399L);
    }

    @Test
    void doesNotRetryPermanentFailures() {
        final AtomicInteger attempts = new AtomicInteger();
        final List<Long> delays = new ArrayList<>();
        final var failure = new IllegalStateException(new SQLException("Missing field", "23000", 1048));

        assertThatThrownBy(() -> BulkRescheduleLockRetry.run(() -> {
            attempts.incrementAndGet();
            throw failure;
        }, delays::add)).isSameAs(failure);
        assertThat(BulkRescheduleLockRetry.isRetryable(failure)).isFalse();
        assertThat(attempts.get()).isEqualTo(1);
        assertThat(delays).isEmpty();
    }
}
