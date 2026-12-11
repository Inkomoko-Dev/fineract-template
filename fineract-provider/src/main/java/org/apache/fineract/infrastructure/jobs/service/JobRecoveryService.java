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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetailRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * Single entry point for dirty / misfire catch-up used by EXECUTE_DIRTY_JOBS and startScheduler.
 */
@Service
public class JobRecoveryService {

    private static final Logger LOG = LoggerFactory.getLogger(JobRecoveryService.class);

    private final ScheduledJobDetailRepository scheduledJobDetailRepository;
    private final SchedularWritePlatformService schedularWritePlatformService;
    private final FineractProperties fineractProperties;
    private final JobRegisterService jobRegisterService;

    /** Per-tenant last recovery sweep timestamp to avoid overlapping stampedes. */
    private final ConcurrentHashMap<String, Long> lastSweepByTenant = new ConcurrentHashMap<>();

    public JobRecoveryService(final ScheduledJobDetailRepository scheduledJobDetailRepository,
            final SchedularWritePlatformService schedularWritePlatformService, final FineractProperties fineractProperties,
            @Lazy final JobRegisterService jobRegisterService) {
        this.scheduledJobDetailRepository = scheduledJobDetailRepository;
        this.schedularWritePlatformService = schedularWritePlatformService;
        this.fineractProperties = fineractProperties;
        this.jobRegisterService = jobRegisterService;
    }

    /**
     * Clears stale locks then recovers up to a rate-limited batch of mismatched / misfired jobs for this node
     * (including {@code node_id = 0}).
     *
     * @return number of jobs triggered for recovery
     */
    public int recoverDirtyAndMisfiredJobs() {
        this.schedularWritePlatformService.clearStaleCurrentlyRunningJobs();
        try {
            this.schedularWritePlatformService.purgeOldJobRunHistory();
        } catch (final Exception ex) {
            LOG.warn("job_run_history retention purge failed; continuing recovery", ex);
        }

        final String tenantKey = tenantKey();
        final long now = System.currentTimeMillis();
        final Long lastSweep = this.lastSweepByTenant.get(tenantKey);
        if (lastSweep != null && now - lastSweep < SchedulerServiceConstants.JOB_RECOVERY_MIN_INTERVAL_MS) {
            LOG.info("Skipping job recovery sweep for tenant {}; last sweep {}ms ago (min interval {}ms)", tenantKey, now - lastSweep,
                    SchedulerServiceConstants.JOB_RECOVERY_MIN_INTERVAL_MS);
            return 0;
        }
        this.lastSweepByTenant.put(tenantKey, now);

        final int nodeId = Integer.parseInt(this.fineractProperties.getNodeId());
        final List<ScheduledJobDetail> recoverable = this.scheduledJobDetailRepository.findRecoverableJobs(nodeId);
        if (recoverable.isEmpty()) {
            return 0;
        }

        int recovered = 0;
        final String sweepCorrelationId = UUID.randomUUID().toString();
        for (final ScheduledJobDetail jobDetail : recoverable) {
            if (recovered >= SchedulerServiceConstants.JOB_RECOVERY_MAX_PER_SWEEP) {
                LOG.info("Job recovery rate-limit reached ({}); {} remaining dirty/misfired job(s) deferred to next sweep",
                        SchedulerServiceConstants.JOB_RECOVERY_MAX_PER_SWEEP, recoverable.size() - recovered);
                break;
            }
            if (!jobDetail.isActiveSchedular()) {
                jobDetail.setIsMismatchedJob(false);
                jobDetail.updateTriggerMisfired(false);
                this.schedularWritePlatformService.saveOrUpdate(jobDetail);
                continue;
            }
            final String childCorrelationId = sweepCorrelationId + ":" + jobDetail.getId();
            try {
                LOG.info("Recovering dirty/misfired job id={} name='{}' nodeId={} correlationId={}", jobDetail.getId(),
                        jobDetail.getJobName(), jobDetail.getNodeId(), childCorrelationId);
                this.jobRegisterService.executeRecoveredJob(jobDetail.getId(), childCorrelationId);
                recovered++;
            } catch (final Exception ex) {
                LOG.error("Failed to recover job id={} name='{}' correlationId={}", jobDetail.getId(), jobDetail.getJobName(),
                        childCorrelationId, ex);
            }
        }
        return recovered;
    }

    private String tenantKey() {
        if (ThreadLocalContextUtil.getTenant() == null) {
            return "unknown";
        }
        return ThreadLocalContextUtil.getTenant().getTenantIdentifier();
    }
}
