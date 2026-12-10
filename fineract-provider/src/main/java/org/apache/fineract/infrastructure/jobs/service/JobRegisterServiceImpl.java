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

import com.google.common.base.Splitter;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TimeZone;
import javax.annotation.PostConstruct;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.PlatformInternalServerException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.jobs.annotation.CronMethodParser.ClassMethodNamesPair;
import org.apache.fineract.infrastructure.jobs.annotation.CronTargetRegistry;
import org.apache.fineract.infrastructure.jobs.domain.JobParameter;
import org.apache.fineract.infrastructure.jobs.domain.JobParameterRepository;
import org.apache.fineract.infrastructure.jobs.domain.ScheduledJobDetail;
import org.apache.fineract.infrastructure.jobs.domain.SchedulerDetail;
import org.apache.fineract.infrastructure.jobs.exception.JobNodeIdMismatchingException;
import org.apache.fineract.infrastructure.jobs.exception.JobNotFoundException;
import org.apache.fineract.infrastructure.security.service.TenantDetailsService;
import org.apache.fineract.useradministration.domain.AppUser;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.JobListener;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.scheduling.quartz.CronTriggerFactoryBean;
import org.springframework.scheduling.quartz.MethodInvokingJobDetailFactoryBean;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/**
 * Service class to create and load batch jobs to Scheduler using {@link SchedulerFactoryBean}
 * ,{@link MethodInvokingJobDetailFactoryBean} and {@link CronTriggerFactoryBean}
 */
@Service
public class JobRegisterServiceImpl implements JobRegisterService, ApplicationListener<ContextClosedEvent> {

    private static final Logger LOG = LoggerFactory.getLogger(JobRegisterServiceImpl.class);

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private SchedularWritePlatformService schedularWritePlatformService;

    @Autowired
    private TenantDetailsService tenantDetailsService;

    @Autowired
    private SchedulerJobListener schedulerJobListener;

    @Autowired
    private SchedulerTriggerListener globalSchedulerTriggerListener;

    @Autowired
    private JobParameterRepository jobParameterRepository;

    private final HashMap<String, Scheduler> schedulers = new HashMap<>(4);

    // This cannot be injected as Autowired due to circular dependency
    private SchedulerStopListener schedulerStopListener = new SchedulerStopListener(this);

    @Autowired
    private FineractProperties fineractProperties;

    @Autowired
    private CronTargetRegistry cronTargetRegistry;

    // Circular: JobRecoveryService -> JobRegisterService
    private JobRecoveryService jobRecoveryService;

    @Autowired
    public void setJobRecoveryService(@Lazy final JobRecoveryService jobRecoveryService) {
        this.jobRecoveryService = jobRecoveryService;
    }

    @PostConstruct
    public void loadAllJobs() {
        // If the instance is not Batch Enabled will not load the Jobs
        if (!fineractProperties.getMode().isBatchManagerEnabled()) {
            return;
        }
        final List<FineractPlatformTenant> allTenants = this.tenantDetailsService.findAllTenants();
        for (final FineractPlatformTenant tenant : allTenants) {
            ThreadLocalContextUtil.setTenant(tenant);
            final int cleared = this.schedularWritePlatformService.clearStaleCurrentlyRunningJobs();
            if (cleared > 0) {
                LOG.warn("Cleared {} stale currently_running job lock(s) during scheduler boot for tenant {}", cleared,
                        tenant.getTenantIdentifier());
            }
            final List<ScheduledJobDetail> scheduledJobDetails = this.schedularWritePlatformService
                    .retrieveAllJobs(fineractProperties.getNodeId());
            assertCronTargetsMatchDatabase(scheduledJobDetails, tenant.getTenantIdentifier());
            for (final ScheduledJobDetail jobDetails : scheduledJobDetails) {
                scheduleJob(jobDetails);
                jobDetails.updateTriggerMisfired(false);
                // Seed rows historically set is_mismatched_job=true; once scheduled on this node they are clean.
                jobDetails.setIsMismatchedJob(false);
                this.schedularWritePlatformService.saveOrUpdate(jobDetails);
            }
            final SchedulerDetail schedulerDetail = this.schedularWritePlatformService.retriveSchedulerDetail();
            if (schedulerDetail.isResetSchedulerOnBootup()) {
                schedulerDetail.updateSuspendedState(false);
                this.schedularWritePlatformService.updateSchedulerDetail(schedulerDetail);
            }
        }
    }

    public void executeJob(final ScheduledJobDetail scheduledJobDetail, String triggerType) {
        executeJob(scheduledJobDetail, triggerType, null);
    }

    public void executeJob(final ScheduledJobDetail scheduledJobDetail, String triggerType, final String recoveryCorrelationId) {
        try {
            final JobDataMap jobDataMap = new JobDataMap();
            if (triggerType == null) {
                triggerType = SchedulerServiceConstants.TRIGGER_TYPE_APPLICATION;
            }
            jobDataMap.put(SchedulerServiceConstants.TRIGGER_TYPE_REFERENCE, triggerType);
            final Long triggeredByUserId = currentUserId();
            if (SchedulerServiceConstants.TRIGGER_TYPE_APPLICATION.equals(triggerType) && triggeredByUserId != null) {
                jobDataMap.put(SchedulerServiceConstants.TRIGGERED_BY_USER_ID, triggeredByUserId);
            }
            if (recoveryCorrelationId != null && !recoveryCorrelationId.isBlank()) {
                jobDataMap.put(SchedulerServiceConstants.RECOVERY_CORRELATION_ID, recoveryCorrelationId);
            }
            jobDataMap.put(SchedulerServiceConstants.TENANT_IDENTIFIER, ThreadLocalContextUtil.getTenant().getTenantIdentifier());
            final String key = scheduledJobDetail.getJobKey();
            final String schedulerName = getSchedulerName(scheduledJobDetail);
            final Scheduler scheduler = this.schedulers.get(schedulerName);
            JobKey jobKey = null;
            boolean jobExistsOnScheduler = false;
            if (key != null && !key.isBlank()) {
                try {
                    jobKey = constructJobKey(key);
                    jobExistsOnScheduler = scheduler != null && scheduler.checkExists(jobKey);
                } catch (final Exception ex) {
                    LOG.warn("Stored job_key '{}' could not be parsed for job id {}; will recreate Quartz job detail", key,
                            scheduledJobDetail.getId(), ex);
                }
            }
            if (scheduler == null || !jobExistsOnScheduler) {
                final JobDetail jobDetail = createJobDetail(scheduledJobDetail);
                // Keep DB job_key aligned with the Quartz identity used by SchedulerTriggerListener.
                scheduledJobDetail.updateJobKey(getJobKeyAsString(jobDetail.getKey()));
                this.schedularWritePlatformService.saveOrUpdate(scheduledJobDetail);
                final String tempSchedulerName = "temp" + scheduledJobDetail.getId();
                final Scheduler tempScheduler = createScheduler(tempSchedulerName, 1, schedulerJobListener, schedulerStopListener);
                tempScheduler.addJob(jobDetail, true);
                jobDataMap.put(SchedulerServiceConstants.SCHEDULER_NAME, tempSchedulerName);
                this.schedulers.put(tempSchedulerName, tempScheduler);
                tempScheduler.triggerJob(jobDetail.getKey(), jobDataMap);
            } else {
                scheduler.triggerJob(jobKey, jobDataMap);
            }

        } catch (final Exception e) {
            final String msg = "Job execution failed for job with id:" + scheduledJobDetail.getId();
            LOG.error("{}", msg, e);
            throw new PlatformInternalServerException("error.msg.sheduler.job.execution.failed", msg, scheduledJobDetail.getId(), e);
        }

    }

    public void rescheduleJob(final ScheduledJobDetail scheduledJobDetail) {
        try {
            final String jobIdentity = scheduledJobDetail.getJobKey();
            final JobKey jobKey = constructJobKey(jobIdentity);
            final String schedulername = getSchedulerName(scheduledJobDetail);
            final Scheduler scheduler = this.schedulers.get(schedulername);
            if (scheduler != null) {
                scheduler.deleteJob(jobKey);
            }
            scheduleJob(scheduledJobDetail);
            this.schedularWritePlatformService.saveOrUpdate(scheduledJobDetail);
        } catch (final Throwable throwable) {
            final String stackTrace = getStackTraceAsString(throwable);
            scheduledJobDetail.updateErrorLog(stackTrace);
            this.schedularWritePlatformService.saveOrUpdate(scheduledJobDetail);
        }
    }

    @Override
    public void pauseScheduler() {
        final SchedulerDetail schedulerDetail = this.schedularWritePlatformService.retriveSchedulerDetail();
        if (!schedulerDetail.isSuspended()) {
            pauseAllQuartzTriggers();
            schedulerDetail.updateSuspendedState(true);
            this.schedularWritePlatformService.updateSchedulerDetail(schedulerDetail);
        }
    }

    @Override
    public void startScheduler() {
        final SchedulerDetail schedulerDetail = this.schedularWritePlatformService.retriveSchedulerDetail();
        if (schedulerDetail.isSuspended()) {
            schedulerDetail.updateSuspendedState(false);
            this.schedularWritePlatformService.updateSchedulerDetail(schedulerDetail);
            resumeAllQuartzTriggers();
            if (schedulerDetail.isExecuteInstructionForMisfiredJobs() && this.jobRecoveryService != null) {
                this.jobRecoveryService.recoverDirtyAndMisfiredJobs();
                // Refresh next_run_time from Quartz for jobs this node owns (incl. node_id=0).
                final List<ScheduledJobDetail> scheduledJobDetails = this.schedularWritePlatformService
                        .retrieveAllJobs(fineractProperties.getNodeId());
                for (final ScheduledJobDetail jobDetail : scheduledJobDetails) {
                    final String schedulerName = getSchedulerName(jobDetail);
                    final Scheduler scheduler = this.schedulers.get(schedulerName);
                    if (scheduler == null || jobDetail.getJobKey() == null) {
                        continue;
                    }
                    try {
                        final JobKey jobKey = constructJobKey(jobDetail.getJobKey());
                        final List<? extends Trigger> triggers = scheduler.getTriggersOfJob(jobKey);
                        for (final Trigger trigger : triggers) {
                            if (trigger.getNextFireTime() != null
                                    && (jobDetail.getNextRunTime() == null || trigger.getNextFireTime().after(jobDetail.getNextRunTime()))) {
                                jobDetail.updateNextRunTime(trigger.getNextFireTime());
                                this.schedularWritePlatformService.saveOrUpdate(jobDetail);
                            }
                        }
                    } catch (final SchedulerException e) {
                        LOG.error("Error occured refreshing next run time for job {}", jobDetail.getJobName(), e);
                    }
                }
            }
        }
    }

    private void pauseAllQuartzTriggers() {
        for (final Map.Entry<String, Scheduler> entry : this.schedulers.entrySet()) {
            final String name = entry.getKey();
            if (name != null && name.startsWith("temp")) {
                continue; // do not pause one-shot manual/temp schedulers
            }
            try {
                entry.getValue().pauseAll();
                LOG.info("Paused Quartz scheduler {}", name);
            } catch (final SchedulerException e) {
                LOG.error("Failed to pause Quartz scheduler {}", name, e);
            }
        }
    }

    private void resumeAllQuartzTriggers() {
        for (final Map.Entry<String, Scheduler> entry : this.schedulers.entrySet()) {
            final String name = entry.getKey();
            if (name != null && name.startsWith("temp")) {
                continue;
            }
            try {
                entry.getValue().resumeAll();
                LOG.info("Resumed Quartz scheduler {}", name);
            } catch (final SchedulerException e) {
                LOG.error("Failed to resume Quartz scheduler {}", name, e);
            }
        }
    }

    @Override
    public void rescheduleJob(final Long jobId) {
        final ScheduledJobDetail scheduledJobDetail = this.schedularWritePlatformService.findByJobId(jobId);
        final String nodeIdStored = scheduledJobDetail.getNodeId().toString();
        if (nodeIdStored.equals(fineractProperties.getNodeId()) || nodeIdStored.equals("0")) {
            rescheduleJob(scheduledJobDetail);
        } else {
            scheduledJobDetail.setIsMismatchedJob(true);
            this.schedularWritePlatformService.saveOrUpdate(scheduledJobDetail);
            throw new JobNodeIdMismatchingException(nodeIdStored, fineractProperties.getNodeId());
        }
    }

    private Long currentUserId() {
        final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AppUser) {
            return ((AppUser) authentication.getPrincipal()).getId();
        }
        return null;
    }

    @Override
    public void executeJob(final Long jobId) {
        executeJobInternal(jobId, null, null);
    }

    @Override
    public void executeRecoveredJob(final Long jobId, final String recoveryCorrelationId) {
        executeJobInternal(jobId, SchedulerServiceConstants.TRIGGER_TYPE_CRON, recoveryCorrelationId);
    }

    private void executeJobInternal(final Long jobId, final String triggerType, final String recoveryCorrelationId) {
        final ScheduledJobDetail scheduledJobDetail = this.schedularWritePlatformService.findByJobId(jobId);
        if (scheduledJobDetail == null) {
            throw new JobNotFoundException(String.valueOf(jobId));
        }
        final String nodeIdStored = scheduledJobDetail.getNodeId().toString();

        if (nodeIdStored.equals(fineractProperties.getNodeId()) || nodeIdStored.equals("0")) {
            executeJob(scheduledJobDetail, triggerType, recoveryCorrelationId);
            scheduledJobDetail.setIsMismatchedJob(false);
            scheduledJobDetail.updateTriggerMisfired(false);
            this.schedularWritePlatformService.saveOrUpdate(scheduledJobDetail);
        } else {
            scheduledJobDetail.setIsMismatchedJob(true);
            this.schedularWritePlatformService.saveOrUpdate(scheduledJobDetail);
            throw new JobNodeIdMismatchingException(nodeIdStored, fineractProperties.getNodeId());
        }
    }

    @Override
    public boolean isSchedulerRunning() {
        return !this.schedularWritePlatformService.retriveSchedulerDetail().isSuspended();
    }

    /**
     * Need to use ContextClosedEvent instead of ContextStoppedEvent because in case Spring Boot fails to start-up (e.g.
     * because Tomcat port is already in use) then org.springframework.boot.SpringApplication.run(String...) does a
     * context.close(); and not a context.stop();
     */
    @Override
    public void onApplicationEvent(@SuppressWarnings("unused") ContextClosedEvent event) {
        this.stopAllSchedulers();
    }

    private void scheduleJob(final ScheduledJobDetail scheduledJobDetails) {
        if (!scheduledJobDetails.isActiveSchedular()) {
            scheduledJobDetails.updateNextRunTime(null);
            scheduledJobDetails.updateCurrentlyRunningStatus(false);
            return;
        }
        try {
            final JobDetail jobDetail = createJobDetail(scheduledJobDetails);
            final Trigger trigger = createTrigger(scheduledJobDetails, jobDetail);
            final Scheduler scheduler = getScheduler(scheduledJobDetails);
            scheduler.scheduleJob(jobDetail, trigger);
            scheduledJobDetails.updateJobKey(getJobKeyAsString(jobDetail.getKey()));
            scheduledJobDetails.updateNextRunTime(trigger.getNextFireTime());
            scheduledJobDetails.updateErrorLog(null);
        } catch (final Throwable throwable) {
            scheduledJobDetails.updateNextRunTime(null);
            final String stackTrace = getStackTraceAsString(throwable);
            scheduledJobDetails.updateErrorLog(stackTrace);
            LOG.error("Could not schedule job: {}", scheduledJobDetails.getJobName(), throwable);
        }
        scheduledJobDetails.updateCurrentlyRunningStatus(false);
    }

    @Override
    public void stopAllSchedulers() {
        for (Scheduler scheduler : this.schedulers.values()) {
            try {
                scheduler.shutdown();
            } catch (final SchedulerException e) {
                LOG.error("Error occured.", e);
            }
        }
    }

    private Scheduler getScheduler(final ScheduledJobDetail scheduledJobDetail) throws Exception {
        final String schedulername = getSchedulerName(scheduledJobDetail);
        Scheduler scheduler = this.schedulers.get(schedulername);
        if (scheduler == null) {
            int noOfThreads = SchedulerServiceConstants.DEFAULT_THREAD_COUNT;
            if (scheduledJobDetail.getSchedulerGroup() > 0) {
                noOfThreads = SchedulerServiceConstants.GROUP_THREAD_COUNT;
            }
            scheduler = createScheduler(schedulername, noOfThreads, schedulerJobListener);
            this.schedulers.put(schedulername, scheduler);
        }
        return scheduler;
    }

    @Override
    public void stopScheduler(final String name) {
        final Scheduler scheduler = this.schedulers.remove(name);
        try {
            scheduler.shutdown();
        } catch (final SchedulerException e) {
            LOG.error("Error occured.", e);
        }
    }

    private String getSchedulerName(final ScheduledJobDetail scheduledJobDetail) {
        final StringBuilder sb = new StringBuilder(20);
        final FineractPlatformTenant tenant = ThreadLocalContextUtil.getTenant();
        sb.append(SchedulerServiceConstants.SCHEDULER).append(tenant.getId());
        if (scheduledJobDetail.getSchedulerGroup() > 0) {
            sb.append(SchedulerServiceConstants.SCHEDULER_GROUP).append(scheduledJobDetail.getSchedulerGroup());
        }
        return sb.toString();
    }

    private Scheduler createScheduler(final String name, final int noOfThreads, JobListener... jobListeners) throws Exception {
        final SchedulerFactoryBean schedulerFactoryBean = new SchedulerFactoryBean();
        schedulerFactoryBean.setSchedulerName(name);
        schedulerFactoryBean.setGlobalJobListeners(jobListeners);
        final TriggerListener[] globalTriggerListeners = { globalSchedulerTriggerListener };
        schedulerFactoryBean.setGlobalTriggerListeners(globalTriggerListeners);
        final Properties quartzProperties = new Properties();
        quartzProperties.put(SchedulerFactoryBean.PROP_THREAD_COUNT, Integer.toString(noOfThreads));
        schedulerFactoryBean.setQuartzProperties(quartzProperties);
        schedulerFactoryBean.afterPropertiesSet();
        schedulerFactoryBean.start();
        return schedulerFactoryBean.getScheduler();
    }

    private JobDetail createJobDetail(final ScheduledJobDetail scheduledJobDetail) throws Exception {
        final FineractPlatformTenant tenant = ThreadLocalContextUtil.getTenant();
        final ClassMethodNamesPair jobDetails = this.cronTargetRegistry.findTargetMethodDetails(scheduledJobDetail.getJobName());
        if (jobDetails == null) {
            throw new IllegalArgumentException(
                    "Code has no @CronTarget with this job name (@see JobName); seems like DB/code are not in line: "
                            + scheduledJobDetail.getJobName());
        }
        final Object targetObject = getBeanObject(Class.forName(jobDetails.className));
        final MethodInvokingJobDetailFactoryBean jobDetailFactoryBean = new MethodInvokingJobDetailFactoryBean();
        jobDetailFactoryBean.setName(scheduledJobDetail.getJobName() + "JobDetail" + tenant.getId());
        jobDetailFactoryBean.setTargetObject(targetObject);
        jobDetailFactoryBean.setTargetMethod(jobDetails.methodName);
        jobDetailFactoryBean.setGroup(scheduledJobDetail.getGroupName());
        jobDetailFactoryBean.setConcurrent(false);
        Map<String, String> jobParameterMap = getJobParameter(scheduledJobDetail);
        if (!jobParameterMap.isEmpty()) {
            jobDetailFactoryBean.setArguments(jobParameterMap);
        }
        jobDetailFactoryBean.afterPropertiesSet();
        return jobDetailFactoryBean.getObject();
    }

    public Map<String, String> getJobParameter(ScheduledJobDetail scheduledJobDetail) {
        List<JobParameter> jobParameterList = jobParameterRepository.findJobParametersByJobId(scheduledJobDetail.getId());
        Map<String, String> jobParameterMap = new HashMap<>();
        for (JobParameter jobparameter : jobParameterList) {
            jobParameterMap.put(jobparameter.getParameterName(), jobparameter.getParameterValue());
        }
        return jobParameterMap;
    }

    private Object getBeanObject(final Class<?> classType) {
        // Prefer type-safe Spring resolution; avoid fragile Object.toString() identity matching.
        final String[] namesForExactType = this.applicationContext.getBeanNamesForType(classType);
        if (namesForExactType.length == 1) {
            return this.applicationContext.getBean(namesForExactType[0]);
        }
        if (namesForExactType.length > 1) {
            for (final String beanName : namesForExactType) {
                final Object bean = this.applicationContext.getBean(beanName);
                if (bean.getClass().equals(classType)) {
                    return bean;
                }
            }
            return this.applicationContext.getBean(namesForExactType[0]);
        }
        try {
            return this.applicationContext.getBean(classType);
        } catch (final Exception primary) {
            final Class<?>[] interfaces = classType.getInterfaces();
            for (final Class<?> iface : interfaces) {
                final String[] names = this.applicationContext.getBeanNamesForType(iface);
                for (final String beanName : names) {
                    final Object bean = this.applicationContext.getBean(beanName);
                    if (classType.isInstance(bean)) {
                        return bean;
                    }
                }
            }
            throw new IllegalStateException("Unable to resolve Spring bean for cron target class " + classType.getName(), primary);
        }
    }

    private void assertCronTargetsMatchDatabase(final List<ScheduledJobDetail> scheduledJobDetails, final String tenantIdentifier) {
        if (this.cronTargetRegistry.isEmpty()) {
            throw new IllegalStateException("CronTargetRegistry is empty; @CronTarget index failed to load before scheduler boot");
        }
        final List<String> missingInCode = new ArrayList<>();
        for (final ScheduledJobDetail jobDetail : scheduledJobDetails) {
            if (this.cronTargetRegistry.findTargetMethodDetails(jobDetail.getJobName()) == null) {
                missingInCode.add(jobDetail.getJobName());
            }
        }
        if (!missingInCode.isEmpty()) {
            throw new IllegalStateException("Tenant '" + tenantIdentifier
                    + "' has job row(s) with no @CronTarget mapping (DB/code mismatch): " + missingInCode);
        }
        final Set<String> jobNameEnumValues = new HashSet<>();
        for (final JobName jobName : JobName.values()) {
            jobNameEnumValues.add(jobName.toString());
            if (this.cronTargetRegistry.findTargetMethodDetails(jobName.toString()) == null) {
                throw new IllegalStateException("JobName enum value has no @CronTarget method: " + jobName);
            }
        }
        for (final String indexedName : this.cronTargetRegistry.getIndexedJobNames()) {
            if (!jobNameEnumValues.contains(indexedName)) {
                throw new IllegalStateException("@CronTarget JobName value is not in JobName enum: " + indexedName);
            }
        }
        LOG.debug("Cron target assert OK for tenant {} ({} DB jobs, {} indexed targets)", tenantIdentifier, scheduledJobDetails.size(),
                this.cronTargetRegistry.getIndexedJobNames().size());
    }

    private Trigger createTrigger(final ScheduledJobDetail scheduledJobDetails, final JobDetail jobDetail) throws ParseException {
        final FineractPlatformTenant tenant = ThreadLocalContextUtil.getTenant();
        final CronTriggerFactoryBean cronTriggerFactoryBean = new CronTriggerFactoryBean();
        cronTriggerFactoryBean.setName(scheduledJobDetails.getJobName() + "Trigger" + tenant.getId());
        cronTriggerFactoryBean.setJobDetail(jobDetail);
        final JobDataMap jobDataMap = new JobDataMap();
        jobDataMap.put(SchedulerServiceConstants.TENANT_IDENTIFIER, tenant.getTenantIdentifier());
        cronTriggerFactoryBean.setJobDataMap(jobDataMap);
        final TimeZone timeZone = TimeZone.getTimeZone(tenant.getTimezoneId());
        cronTriggerFactoryBean.setTimeZone(timeZone);
        cronTriggerFactoryBean.setGroup(scheduledJobDetails.getGroupName());
        cronTriggerFactoryBean.setCronExpression(scheduledJobDetails.getCronExpression());
        cronTriggerFactoryBean.setPriority(scheduledJobDetails.getTaskPriority());
        cronTriggerFactoryBean.afterPropertiesSet();
        return cronTriggerFactoryBean.getObject();
    }

    private String getStackTraceAsString(final Throwable throwable) {
        final StackTraceElement[] stackTraceElements = throwable.getStackTrace();
        final StringBuilder sb = new StringBuilder(throwable.toString());
        for (final StackTraceElement element : stackTraceElements) {
            sb.append("\n \t at ").append(element.getClassName()).append(".").append(element.getMethodName()).append("(")
                    .append(element.getLineNumber()).append(")");
        }
        return sb.toString();
    }

    private String getJobKeyAsString(final JobKey jobKey) {
        return jobKey.getName() + SchedulerServiceConstants.JOB_KEY_SEPERATOR + jobKey.getGroup();
    }

    private JobKey constructJobKey(final String Key) {
        final List<String> keyParams = Splitter.onPattern(SchedulerServiceConstants.JOB_KEY_SEPERATOR).splitToList(Key);
        final JobKey jobKey = new JobKey(keyParams.get(0), keyParams.get(1));
        return jobKey;
    }
}
