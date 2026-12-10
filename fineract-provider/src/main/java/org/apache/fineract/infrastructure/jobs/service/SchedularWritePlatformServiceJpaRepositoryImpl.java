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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.ingestion.LogReporter;
import org.apache.fineract.infrastructure.jobs.data.JobDetailDataValidator;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetailRepository;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobRunHistory;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobRunHistoryRepository;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetail;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetailRepository;
import org.apache.fineract.infrastructure.jobs.exception.JobNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SchedularWritePlatformServiceJpaRepositoryImpl implements SchedularWritePlatformService {

    private static final Logger LOG = LoggerFactory.getLogger(SchedularWritePlatformServiceJpaRepositoryImpl.class);

    private final ScheduledJobDetailRepository scheduledJobDetailsRepository;

    private final ScheduledJobRunHistoryRepository scheduledJobRunHistoryRepository;

    private final SchedulerDetailRepository schedulerDetailRepository;

    private final JobDetailDataValidator dataValidator;

    private final LogReporter logReporter;

    @Autowired
    public SchedularWritePlatformServiceJpaRepositoryImpl(final ScheduledJobDetailRepository scheduledJobDetailsRepository,
            final ScheduledJobRunHistoryRepository scheduledJobRunHistoryRepository, final JobDetailDataValidator dataValidator,
            final SchedulerDetailRepository schedulerDetailRepository, final LogReporter logReporter) {
        this.scheduledJobDetailsRepository = scheduledJobDetailsRepository;
        this.scheduledJobRunHistoryRepository = scheduledJobRunHistoryRepository;
        this.schedulerDetailRepository = schedulerDetailRepository;
        this.dataValidator = dataValidator;
        this.logReporter = logReporter;
    }

    @Override
    public List<ScheduledJobDetail> retrieveAllJobs(final String nodeId) {
        return this.scheduledJobDetailsRepository.findAllJobs(Integer.parseInt(nodeId));
    }

    @Override
    public ScheduledJobDetail findByJobKey(final String jobKey) {
        return this.scheduledJobDetailsRepository.findByJobKey(jobKey);
    }

    @Transactional
    @Override
    public void saveOrUpdate(final ScheduledJobDetail scheduledJobDetails) {
        this.scheduledJobDetailsRepository.save(scheduledJobDetails);
    }

    @Transactional
    @Override
    public void saveOrUpdate(final ScheduledJobDetail scheduledJobDetails, final ScheduledJobRunHistory scheduledJobRunHistory) {
        this.scheduledJobRunHistoryRepository.saveAndFlush(scheduledJobRunHistory);
        scheduledJobDetails.updateLastRunHistoryId(scheduledJobRunHistory.getId());
        this.scheduledJobDetailsRepository.save(scheduledJobDetails);
    }

    @Override
    public Long fetchMaxVersionBy(final String jobKey) {
        Long version = 0L;
        final Long versionFromDB = this.scheduledJobRunHistoryRepository.findMaxVersionByJobKey(jobKey);
        if (versionFromDB != null) {
            version = versionFromDB;
        }
        return version;
    }

    @Transactional
    @Override
    public Long allocateNextHistoryVersion(final Long jobId) {
        final ScheduledJobDetail locked = this.scheduledJobDetailsRepository.findByJobIdWithLock(jobId);
        if (locked == null) {
            throw new JobNotFoundException(String.valueOf(jobId));
        }
        final Long versionFromDB = this.scheduledJobRunHistoryRepository.findMaxVersionByJobId(jobId);
        return versionFromDB == null ? 1L : versionFromDB + 1L;
    }

    @Transactional
    @Override
    public int purgeOldJobRunHistory() {
        final Date cutoff = Date.from(Instant.now().minus(SchedulerServiceConstants.JOB_RUN_HISTORY_RETENTION_DAYS, ChronoUnit.DAYS));
        this.scheduledJobRunHistoryRepository.clearLastRunHistoryBefore(cutoff);
        final int deleted = this.scheduledJobRunHistoryRepository.deleteOlderThan(cutoff);
        if (deleted > 0) {
            LOG.info("Purged {} job_run_history row(s) older than {} days (cutoff={})", deleted,
                    SchedulerServiceConstants.JOB_RUN_HISTORY_RETENTION_DAYS, cutoff);
        }
        return deleted;
    }

    @Override
    public ScheduledJobDetail findByJobId(final Long jobId) {
        return this.scheduledJobDetailsRepository.findByJobId(jobId);
    }

    @Override
    @Transactional
    public void updateSchedulerDetail(final SchedulerDetail schedulerDetail) {
        this.schedulerDetailRepository.save(schedulerDetail);
    }

    @Override
    public SchedulerDetail retriveSchedulerDetail() {
        SchedulerDetail schedulerDetail = null;
        final List<SchedulerDetail> schedulerDetailList = this.schedulerDetailRepository.findAll();
        if (schedulerDetailList != null) {
            schedulerDetail = schedulerDetailList.get(0);
        }
        return schedulerDetail;
    }

    @Transactional
    @Override
    public CommandProcessingResult updateJobDetail(final Long jobId, final JsonCommand command) {
        this.dataValidator.validateForUpdate(command.json());
        final ScheduledJobDetail scheduledJobDetail = findByJobId(jobId);
        if (scheduledJobDetail == null) {
            throw new JobNotFoundException(String.valueOf(jobId));
        }
        final Map<String, Object> changes = scheduledJobDetail.update(command);
        if (!changes.isEmpty()) {
            this.scheduledJobDetailsRepository.saveAndFlush(scheduledJobDetail);
        }
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(jobId) //
                .with(changes) //
                .build();

    }

    @Transactional
    @Override
    public boolean processJobDetailForExecution(final String jobKey, final String triggerType) {
        boolean isStopExecution = false;
        ScheduledJobDetail scheduledJobDetail = this.scheduledJobDetailsRepository.findByJobKeyWithLock(jobKey);
        if (scheduledJobDetail == null) {
            // Manual/temp runs can fire with Quartz name "...JobDetail{tenantId}" while DB still has a seed job_key.
            final String jobName = extractJobNameFromJobKey(jobKey);
            if (jobName != null) {
                scheduledJobDetail = this.scheduledJobDetailsRepository.findByJobNameWithLock(jobName);
                if (scheduledJobDetail != null) {
                    LOG.warn("Healing stale job_key for job '{}': stored='{}', quartz='{}'", jobName, scheduledJobDetail.getJobKey(),
                            jobKey);
                    scheduledJobDetail.updateJobKey(jobKey);
                }
            }
        }
        if (scheduledJobDetail == null) {
            // Fail closed: unknown job must not execute without a locked row.
            LOG.error("processJobDetailForExecution vetoed; no job row for jobKey={}", jobKey);
            return true;
        }
        final Date nextRunTime = scheduledJobDetail.getNextRunTime();
        if (scheduledJobDetail.isCurrentlyRunning()) {
            if (isStaleCurrentlyRunning(scheduledJobDetail)) {
                clearStaleRunningJob(scheduledJobDetail, "cleared before next fire");
            } else {
                isStopExecution = true;
            }
        }
        if (!isStopExecution && triggerType.equals(SchedulerServiceConstants.TRIGGER_TYPE_CRON) && nextRunTime != null
                && nextRunTime.after(new Date())) {
            isStopExecution = true;
        }
        final SchedulerDetail schedulerDetail = retriveSchedulerDetail();
        if (triggerType.equals(SchedulerServiceConstants.TRIGGER_TYPE_CRON) && schedulerDetail != null && schedulerDetail.isSuspended()) {
            scheduledJobDetail.updateTriggerMisfired(true);
            isStopExecution = true;
        } else if (!isStopExecution) {
            scheduledJobDetail.updateCurrentlyRunningStatus(true);
        }
        this.scheduledJobDetailsRepository.save(scheduledJobDetail);
        return isStopExecution;
    }

    @Transactional
    @Override
    public int clearStaleCurrentlyRunningJobs() {
        int cleared = 0;
        final List<ScheduledJobDetail> runningJobs = this.scheduledJobDetailsRepository.findAllCurrentlyRunning();
        for (final ScheduledJobDetail jobDetail : runningJobs) {
            if (isStaleCurrentlyRunning(jobDetail)) {
                clearStaleRunningJob(jobDetail, "cleared by watchdog sweep");
                this.scheduledJobDetailsRepository.save(jobDetail);
                cleared++;
            }
        }
        return cleared;
    }

    private boolean isStaleCurrentlyRunning(final ScheduledJobDetail jobDetail) {
        final Date previousRunStartTime = jobDetail.getPreviousRunStartTime();
        if (previousRunStartTime == null) {
            // No start marker — treat as stale so a crash before jobWasExecuted cannot block forever.
            return true;
        }
        final long ageMs = System.currentTimeMillis() - previousRunStartTime.getTime();
        return ageMs >= SchedulerServiceConstants.STALE_RUNNING_JOB_TTL_MS;
    }

    private void clearStaleRunningJob(final ScheduledJobDetail jobDetail, final String reason) {
        final String message = "Stale currently_running flag " + reason + " for job '" + jobDetail.getJobName() + "' after TTL "
                + SchedulerServiceConstants.STALE_RUNNING_JOB_TTL_MS + "ms";
        LOG.error(message);
        final Date start = jobDetail.getPreviousRunStartTime() != null ? jobDetail.getPreviousRunStartTime() : new Date();
        final Long version = allocateNextHistoryVersion(jobDetail.getId());
        final Date end = new Date();
        final Long durationMs = Math.max(0L, end.getTime() - start.getTime());
        final ScheduledJobRunHistory history = new ScheduledJobRunHistory(jobDetail, version, start, end,
                SchedulerServiceConstants.STATUS_FAILED, message, SchedulerServiceConstants.TRIGGER_TYPE_APPLICATION, message, null, null,
                durationMs);
        jobDetail.updateCurrentlyRunningStatus(false);
        this.scheduledJobRunHistoryRepository.saveAndFlush(history);
        jobDetail.updateLastRunHistoryId(history.getId());
        this.scheduledJobDetailsRepository.save(jobDetail);
        this.logReporter.jobFailed(jobDetail.getJobName(), new IllegalStateException(message));
    }

    @Transactional
    @Override
    public void recordNonExecutionHistory(final String jobKey, final String triggerType, final String status, final String message,
            final Long triggeredByUserId, final Integer nodeId) {
        ScheduledJobDetail jobDetail = this.scheduledJobDetailsRepository.findByJobKey(jobKey);
        if (jobDetail == null) {
            final String jobName = extractJobNameFromJobKey(jobKey);
            if (jobName != null) {
                jobDetail = this.scheduledJobDetailsRepository.findByJobName(jobName);
                if (jobDetail != null) {
                    jobDetail.updateJobKey(jobKey);
                }
            }
        }
        if (jobDetail == null) {
            LOG.warn("recordNonExecutionHistory skipped; unknown jobKey={}", jobKey);
            return;
        }
        if (SchedulerServiceConstants.STATUS_MISFIRED.equals(status)) {
            jobDetail.updateTriggerMisfired(true);
        }
        final Date now = new Date();
        final Long version = allocateNextHistoryVersion(jobDetail.getId());
        final ScheduledJobRunHistory history = new ScheduledJobRunHistory(jobDetail, version, now, now, status, message, triggerType,
                message, triggeredByUserId, nodeId, 0L);
        this.scheduledJobRunHistoryRepository.saveAndFlush(history);
        jobDetail.updateLastRunHistoryId(history.getId());
        this.scheduledJobDetailsRepository.save(jobDetail);
    }

    /**
     * Quartz job names are {@code <JobName>JobDetail<tenantId>}; seed {@code job.job_key} values are often just
     * {@code <JobName> _ DEFAULT}. Recover the human job name so a stale key still resolves.
     */
    private String extractJobNameFromJobKey(final String jobKey) {
        if (jobKey == null || jobKey.isBlank()) {
            return null;
        }
        final String[] parts = jobKey.split(SchedulerServiceConstants.JOB_KEY_SEPERATOR, 2);
        if (parts.length == 0 || parts[0] == null || parts[0].isBlank()) {
            return null;
        }
        return parts[0].replaceFirst("JobDetail\\d+$", "");
    }

}
