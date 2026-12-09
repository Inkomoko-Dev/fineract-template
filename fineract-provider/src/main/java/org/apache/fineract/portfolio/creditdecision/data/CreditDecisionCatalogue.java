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
package org.apache.fineract.portfolio.creditdecision.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the decision engine can be given. A decision profile only chooses from this list; it never decides
 * anything. Adding an item here is how a newly connected data source becomes available to profiles.
 */
public final class CreditDecisionCatalogue {

    /** What to do when a switched-on parameter has no value for an application. */
    public static final String MISSING_BLOCK = "block";
    public static final String MISSING_NULL = "null";
    public static final String MISSING_OMIT = "omit";
    public static final Set<String> MISSING_POLICIES = Set.of(MISSING_BLOCK, MISSING_NULL, MISSING_OMIT);

    /** Parameters switched on for a brand new profile that is not copied from another one. */
    public static final List<String> STARTER_SET = List.of("amount", "term", "currency", "bscore", "blist");

    private static final List<CreditDecisionData.CatalogueGroup> GROUPS;
    private static final Map<String, CreditDecisionData.CatalogueItem> ITEMS = new LinkedHashMap<>();

    static {
        final List<CreditDecisionData.CatalogueGroup> groups = new ArrayList<>();
        // CGLT-878: Application section identifiers and rule-selection context for GO / NO-GO
        groups.add(group("Application", "Loan application",
                item("amount", "requestedAmount", "Requested amount", "Amount the customer applied for", MISSING_BLOCK),
                item("term", "termMonths", "Loan term", "Requested term in months", MISSING_BLOCK),
                item("currency", "currency", "Currency", "Currency of the product", MISSING_BLOCK),
                item("purpose", "loanPurpose", "Loan purpose", "Stated use of the loan", MISSING_OMIT),
                item("channel", "applicationChannel", "Application channel",
                        "USSD, mobile app or branch — not held in CBS yet (IMS / channel source)", MISSING_OMIT),
                item("custCat", "customerCategory", "Customer classification",
                        "Host / Refugee strata from client other info", MISSING_NULL),
                item("bizStage", "businessStage", "Business stage",
                        "Running or Idea: the Due Diligence idea-client flag once captured, otherwise from an idea-stage "
                                + "loan product or a future business start date",
                        MISSING_OMIT),
                item("loanCycle", "loanCycle", "Current loan cycle",
                        "Loan counter once disbursed; for a pending application, completed loan cycles plus one (first loan is cycle 1)",
                        MISSING_NULL),
                item("doneCycles", "completedLoanCycles", "Completed loan cycles",
                        "Loans fully repaid with Inkomoko for this client", MISSING_NULL),
                item("tranche", "trancheNumber", "Tranche number",
                        "Next undisbursed tranche (1-based) from the loan's disbursement details; omitted when the loan has none",
                        MISSING_NULL),
                item("selLimit", "selectedLoanLimit", "Selected loan limit",
                        "Approved principal once the application is approved; omitted before approval", MISSING_OMIT),
                item("monthlyRepay", "monthlyRepaymentAmount", "Monthly loan repayment amount",
                        "Fixed EMI amount when set, otherwise the regular instalment (principal plus interest) on the repayment schedule; omitted for loans that do not repay monthly",
                        MISSING_OMIT)));
        groups.add(group("Applicant", "CBS client record", item("age", "applicantAge", "Age", "In completed years", MISSING_NULL),
                item("tenure", "customerTenureMonths", "Months as a customer", "Since the client was first registered", MISSING_NULL),
                item("sector", "businessSector", "Business sector", "Main activity of the business", MISSING_NULL),
                item("kyc", "kycStatus", "KYC status", "Verified, pending or rejected; not held in CBS yet", MISSING_BLOCK),
                item("resid", "countryOfResidence", "Country of residence", "Country on the client's active address", MISSING_NULL),
                item("bizMonths", "monthsInBusiness", "Months in business", "Since the business was started", MISSING_NULL)));
        // CGLT-879: identity (KYC) and business (KYB) evidence for the Applicant section of data sent
        groups.add(group("Applicant KYC", "CBS client identity",
                item("idType", "idType", "Client identification type",
                        "Document type on the client's active identifier; National ID when only Client Other Info holds the number",
                        MISSING_NULL),
                item("idNo", "idNumber", "Client identification number",
                        "Document number on the client's active identifier; otherwise the national ID on Client Other Info",
                        MISSING_NULL),
                item("idFront", "idFrontPhoto", "ID front photo", "Evidence reference for the front of the identity document",
                        MISSING_OMIT),
                item("idBack", "idBackPhoto", "ID back photo", "Evidence reference for the back of the identity document", MISSING_OMIT),
                item("face", "clientFacePhoto", "Client face photo", "Evidence reference for the client's profile image", MISSING_OMIT)));
        groups.add(group("Applicant KYB", "CBS business verification",
                item("bizDesc", "businessDescription", "Business description", "Description held on the loan application", MISSING_OMIT),
                item("bizPhoto", "businessPhoto", "Business photo", "Evidence reference for the loan/business profile image",
                        MISSING_OMIT),
                item("ownerPhoto", "businessOwnerPhoto", "Business owner photo",
                        "Evidence reference for the primary business owner's image", MISSING_OMIT)));
        // CGLT-882: most-recent paid-off loan details alongside existing cycle / active counts
        groups.add(group("Loan history", "CBS loan accounts",
                item("cycles", "completedLoanCycles", "Completed loan cycles", "Loans fully repaid with Inkomoko", MISSING_NULL),
                item("dpd", "maxDaysPastDue12m", "Max days past due", "Worst delay in the last 12 months", MISSING_NULL),
                item("late", "lateInstalments12m", "Late instalments", "Count in the last 12 months", MISSING_NULL),
                item("arrears", "currentArrears", "Current arrears", "Amount overdue today", MISSING_BLOCK),
                item("activeInt", "activeInternalLoanCount", "Active loans with Inkomoko", "Open loan accounts", MISSING_NULL),
                item("prev", "previousLoanStatus", "Previous loan status", "Closed, written off or none", MISSING_NULL),
                item("wo", "writtenOff24m", "Written off (24 months)", "Yes or no", MISSING_NULL),
                item("prevId", "previousLoanId", "Most recent paid-off loan ID",
                        "Closed obligations-met or overpaid loan with the latest payoff date (last repayment) for this client", MISSING_OMIT),
                item("prevAmt", "previousLoanAmount", "Most recent paid-off loan amount",
                        "Approved principal of that paid-off loan", MISSING_OMIT),
                item("prevTerm", "previousLoanTermMonths", "Previous loan approved term",
                        "Approved term of that paid-off loan, expressed in months", MISSING_OMIT),
                item("prevDisb", "previousDisbursementDate", "Previous loan disbursement date",
                        "Disbursement date of that paid-off loan", MISSING_OMIT),
                item("prevMat", "previousMaturityDate", "Previous loan contractual maturity date",
                        "Expected maturity date of that paid-off loan", MISSING_OMIT),
                item("prevPay", "previousPayoffDate", "Previous loan actual payoff date",
                        "Date of the last repayment on that paid-off loan; its closed-on date when no repayment is recorded", MISSING_OMIT),
                item("prevLate", "previousMonthsLate", "Previous loan months paid off late",
                        "Whole months from contractual maturity to actual payoff when payoff is after maturity; otherwise 0",
                        MISSING_OMIT),
                item("prevOnTime", "previousLoanPaidOnTime", "Previous loan paid on time",
                        "Yes when payoff is on or before contractual maturity; No when after", MISSING_OMIT),
                item("prevCur", "previousLoanCurrency", "Previous loan currency", "Currency of that paid-off loan", MISSING_OMIT),
                item("prevMult", "requestedAmountMultiplier", "Requested amount multiplier",
                        "Not calculated yet: multiplier formula and currency basis await Credit Risk confirmation", MISSING_OMIT)));
        groups.add(group("Credit bureau", "CBS bureau report",
                item("bscore", "bureauScore", "Bureau score", "Score on the latest bureau report", MISSING_BLOCK),
                item("blist", "bureauListed", "Listed as defaulter", "Flag on the bureau report", MISSING_BLOCK),
                item("bactive", "bureauActiveLoans", "Active loans at other lenders", "From the bureau report", MISSING_NULL),
                item("bdate", "bureauReportDate", "Report date", "When the bureau report was pulled", MISSING_NULL),
                item("benq", "bureauEnquiryReference", "Enquiry reference", "The bureau's reference for the enquiry", MISSING_NULL),
                item("bfraud", "bureauFraudAlert", "Fraud alert", "Fraud recorded against the client on the bureau report",
                        MISSING_NULL),
                item("bbank", "bureauBankruptcy", "Bankruptcy", "Not held yet: the stored bureau report has no bankruptcy field",
                        MISSING_OMIT),
                item("bmaxLate", "maxHistoricalLatePayoffDays", "Max historical late payoff days",
                        "Maximum historical late payoff days on the latest bureau report", MISSING_NULL),
                item("bextOut", "externalOutstandingAmount", "External outstanding amount",
                        "Total outstanding balance at external lenders from the bureau report", MISSING_NULL),
                item("bextOutUsd", "externalOutstandingUSD", "External outstanding amount (USD)",
                        "Not calculated yet: USD conversion basis and rounding await Credit Risk confirmation", MISSING_OMIT),
                item("bextMth", "existingExternalMonthlyRepayment", "Existing external monthly repayments",
                        "Total scheduled monthly loan repayments at external lenders from the bureau report", MISSING_NULL),
                item("btotDebt", "totalMonthlyDebtRepayment", "Total monthly debt repayment",
                        "Not calculated yet: total monthly debt formula awaits Credit Risk confirmation", MISSING_OMIT),
                item("bdsr", "debtServiceRatio", "Debt service ratio",
                        "Not calculated yet: debt service ratio formula awaits Credit Risk confirmation", MISSING_OMIT),
                item("refName", "refereeName", "Referee name",
                        "Not held yet: referee name (separate from applicant identity) has no CBS source", MISSING_OMIT),
                item("refIdNo", "refereeIdNumber", "Referee ID number",
                        "Not held yet: referee identification number has no CBS source", MISSING_OMIT),
                item("refType", "refereeType", "Referee type", "Not held yet: referee type has no CBS source", MISSING_OMIT),
                item("refConf", "refereeConfirmationOutcome", "Referee confirmation outcome",
                        "Not held yet: referee confirmation outcome has no CBS source", MISSING_OMIT),
                item("psychScore", "psychometricAssessmentScore", "Psychometric assessment score",
                        "Not held yet: psychometric assessment score has no CBS source", MISSING_OMIT)));
        // CGLT-880: Cashflow and supporting assessment fields for repayment-capacity context
        groups.add(group("Cashflow", "CBS cashflow and loan application",
                item("cfSales", "monthlyBusinessSales", "Monthly business sales",
                        "Sales Income (+ Other Income) for the assessment month — Month0 actuals or first projected month",
                        MISSING_NULL),
                item("cfExp", "monthlyBusinessExpenses", "Monthly business expenses",
                        "Purchases + Business Expenses + Household Expenses for the assessment month", MISSING_NULL),
                item("cfNet", "monthlyNetCashFlow", "Monthly net cash flow", "Sales minus expenses for the assessment month",
                        MISSING_NULL),
                item("cfType", "financialAssessmentType", "Financial assessment type",
                        "Actual for Running, Projected for Idea. Before Due Diligence uses an idea-stage loan product or "
                                + "a future business start date → Idea/Projected; after Due Diligence uses is_idea_client. "
                                + "Unknown stage with Month0 still sends Actual",
                        MISSING_OMIT),
                item("cfStmt", "statementReference", "MoMo or bank statement reference",
                        "Evidence reference for a loan document whose name/type mentions statement, MoMo, or bank statement "
                                + "(a bare 'bank' / bank-guarantee letter is not matched)",
                        MISSING_OMIT),
                item("cfUse", "intendedLoanUse", "Intended use of loan funds", "Loan purpose on the application", MISSING_OMIT),
                item("cfUseNote", "loanUseReconfirmationNotes", "Loan-use reconfirmation notes",
                        "Free-text description on the loan when held; otherwise omitted", MISSING_OMIT),
                item("cfLimit", "selectedLoanLimit", "Selected loan limit",
                        "Approved principal once the application is approved; omitted before approval", MISSING_OMIT),
                item("cfRepay", "monthlyRepaymentAmount", "Monthly repayment amount",
                        "Fixed EMI when set, otherwise the regular instalment on the repayment schedule", MISSING_OMIT)));
        groups.add(group("Due diligence", "IMS and SurveyCTO",
                item("ddDone", "dueDiligenceCompleted", "Due diligence completed", "Yes or no", MISSING_BLOCK),
                item("ddRes", "dueDiligenceResult", "Due diligence result", "Recommended amount and finding", MISSING_NULL)));
        GROUPS = Collections.unmodifiableList(groups);
        GROUPS.forEach(g -> g.getItems().forEach(i -> ITEMS.put(i.getKey(), i)));
    }

    private CreditDecisionCatalogue() {}

    public static List<CreditDecisionData.CatalogueGroup> groups() {
        return GROUPS;
    }

    public static Map<String, CreditDecisionData.CatalogueItem> items() {
        return Collections.unmodifiableMap(ITEMS);
    }

    public static boolean isKnown(final String key) {
        return ITEMS.containsKey(key);
    }

    public static CreditDecisionData.CatalogueItem find(final String key) {
        return ITEMS.get(key);
    }

    /** Every catalogue item as a version parameter, with only the given keys switched on. */
    public static List<CreditDecisionData.ParamData> params(final Map<String, Boolean> switchedOn) {
        final List<CreditDecisionData.ParamData> out = new ArrayList<>();
        for (final CreditDecisionData.CatalogueItem item : ITEMS.values()) {
            out.add(new CreditDecisionData.ParamData(item.getKey(), Boolean.TRUE.equals(switchedOn.get(item.getKey())),
                    item.getDefaultField(), item.getDefaultMissing()));
        }
        return out;
    }

    public static List<CreditDecisionData.ParamData> starterParams() {
        final Map<String, Boolean> on = new LinkedHashMap<>();
        STARTER_SET.forEach(k -> on.put(k, Boolean.TRUE));
        return params(on);
    }

    private static CreditDecisionData.CatalogueGroup group(final String name, final String source,
            final CreditDecisionData.CatalogueItem... items) {
        return new CreditDecisionData.CatalogueGroup(name, source, List.of(items));
    }

    private static CreditDecisionData.CatalogueItem item(final String key, final String field, final String label, final String description,
            final String missing) {
        return new CreditDecisionData.CatalogueItem(key, field, label, description, missing);
    }
}
