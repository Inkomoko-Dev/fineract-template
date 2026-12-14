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
package org.apache.fineract.portfolio.loanaccount.rescheduleloan.service;

import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.mockito.invocation.Invocation;
import org.springframework.test.util.ReflectionTestUtils;

final class RescheduleServiceTestMocks {

    private static final Set<String> REQUEST_LOOKUPS = Set.of("findById", "findRequestForUpdate");

    private RescheduleServiceTestMocks() {}

    static LoanRescheduleRequestRepository requestRepository(final LoanRescheduleRequest request, final Long loanId) {
        return mock(LoanRescheduleRequestRepository.class, invocation -> {
            final String name = invocation.getMethod().getName();
            if (REQUEST_LOOKUPS.contains(name)) {
                return Optional.of(request);
            }
            if ("findLoanIdByRequestId".equals(name)) {
                return Optional.of(loanId);
            }
            return RETURNS_DEFAULTS.answer(invocation);
        });
    }

    static void mockUnsetCollaborators(final LoanRescheduleRequestWritePlatformServiceImpl service) {
        for (final Field field : LoanRescheduleRequestWritePlatformServiceImpl.class.getDeclaredFields()) {
            final Class<?> type = field.getType();
            if (Modifier.isStatic(field.getModifiers()) || type.isPrimitive() || type.isArray() || type.isEnum()
                    || Modifier.isFinal(type.getModifiers())) {
                continue;
            }
            if (ReflectionTestUtils.getField(service, field.getName()) == null) {
                ReflectionTestUtils.setField(service, field.getName(), mock(type));
            }
        }
    }

    static long firstCallTo(final Object mock, final Set<String> methodNames) {
        return mockingDetails(mock).getInvocations().stream().filter(call -> methodNames.contains(call.getMethod().getName()))
                .mapToLong(Invocation::getSequenceNumber).min().orElseThrow();
    }
}
