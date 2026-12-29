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
package org.apache.fineract.infrastructure.core.domain;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.Date;
import java.util.HashMap;
import lombok.Getter;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;

@Getter
public class FineractContext implements Serializable {

    private final String contextHolder;
    private final FineractPlatformTenant tenantContext;
    private final String authTokenContext;
    private final HashMap<BusinessDateType, LocalDate> businessDateContext;
    private final ActionContext actionContext;
    private final String jobName;
    private final Date jobStartedAt;

    public FineractContext(final String contextHolder, final FineractPlatformTenant tenantContext, final String authTokenContext,
            final HashMap<BusinessDateType, LocalDate> businessDateContext, final ActionContext actionContext) {
        this(contextHolder, tenantContext, authTokenContext, businessDateContext, actionContext, null, null);
    }

    public FineractContext(final String contextHolder, final FineractPlatformTenant tenantContext, final String authTokenContext,
            final HashMap<BusinessDateType, LocalDate> businessDateContext, final ActionContext actionContext, final String jobName,
            final Date jobStartedAt) {
        this.contextHolder = contextHolder;
        this.tenantContext = tenantContext;
        this.authTokenContext = authTokenContext;
        this.businessDateContext = businessDateContext;
        this.actionContext = actionContext;
        this.jobName = jobName;
        this.jobStartedAt = jobStartedAt;
    }
}
