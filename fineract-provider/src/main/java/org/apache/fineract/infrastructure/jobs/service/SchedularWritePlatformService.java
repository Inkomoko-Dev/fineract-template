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

import java.util.List;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobRunHistory;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetail;

public interface SchedularWritePlatformService {

    List<ScheduledJobDetail> retrieveAllJobs(String nodeId);

    ScheduledJobDetail findByJobKey(String triggerKey);

    void saveOrUpdate(ScheduledJobDetail scheduledJobDetails);

    void saveOrUpdate(ScheduledJobDetail scheduledJobDetails, ScheduledJobRunHistory scheduledJobRunHistory);

    Long fetchMaxVersionBy(String triggerKey);

    /**
     * Allocates the next job_run_history version under a pessimistic job-row lock to avoid duplicate versions.
     */
    Long allocateNextHistoryVersion(Long jobId);

    /**
     * Deletes job_run_history older than {@link SchedulerServiceConstants#JOB_RUN_HISTORY_RETENTION_DAYS}.
     *
     * @return number of history rows deleted
     */
    int purgeOldJobRunHistory();

    ScheduledJobDetail findByJobId(Long jobId);

    CommandProcessingResult updateJobDetail(Long jobId, JsonCommand command);

    SchedulerDetail retriveSchedulerDetail();

    void updateSchedulerDetail(SchedulerDetail schedulerDetail);

    boolean processJobDetailForExecution(String jobKey, String triggerType);

    /**
     * Clears currently_running flags that appear abandoned (stuck beyond TTL) and records a failed history row.
     *
     * @return number of jobs cleared
     */
    int clearStaleCurrentlyRunningJobs();

    /**
     * Persists a non-execution history row (vetoed / misfired) and points job.last_run_history_id at it.
     */
    void recordNonExecutionHistory(String jobKey, String triggerType, String status, String message, Long triggeredByUserId,
            Integer nodeId);

}
