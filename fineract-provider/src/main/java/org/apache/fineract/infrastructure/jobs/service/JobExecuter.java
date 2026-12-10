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

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class JobExecuter {

    public static final String ENTITY_COLLECTION = "entityCollection";
    public static final String EXCEPTION_BUILDER = "exceptionBuilder";

    public <V> String executeJob(List<V> baseList, final JobRunner<List<V>> jobRunner) throws JobExecutionException {
        final StringBuilder sb = new StringBuilder();
        if (!baseList.isEmpty()) {
            int numberOfThreads = getNumberOfThreads();
            int listSize = baseList.size();
            if (numberOfThreads <= 1 || numberOfThreads > listSize) {
                jobRunner.runJob(baseList, sb);
            } else {
                int subListSize = listSize / numberOfThreads;
                List<List<V>> subLists = splitList(baseList, subListSize, numberOfThreads);
                runPartitions(subLists, jobRunner, sb, numberOfThreads);
            }
        }
        return sb.toString();
    }

    public <K, V> String executeJob(Map<K, V> baseMap, final JobRunner<Map<K, V>> jobRunner) throws JobExecutionException {
        final StringBuilder sb = new StringBuilder();
        if (!baseMap.isEmpty()) {
            int numberOfThreads = getNumberOfThreads();
            int size = baseMap.size();
            if (numberOfThreads <= 1 || numberOfThreads > size) {
                jobRunner.runJob(baseMap, sb);
            } else {
                TreeMap<K, V> sortedMap = new TreeMap<>(baseMap);
                int subCollectionSize = size / numberOfThreads;
                List<SortedMap<K, V>> mapsList = splitMap(sortedMap, subCollectionSize, numberOfThreads);
                final List<Map<K, V>> partitions = new ArrayList<>(mapsList.size());
                partitions.addAll(mapsList);
                runPartitions(partitions, jobRunner, sb, numberOfThreads);
            }
        }
        return sb.toString();
    }

    private <T> void runPartitions(final List<T> partitions, final JobRunner<T> jobRunner, final StringBuilder sb,
            final int numberOfThreads) throws JobExecutionException {
        final ExecutorService executorService = Executors.newFixedThreadPool(Math.min(numberOfThreads, partitions.size()));
        final List<Future<String>> futures = new ArrayList<>();
        final List<Throwable> failures = new ArrayList<>();
        try {
            final FineractContext context = captureContext();
            final Map<String, Object> jobParams = ThreadLocalContextUtil.getJobParams();
            final Authentication auth = SecurityContextHolder.getContext() == null ? null
                    : SecurityContextHolder.getContext().getAuthentication();
            for (final T partition : partitions) {
                if (partition == null || isEmptyPartition(partition)) {
                    continue;
                }
                final Callable<String> task = () -> {
                    final StringBuilder threadSb = new StringBuilder();
                    try {
                        ThreadLocalContextUtil.init(context);
                        ThreadLocalContextUtil.setJobParams(jobParams);
                        if (auth != null) {
                            SecurityContextHolder.getContext().setAuthentication(auth);
                        }
                        jobRunner.runJob(partition, threadSb);
                    } finally {
                        ThreadLocalContextUtil.clear();
                        SecurityContextHolder.clearContext();
                    }
                    return threadSb.toString();
                };
                futures.add(executorService.submit(task));
            }
            for (final Future<String> future : futures) {
                try {
                    sb.append(future.get());
                } catch (final InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    failures.add(ex);
                    sb.append("Thread Interrupted for ").append(jobRunner).append(" : ").append(ex.getMessage());
                } catch (final ExecutionException ex) {
                    final Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    failures.add(cause);
                    sb.append("Partition failed for ").append(jobRunner).append(" : ").append(cause.getMessage());
                }
            }
        } finally {
            executorService.shutdown();
            try {
                if (!executorService.awaitTermination(60, TimeUnit.SECONDS)) {
                    executorService.shutdownNow();
                }
            } catch (final InterruptedException ex) {
                executorService.shutdownNow();
                Thread.currentThread().interrupt();
                failures.add(ex);
            }
        }
        if (!failures.isEmpty()) {
            throw new JobExecutionException(failures);
        }
    }

    private boolean isEmptyPartition(final Object partition) {
        if (partition instanceof List) {
            return ((List<?>) partition).isEmpty();
        }
        if (partition instanceof Map) {
            return ((Map<?, ?>) partition).isEmpty();
        }
        return false;
    }

    private FineractContext captureContext() {
        try {
            return ThreadLocalContextUtil.getContext();
        } catch (final IllegalArgumentException ex) {
            // Caller thread may only have tenant set (legacy nested runners); still propagate what we can.
            HashMap<BusinessDateType, LocalDate> businessDates = new HashMap<>();
            return new FineractContext(ThreadLocalContextUtil.getDataSourceContext(), ThreadLocalContextUtil.getTenant(),
                    ThreadLocalContextUtil.getAuthToken(), businessDates, ThreadLocalContextUtil.getActionContext());
        }
    }

    private <V> List<List<V>> splitList(List<V> list, int size, int MaxSize) {
        int listSize = list.size();
        List<List<V>> parts = new ArrayList<>();
        int partSize = 0;
        for (int i = 0; i < listSize; i += size) {
            partSize++;
            if (i + size < listSize) {
                if (partSize == MaxSize) {
                    parts.add(list.subList(i, listSize));
                    break;
                }
                parts.add(list.subList(i, i + size));
            } else {
                parts.add(list.subList(i, listSize));
            }
        }
        return parts;
    }

    private <K, V> List<SortedMap<K, V>> splitMap(final SortedMap<K, V> map, final int size, int MaxSize) {
        List<K> keys = new ArrayList<>(map.keySet());
        List<SortedMap<K, V>> parts = new ArrayList<>();
        final int listSize = map.size();
        int partSize = 0;
        for (int i = 0; i < listSize; i += size) {
            partSize++;
            if (i + size < listSize) {
                if (partSize == MaxSize) {
                    parts.add(map.tailMap(keys.get(i)));
                    break;
                }
                parts.add(map.subMap(keys.get(i), keys.get(i + size)));
            } else {
                parts.add(map.tailMap(keys.get(i)));
            }
        }
        return parts;
    }

    private int getNumberOfThreads() {
        Map<String, Object> jobParams = ThreadLocalContextUtil.getJobParams();
        int numberOfThreads = 1;
        if (jobParams != null && jobParams.containsKey("number-of-threads")) {
            numberOfThreads = Integer.parseInt(String.valueOf(jobParams.get("number-of-threads")));
            if (numberOfThreads == 0) {
                numberOfThreads = 1;
            }
        }
        return numberOfThreads;
    }

}
