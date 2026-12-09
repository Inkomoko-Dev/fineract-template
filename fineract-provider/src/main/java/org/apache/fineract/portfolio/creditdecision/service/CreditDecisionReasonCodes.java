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

import com.google.common.base.Splitter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionCatalogue;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData;

/** Stable reason tags for the exception queue (CGLT-849 FR-01). */
public final class CreditDecisionReasonCodes {

    public static final String ENGINE_TIMEOUT = "ENGINE_TIMEOUT";
    public static final String ENGINE_UNAVAILABLE = "ENGINE_UNAVAILABLE";
    public static final String PAYLOAD_VALIDATION = "PAYLOAD_VALIDATION";
    public static final String MISSING_KYC = "MISSING_KYC";
    public static final String BUREAU_MISSING = "BUREAU_MISSING";
    public static final String POLICY_HOLD = "POLICY_HOLD";
    public static final String SEND_STUCK = "SEND_STUCK";
    public static final String KILL_SWITCH = "KILL_SWITCH";
    /** The engine gave no recommended action, or one that is not proceed, reject or full DD. Held for manual review. */
    public static final String ENGINE_NO_RECOMMENDATION = "ENGINE_NO_RECOMMENDATION";
    /** The engine's outcome and recommended action contradict each other. Held for manual review. */
    public static final String ENGINE_OUTCOME_CONFLICT = "ENGINE_OUTCOME_CONFLICT";
    /** The engine recommends full due diligence, which is always manual. */
    public static final String ENGINE_FULL_DD = "ENGINE_FULL_DD";
    public static final String EXCEPTION_OVERRIDE_MANUAL_IC = "EXCEPTION_OVERRIDE_MANUAL_IC";
    /** Pre-approval revalidation: another active loan appeared for the borrower. */
    public static final String REVALIDATION_CONCURRENT_LOANS = "REVALIDATION_CONCURRENT_LOANS";
    /** Pre-approval revalidation: arrears on other open loans exceeded the policy tolerance. */
    public static final String REVALIDATION_ARREARS = "REVALIDATION_ARREARS";
    /** Pre-approval revalidation: the application is no longer waiting for approval. */
    public static final String REVALIDATION_STATUS_CHANGED = "REVALIDATION_STATUS_CHANGED";
    /** GO routing could not resolve an IC level from the currency matrix (CGLT-876 D-08). */
    public static final String IC_LEVEL_UNRESOLVED = "IC_LEVEL_UNRESOLVED";
    /** Loan currency/country does not match the office entity context (CGLT-877 D-10). */
    public static final String ENTITY_MISMATCH = "ENTITY_MISMATCH";
    /** Engine endpoint is configured with plain http instead of https (CGLT-877 D-09). */
    public static final String CONFIG_HTTPS = "CONFIG_HTTPS";
    public static final String UNKNOWN = "UNKNOWN";

    private CreditDecisionReasonCodes() {}

    public static String forException(final String kind, final String message) {
        if (CreditDecisionLoanData.EXCEPTION_STUCK.equals(kind)) {
            return SEND_STUCK;
        }
        final String text = message == null ? "" : message.toLowerCase(Locale.ROOT);
        if (text.contains("timeout") || text.contains("timed out")) {
            return ENGINE_TIMEOUT;
        }
        if (text.contains("circuit") || text.contains("could not be reached") || text.contains("not connected")
                || text.contains("unavailable") || text.contains("connection refused") || text.contains("http 5")) {
            return ENGINE_UNAVAILABLE;
        }
        // revalidation before PAYLOAD_VALIDATION — "revalidation" contains "validation"
        if (text.contains("arrears") || text.contains("overdue")) {
            return REVALIDATION_ARREARS;
        }
        if (text.contains("concurrent") || text.contains("open loan")) {
            return REVALIDATION_CONCURRENT_LOANS;
        }
        if (text.contains("no longer waiting for approval") || text.contains("status changed")) {
            return REVALIDATION_STATUS_CHANGED;
        }
        if (text.contains("validation") || text.contains("invalid") || text.contains("refused the request")
                || text.contains("http 4")) {
            return PAYLOAD_VALIDATION;
        }
        if (text.contains("kyc") || text.contains("identity") || text.contains("national id")) {
            return MISSING_KYC;
        }
        if (text.contains("bureau") || text.contains("crb") || text.contains("credit report")) {
            return BUREAU_MISSING;
        }
        if (text.contains("kill switch")) {
            return KILL_SWITCH;
        }
        if (text.contains("does not match the office") || text.contains("entity currency") || text.contains("entityid")) {
            return ENTITY_MISMATCH;
        }
        if (text.contains("must start with http") || text.contains("must use https")) {
            return CONFIG_HTTPS;
        }
        if (text.contains("missing") || text.contains("held") || text.contains("verify") || text.contains("not sent")) {
            return POLICY_HOLD;
        }
        return UNKNOWN;
    }

    /**
     * Every reason tag that applies, the one {@link #forException} gives first. A held application lists the details it
     * is missing by name, and each of them adds the tag of the part of the application it belongs to (for example
     * MISSING_KYC, BUREAU_MISSING, MISSING_CASHFLOW), so a queue entry missing many kinds of detail says so (CGLT-849
     * D-08).
     */
    public static List<String> allForException(final String kind, final String message) {
        final Set<String> tags = new LinkedHashSet<>();
        tags.add(forException(kind, message));
        if (CreditDecisionLoanData.EXCEPTION_HELD.equals(kind) && message != null && message.startsWith(MISSING_PREFIX)) {
            String names = message.substring(MISSING_PREFIX.length());
            final int stale = names.indexOf(". ");
            if (stale >= 0) {
                names = names.substring(0, stale);
            }
            final Set<String> listed = new LinkedHashSet<>();
            for (final String name : Splitter.on(", ").trimResults().omitEmptyStrings().split(names)) {
                listed.add(name);
            }
            for (final CreditDecisionData.CatalogueGroup group : CreditDecisionCatalogue.groups()) {
                for (final CreditDecisionData.CatalogueItem item : group.getItems()) {
                    if (listed.contains(item.getLabel())) {
                        tags.add(tagForItem(group.getName(), item.getKey()));
                    }
                }
            }
        }
        return new ArrayList<>(tags);
    }

    private static final String MISSING_PREFIX = "Missing details: ";

    private static String tagForItem(final String groupName, final String itemKey) {
        if ("kyc".equals(itemKey)) {
            return MISSING_KYC;
        }
        switch (groupName) {
            case "Applicant KYC":
                return MISSING_KYC;
            case "Credit bureau":
                return BUREAU_MISSING;
            default:
                return "MISSING_" + groupName.toUpperCase(Locale.ROOT).replaceAll("[^A-Z]+", "_");
        }
    }

    /** True when {@code codes} contains the tag as a comma-separated token. */
    public static boolean contains(final String codes, final String tag) {
        if (codes == null || tag == null || tag.isBlank()) {
            return false;
        }
        for (final String part : Splitter.on(',').trimResults().omitEmptyStrings().split(codes)) {
            if (tag.equalsIgnoreCase(part)) {
                return true;
            }
        }
        return false;
    }
}
