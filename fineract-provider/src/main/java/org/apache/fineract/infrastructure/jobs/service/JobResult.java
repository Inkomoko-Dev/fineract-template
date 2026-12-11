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
package org.apache.fineract.infrastructure.jobs.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;

/**
 * Minimal business-job outcome contract (CGLT-774 P4-05). Prefer this helper at a few critical call sites rather than
 * migrating every cron method at once.
 */
public final class JobResult {

    private int processed;
    private int failed;
    private int skipped;
    private final List<Throwable> errors = new ArrayList<>();

    public void processedOne() {
        this.processed++;
    }

    public void skippedOne() {
        this.skipped++;
    }

    public void failedOne(final Throwable error) {
        this.failed++;
        if (error != null) {
            this.errors.add(error);
        }
    }

    public int getProcessed() {
        return processed;
    }

    public int getFailed() {
        return failed;
    }

    public int getSkipped() {
        return skipped;
    }

    public List<Throwable> getErrors() {
        return Collections.unmodifiableList(errors);
    }

    public String summary() {
        return "processed=" + processed + " failed=" + failed + " skipped=" + skipped;
    }

    public void throwIfFailures() throws JobExecutionException {
        if (failed <= 0) {
            return;
        }
        final List<Throwable> problems = new ArrayList<>(errors.size() + 1);
        problems.add(new IllegalStateException("JobResult " + summary()));
        problems.addAll(errors);
        throw new JobExecutionException(problems);
    }
}
