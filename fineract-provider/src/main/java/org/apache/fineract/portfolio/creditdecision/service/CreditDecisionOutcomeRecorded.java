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
package org.apache.fineract.portfolio.creditdecision.service;

import lombok.Getter;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.springframework.security.core.context.SecurityContext;

/**
 * Published when the decision engine's outcome for a loan application has been recorded. The loan account module listens
 * to it to carry out LIVE directives (auto Due Diligence / IC routing, or INELIGIBLE rejection).
 *
 * <p>Carries the publisher's tenant and security context because {@code SpringConfig} dispatches application events on an
 * async executor, and {@link org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil} is a plain
 * {@link ThreadLocal} — without this snapshot the listener would run with no tenant and silently fail (CGLT-876 D-01).
 */
@Getter
public final class CreditDecisionOutcomeRecorded {

    private final Long loanId;
    /** AUTO_APPROVE, IC_REVIEW_REQUIRED or INELIGIBLE. */
    private final String decision;
    private final String reasonCodes;
    /** The product's profile is Live, so the directive is carried out. In Shadow it is only recorded. */
    private final boolean live;
    /**
     * True when the engine reply was held back from automation (missing/contradictory recommended action, full DD, …).
     * Held INELIGIBLE stays off IC and is not auto-rejected; held GO/REVIEW stay at Review Application (no auto Due
     * Diligence / IC route) (CGLT-876 D-07).
     */
    private final boolean held;
    /** Snapshot from the publishing thread; may be null in unit tests. */
    private final FineractContext fineractContext;
    /** Snapshot from the publishing thread; may be null in unit tests. */
    private final SecurityContext securityContext;

    public CreditDecisionOutcomeRecorded(final Long loanId, final String decision, final String reasonCodes, final boolean live,
            final boolean held, final FineractContext fineractContext, final SecurityContext securityContext) {
        this.loanId = loanId;
        this.decision = decision;
        this.reasonCodes = reasonCodes;
        this.live = live;
        this.held = held;
        this.fineractContext = fineractContext;
        this.securityContext = securityContext;
    }

    /** Compatibility for callers that do not distinguish held replies or carry context. */
    public CreditDecisionOutcomeRecorded(final Long loanId, final String decision, final String reasonCodes, final boolean live) {
        this(loanId, decision, reasonCodes, live, false, null, null);
    }

    /** Compatibility for callers that set held but do not carry context (unit tests). */
    public CreditDecisionOutcomeRecorded(final Long loanId, final String decision, final String reasonCodes, final boolean live,
            final boolean held) {
        this(loanId, decision, reasonCodes, live, held, null, null);
    }
}
