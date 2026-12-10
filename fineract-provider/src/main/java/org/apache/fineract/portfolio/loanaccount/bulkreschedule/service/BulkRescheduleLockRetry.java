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

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.springframework.dao.PessimisticLockingFailureException;

final class BulkRescheduleLockRetry {

    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_DELAY_MS = 50;
    private static final int MARIADB_DEADLOCK = 1213;
    private static final int MARIADB_LOCK_TIMEOUT = 1205;

    private BulkRescheduleLockRetry() {}

    static void run(final Runnable attempt) {
        run(attempt, BulkRescheduleLockRetry::pause);
    }

    static void run(final Runnable attempt, final LongConsumer backoff) {
        for (int retries = 0;; retries++) {
            try {
                attempt.run();
                return;
            } catch (RuntimeException failure) {
                if (retries == MAX_RETRIES || !isRetryable(failure)) {
                    throw failure;
                }
                final long baseDelay = INITIAL_DELAY_MS << retries;
                backoff.accept(baseDelay + ThreadLocalRandom.current().nextLong(baseDelay));
            }
        }
    }

    static boolean isRetryable(final Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PessimisticLockingFailureException) {
                return true;
            }
            if (cause instanceof SQLException sql) {
                for (SQLException entry = sql; entry != null; entry = entry.getNextException()) {
                    if ("40001".equals(entry.getSQLState()) || entry.getErrorCode() == MARIADB_DEADLOCK
                            || entry.getErrorCode() == MARIADB_LOCK_TIMEOUT) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void pause(final long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bulk reschedule retry interrupted", failure);
        }
    }
}
