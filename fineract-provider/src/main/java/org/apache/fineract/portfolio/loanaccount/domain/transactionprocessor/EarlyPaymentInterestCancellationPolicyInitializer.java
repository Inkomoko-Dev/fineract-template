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
package org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import javax.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * CGLT-819: reads the cutoff for {@link EarlyPaymentInterestCancellationPolicy}. A blank or invalid value leaves the
 * new rule off. An invalid value is logged, not fatal, so a typo cannot stop the server.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EarlyPaymentInterestCancellationPolicyInitializer {

    static final String PROPERTY = "fineract.loan.early-payment.proportional-cancellation-from";
    static final String KEEP_FIRST_DISCOUNT_PROPERTY = "fineract.loan.early-payment.keep-first-discount-from";

    private final Environment environment;

    @PostConstruct
    void init() {
        final String value = environment.getProperty(PROPERTY);
        EarlyPaymentInterestCancellationPolicy.setProportionalCancellationFrom(parse(value));
        log.info("CGLT-819 proportional early-payment interest cancellation applies from: {}",
                EarlyPaymentInterestCancellationPolicy.getProportionalCancellationFrom() == null ? "not configured (off)"
                        : EarlyPaymentInterestCancellationPolicy.getProportionalCancellationFrom());
        EarlyPaymentInterestCancellationPolicy.setKeepFirstDiscountFrom(parse(KEEP_FIRST_DISCOUNT_PROPERTY,
                environment.getProperty(KEEP_FIRST_DISCOUNT_PROPERTY)));
        log.info("CGLT-819 replays keep the early-payment discount of payments first entered from: {}",
                EarlyPaymentInterestCancellationPolicy.getKeepFirstDiscountFrom() == null ? "not configured (off)"
                        : EarlyPaymentInterestCancellationPolicy.getKeepFirstDiscountFrom());
    }

    static LocalDate parse(final String value) {
        return parse(PROPERTY, value);
    }

    static LocalDate parse(final String property, final String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            log.error("Ignoring {}='{}': expected an ISO date such as 2027-01-01. The rule stays off.", property, value);
            return null;
        }
    }
}
