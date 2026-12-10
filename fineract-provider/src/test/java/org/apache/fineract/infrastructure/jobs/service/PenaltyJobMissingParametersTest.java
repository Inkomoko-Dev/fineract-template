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

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.service.OfficeReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanOverdueReminderRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanOverdueReminderSettingsRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentReminderRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentReminderSettingsRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanaccount.service.LoanSchedularServiceImpl;
import org.apache.fineract.portfolio.loanaccount.service.LoanWritePlatformService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationContext;

/**
 * Missing required job parameters for Apply penalty must fail loudly (not silently SUCCESS).
 */
@ExtendWith(MockitoExtension.class)
class PenaltyJobMissingParametersTest {

    @Mock
    private ConfigurationDomainService configurationDomainService;
    @Mock
    private LoanReadPlatformService loanReadPlatformService;
    @Mock
    private LoanWritePlatformService loanWritePlatformService;
    @Mock
    private OfficeReadPlatformService officeReadPlatformService;
    @Mock
    private ApplicationContext applicationContext;
    @Mock
    private LoanRepository loanRepository;
    @Mock
    private LoanRepaymentReminderSettingsRepository loanRepaymentReminderSettingsRepository;
    @Mock
    private LoanOverdueReminderSettingsRepository loanOverdueReminderSettingsRepository;
    @Mock
    private LoanRepaymentReminderRepository loanRepaymentReminderRepository;
    @Mock
    private LoanOverdueReminderRepository loanOverdueReminderRepository;
    @Mock
    private PlatformSecurityContext context;
    @Mock
    private FromJsonHelper fromApiJsonHelper;

    @InjectMocks
    private LoanSchedularServiceImpl service;

    @Test
    void missingThreadPoolSizeFailsFast() {
        final Map<String, String> params = new HashMap<>();
        params.put("batch-size", "100");

        assertThatThrownBy(() -> service.applyChargeForOverdueLoans(params)).isInstanceOf(NumberFormatException.class);
    }

    @Test
    void emptyParameterMapFailsFast() {
        // Missing thread-pool-size must fail loudly rather than completing as SUCCESS.
        assertThatThrownBy(() -> service.applyChargeForOverdueLoans(Collections.emptyMap())).isInstanceOf(NumberFormatException.class);
    }
}
