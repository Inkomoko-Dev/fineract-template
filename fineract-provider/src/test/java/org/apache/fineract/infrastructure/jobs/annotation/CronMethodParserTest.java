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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.jobs.annotation.CronMethodParser.ClassMethodNamesPair;
import org.junit.jupiter.api.Test;

class CronMethodParserTest {

    @Test
    void missDoesNotRescanAndReturnsNull() {
        final Map<String, ClassMethodNamesPair> index = new HashMap<>();
        final ClassMethodNamesPair pair = new ClassMethodNamesPair();
        pair.className = "com.example.JobBean";
        pair.methodName = "run";
        index.put("Known Job", pair);
        CronMethodParser.resetForTests(index);

        assertThat(CronMethodParser.findTargetMethodDetails("Known Job")).isSameAs(pair);
        assertThat(CronMethodParser.findTargetMethodDetails("Missing Job")).isNull();
        // Still only the seeded entry — no classpath rescan side effects.
        assertThat(CronMethodParser.findTargetMethodDetails("Known Job").methodName).isEqualTo("run");
    }
}
