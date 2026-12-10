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

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Compatibility facade over the eager {@link CronTargetRegistry} index. Prefer injecting {@link CronTargetRegistry}.
 * No classpath rescan is performed on miss.
 */
public final class CronMethodParser {

    private CronMethodParser() {}

    public static class ClassMethodNamesPair {

        public String className;
        public String methodName;
    }

    private static volatile Map<String, ClassMethodNamesPair> targetMethodMap = Collections.emptyMap();

    static void replaceIndex(final Map<String, ClassMethodNamesPair> index) {
        targetMethodMap = index == null ? Collections.emptyMap() : index;
    }

    /**
     * Lookup only — does not rescan the classpath when the job name is missing.
     */
    public static ClassMethodNamesPair findTargetMethodDetails(final String attributeValue) {
        return targetMethodMap.get(attributeValue);
    }

    /** Test helper to install a known index without Spring. */
    static void resetForTests(final Map<String, ClassMethodNamesPair> index) {
        replaceIndex(index == null ? new HashMap<>() : new HashMap<>(index));
    }
}
