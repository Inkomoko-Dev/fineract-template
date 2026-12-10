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
package org.apache.fineract.infrastructure.jobs.annotation;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.annotation.PostConstruct;
import org.apache.fineract.infrastructure.jobs.annotation.CronMethodParser.ClassMethodNamesPair;
import org.apache.fineract.infrastructure.jobs.service.JobName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.type.MethodMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

/**
 * Eager, once-only index of {@link CronTarget} methods. Fails fast on duplicate JobName mappings.
 */
@Component
public class CronTargetRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(CronTargetRegistry.class);

    private static final String SEARCH_PACKAGE = "org.apache.fineract.";
    private static final String CRON_ANNOTATION_ATTRIBUTE_NAME = "jobName";
    private static final String RESOURCE_PATTERN = "**/*.class";

    private final Map<String, ClassMethodNamesPair> targetMethodMap = new HashMap<>();
    private final ResourcePatternResolver resourcePatternResolver = new PathMatchingResourcePatternResolver();
    private final MetadataReaderFactory metadataReaderFactory = new CachingMetadataReaderFactory(resourcePatternResolver);

    @PostConstruct
    public void indexCronTargets() throws IOException {
        final Map<String, ClassMethodNamesPair> found = new HashMap<>();
        final Set<String> duplicates = new HashSet<>();

        final String basePackagePath = ClassUtils
                .convertClassNameToResourcePath(new StandardEnvironment().resolveRequiredPlaceholders(SEARCH_PACKAGE));
        String packageSearchPath = ResourcePatternResolver.CLASSPATH_ALL_URL_PREFIX + basePackagePath + "/" + RESOURCE_PATTERN;
        packageSearchPath = packageSearchPath.replace("//", "/");
        final Resource[] resources = resourcePatternResolver.getResources(packageSearchPath);
        for (final Resource resource : resources) {
            if (!resource.isReadable()) {
                continue;
            }
            final MetadataReader metadataReader = metadataReaderFactory.getMetadataReader(resource);
            final Set<MethodMetadata> metadataSet = metadataReader.getAnnotationMetadata()
                    .getAnnotatedMethods(CronTarget.class.getName());
            if (metadataSet == null || metadataSet.isEmpty()) {
                continue;
            }
            for (final MethodMetadata metadata : metadataSet) {
                final Map<String, Object> attributes = metadata.getAnnotationAttributes(CronTarget.class.getName());
                if (attributes == null) {
                    continue;
                }
                final JobName attributeValue = (JobName) attributes.get(CRON_ANNOTATION_ATTRIBUTE_NAME);
                final String jobName = attributeValue.toString();
                final ClassMethodNamesPair pair = new ClassMethodNamesPair();
                pair.className = metadata.getDeclaringClassName();
                pair.methodName = metadata.getMethodName();
                if (found.containsKey(jobName)) {
                    final ClassMethodNamesPair existing = found.get(jobName);
                    duplicates.add(jobName + " -> " + existing.className + "#" + existing.methodName + " AND " + pair.className + "#"
                            + pair.methodName);
                } else {
                    found.put(jobName, pair);
                }
            }
        }

        if (!duplicates.isEmpty()) {
            throw new IllegalStateException("Duplicate @CronTarget JobName mappings detected: " + duplicates);
        }

        this.targetMethodMap.clear();
        this.targetMethodMap.putAll(found);
        // Keep legacy static cache in sync for any remaining callers.
        CronMethodParser.replaceIndex(Collections.unmodifiableMap(this.targetMethodMap));
        LOG.info("Indexed {} @CronTarget job method(s)", this.targetMethodMap.size());
    }

    public ClassMethodNamesPair findTargetMethodDetails(final String jobName) {
        return this.targetMethodMap.get(jobName);
    }

    public Set<String> getIndexedJobNames() {
        return Collections.unmodifiableSet(this.targetMethodMap.keySet());
    }

    public boolean isEmpty() {
        return this.targetMethodMap.isEmpty();
    }
}
