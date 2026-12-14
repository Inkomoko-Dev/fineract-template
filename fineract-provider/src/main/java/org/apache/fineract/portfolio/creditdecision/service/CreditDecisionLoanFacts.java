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

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.portfolio.client.domain.ClientIdentifierStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads the values the catalogue talks about for one loan application, from the loan, the client, their loan history,
 * the credit bureau report and the due diligence. A key that cannot be worked out is left out of the result, which the
 * profile then treats as missing data. Application channel, KYC status and bankruptcy are not held anywhere in the core
 * system, so they are always missing until a source is added. Photo fields are evidence references (id, name, location),
 * never a fabricated verification outcome.
 */
@Component
@RequiredArgsConstructor
public class CreditDecisionLoanFacts {

    private static final String YES = "Yes";
    private static final String NO = "No";

    /** loan_status_id 200 is approved; lower values are still submitted and pending approval. */
    private static final int LOAN_STATUS_APPROVED = 200;
    /** PeriodFrequencyType.MONTHS ordinal as stored in m_loan.repayment_period_frequency_enum. */
    private static final int REPAYMENT_FREQUENCY_MONTHS = 2;
    // loan_status_id values: 300 active, 600 closed (obligations met), 601 written off, 602 closed (rescheduled), 700 overpaid
    private static final String HISTORY_STATUSES = "300, 600, 601, 700";
    private static final String CLOSED_STATUSES = "600, 601, 602, 700";
    /** Paid-off for Loan History: obligations met or overpaid — not written off or rescheduled. */
    private static final String PAID_OFF_STATUSES = "600, 700";
    /** LoanTransactionType.REPAYMENT as stored in m_loan_transaction.transaction_type_enum. */
    private static final int REPAYMENT_TRANSACTION = 2;

    private final JdbcTemplate jdbc;

    /** A bureau report older than this many days is treated as missing, so the profile's missing-data policy applies. */
    @Value("${fineract.creditdecision.bureau-max-age-days:30}")
    private int bureauMaxAgeDays = 30;

    /**
     * Why the bureau data is missing when a report exists but is too old to use, or null when there is no report or it is
     * fresh enough. Lets the caller tell the loan officer to pull a new report rather than just "bureau score missing".
     */
    public String staleBureauNote(final long loanId) {
        return staleBureauNote(loanId, LocalDate.now(ZoneOffset.UTC));
    }

    public String staleBureauNote(final long loanId, final LocalDate today) {
        final Session s = new Session(loanId, today);
        s.header();
        if (!s.bureauStale) {
            return null;
        }
        return s.bureauAgeDays == null
                ? "The credit bureau report has no date, so it cannot be used. Pull a fresh report."
                : "The credit bureau report is " + s.bureauAgeDays + " days old and reports older than " + bureauMaxAgeDays
                        + " days are not used. Pull a fresh report.";
    }

    public Map<String, Object> resolve(final long loanId, final Collection<String> keys) {
        return resolve(loanId, keys, LocalDate.now(ZoneOffset.UTC));
    }

    public Map<String, Object> resolve(final long loanId, final Collection<String> keys, final LocalDate today) {
        final Map<String, Object> out = new LinkedHashMap<>();
        final Session s = new Session(loanId, today);
        for (final String key : keys) {
            final Object value = s.value(key);
            if (value != null) {
                out.put(key, value);
            }
        }
        return out;
    }

    /** One resolution pass. Remembers what it already looked up so several keys share one query. */
    private final class Session {

        private final long loanId;
        private final LocalDate today;
        private Map<String, Object> loan;
        private Delinquency delinquency;
        private Map<String, Object> bureauSummary;
        private List<Map<String, Object>> bureauAccounts;
        private Long headerId;
        private boolean headerLoaded;
        /** A report exists but none of the candidates is fresh enough. */
        private boolean bureauStale;
        /** Age in days of the newest report found, or null when none of them has a usable date. */
        private Integer bureauAgeDays;
        private Map<String, Object> diligence;
        private boolean diligenceLoaded;
        private Boolean ideaClient;
        private boolean ideaClientLoaded;
        private BigDecimal cachedSales;
        private BigDecimal cachedExpenses;
        /** Actual / Projected when known; null when the Idea/Running flag is unset and no projection rows exist. */
        private String cachedAssessmentType;
        private boolean cashflowLoaded;
        private Map<String, Object> identifier;
        private boolean identifierLoaded;
        private Map<String, Object> paidOffLoan;
        private boolean paidOffLoaded;

        Session(final long loanId, final LocalDate today) {
            this.loanId = loanId;
            this.today = today;
        }

        Object value(final String key) {
            switch (key) {
                case "amount":
                    return plain(loan().get("principal_amount_proposed"));
                case "term":
                    return termMonths();
                case "currency":
                    return loan().get("currency_code");
                case "purpose":
                    return codeValue(loan().get("loanpurpose_cv_id"));
                case "custCat":
                    return customerCategory();
                case "bizStage":
                    return businessStage();
                case "loanCycle":
                    return loanCycle();
                case "doneCycles":
                case "cycles":
                    return clientId() == null ? null : count("loan_status_id IN (600, 700)");
                case "tranche":
                    return trancheNumber();
                case "selLimit":
                    return selectedLoanLimit();
                case "monthlyRepay":
                    return monthlyRepaymentAmount();
                case "age":
                    return age();
                case "tenure":
                    return tenureMonths();
                case "sector":
                    // the client classification is what the business sector is kept in
                    return codeValue(client().get("client_classification_cv_id"));
                case "dpd":
                    return delinquency().hasHistory ? (Object) delinquency().maxDays : null;
                case "late":
                    return delinquency().hasHistory ? (Object) delinquency().late : null;
                case "arrears":
                    return arrears();
                case "activeInt":
                    return clientId() == null ? null : count("loan_status_id = 300");
                case "prev":
                    return previousLoanStatus();
                case "wo":
                    return clientId() == null ? null : writtenOffRecently();
                case "prevId":
                    return paidOffField("id");
                case "prevAmt":
                    return plain(paidOffAmount());
                case "prevTerm":
                    return paidOffTermMonths();
                case "prevDisb":
                    return paidOffDate("disbursedon_date");
                case "prevMat":
                    return paidOffDate("expected_maturedon_date");
                case "prevPay":
                    return paidOffDate("payoff_date");
                case "prevLate":
                    return paidOffMonthsLate();
                case "prevOnTime":
                    return paidOffOnTime();
                case "prevCur":
                    return paidOffField("currency_code");
                case "bscore":
                    return bureauScore();
                case "blist":
                    return bureauNumber("npa_accounts_all_sectors", true);
                case "bactive":
                    return bureauNumber("open_accounts_all_sectors", false);
                case "bdate":
                    return bureauReportDate();
                case "benq":
                    return bureauEnquiryReference();
                case "bfraud":
                    return bureauNumber("fc_all_sectors", true);
                case "bmaxLate":
                    return bureauMaxLatePayoffDays();
                case "bextOut":
                    return bureauExternalSum("balance_amount");
                case "bextMth":
                    return bureauExternalSum("scheduled_payment_amount");
                case "resid":
                    return countryOfResidence();
                case "bizMonths":
                    return monthsInBusiness();
                case "cfSales":
                    return cashflowAmount("sales");
                case "cfExp":
                    return cashflowAmount("expenses");
                case "cfNet":
                    return cashflowAmount("net");
                case "cfType":
                    return financialAssessmentType();
                case "cfStmt":
                    return statementReference();
                case "cfUse":
                    return codeValue(loan().get("loanpurpose_cv_id"));
                case "cfUseNote":
                    return loanUseNotes();
                case "cfLimit":
                    return selectedLoanLimit();
                case "cfRepay":
                    return monthlyRepaymentAmount();
                case "idType":
                    return identifierField("idType");
                case "idNo":
                    return identifierField("idNumber");
                case "idFront":
                    return identifierPhoto("front");
                case "idBack":
                    return identifierPhoto("back");
                case "face":
                    return clientFacePhoto();
                case "bizDesc":
                    return businessDescription();
                case "bizPhoto":
                    return businessPhoto();
                case "ownerPhoto":
                    return businessOwnerPhoto();
                case "ddDone":
                    return diligence() == null ? null : (isTrue(diligence().get("is_due_diligence_signed")) ? YES : NO);
                case "ddRes":
                    return dueDiligenceResult();
                default:
                    // channel, kyc status, bankruptcy and requestedAmountMultiplier: not held / not confirmed yet
                    return null;
            }
        }

        // ---------------------------------------------------------------- loan and client

        private Map<String, Object> loan() {
            if (loan == null) {
                final List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT l.client_id, l.loan_status_id, l.currency_code, l.principal_amount_proposed, l.approved_principal, "
                                + "l.fixed_emi_amount, l.term_frequency, l.term_period_frequency_enum, l.loanpurpose_cv_id, l.loan_counter, "
                                + "l.generic_loan_counter, l.repay_every, l.repayment_period_frequency_enum, l.description, "
                                + "p.name AS product_name FROM m_loan l LEFT JOIN m_product_loan p ON p.id = l.product_id WHERE l.id = ?",
                        loanId);
                loan = rows.isEmpty() ? Map.of() : rows.get(0);
            }
            return loan;
        }

        private Long clientId() {
            final Object id = loan().get("client_id");
            return id == null ? null : ((Number) id).longValue();
        }

        private Map<String, Object> client() {
            final Long id = clientId();
            if (id == null) {
                return Map.of();
            }
            final List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT date_of_birth, submittedon_date, activation_date, client_classification_cv_id, image_id FROM m_client WHERE id = ?",
                    id);
            return rows.isEmpty() ? Map.of() : rows.get(0);
        }

        private Object termMonths() {
            return months(loan().get("term_frequency"), loan().get("term_period_frequency_enum"));
        }

        /** Host / Refugee (or other) strata label from client other info; omitted when none is set. */
        private Object customerCategory() {
            final Long id = clientId();
            if (id == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList(
                    "SELECT cv.code_value FROM m_client_other_info oi JOIN m_code_value cv ON cv.id = oi.strata_cv_id "
                            + "WHERE oi.client_id = ? ORDER BY oi.id DESC LIMIT 1",
                    String.class, id);
            return rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank() ? null : rows.get(0);
        }

        /**
         * Running / Idea. The Due Diligence idea-client flag (m_loan_decision.is_idea_client) is authoritative once it has
         * been captured. The request is sent at Review Application, before Due Diligence, so until then the stage is read
         * from the loan product (idea-stage products) or the client's business start date (future start → Idea). Omitted
         * when neither source has a value.
         */
        private Object businessStage() {
            final Map<String, Object> d = diligence();
            if (d != null && d.containsKey("is_idea_client") && d.get("is_idea_client") != null) {
                return isTrue(d.get("is_idea_client")) ? "Idea" : "Running";
            }
            final Boolean inferred = inferredIdeaBeforeDueDiligence();
            if (inferred == null) {
                return null;
            }
            return inferred ? "Idea" : "Running";
        }

        /**
         * The cycle this application is for, numbered the way CBS numbers it: one more than the highest cycle the client
         * already has, active loans included. loan_counter / generic_loan_counter are only filled when a loan is
         * disbursed, so a pending application has none; its cycle is the higher of the client's highest other loan counter
         * and the number of loans they have completed, plus one (a first loan is cycle 1). Omitted only when the
         * application has no client.
         */
        private Object loanCycle() {
            final Object counter = loan().get("loan_counter");
            if (counter != null) {
                return ((Number) counter).intValue();
            }
            final Object generic = loan().get("generic_loan_counter");
            if (generic != null) {
                return ((Number) generic).intValue();
            }
            if (clientId() == null) {
                return null;
            }
            final Long highestOther = jdbc.queryForObject(
                    "SELECT MAX(COALESCE(loan_counter, generic_loan_counter)) FROM m_loan WHERE client_id = ? AND id <> ?", Long.class,
                    clientId(), loanId);
            return (int) (Math.max(highestOther == null ? 0L : highestOther, count("loan_status_id IN (600, 700)")) + 1);
        }

        /**
         * Approved principal, but only once the application has been approved. CBS copies the requested amount into
         * approved_principal when the application is submitted, so before approval it is not a selected limit.
         */
        private Object selectedLoanLimit() {
            final Object status = loan().get("loan_status_id");
            if (status == null || ((Number) status).intValue() < LOAN_STATUS_APPROVED) {
                return null;
            }
            return plain(loan().get("approved_principal"));
        }

        /**
         * The regular monthly instalment: the loan's fixed EMI when it has one, otherwise the instalment (principal plus
         * interest) that occurs most often on the repayment schedule, so a smaller first instalment or a final rounding
         * instalment does not stand in for it. Omitted when the loan is known not to repay monthly, or when there is no
         * instalment to report.
         */
        private Object monthlyRepaymentAmount() {
            if (repaysOtherThanMonthly()) {
                return null;
            }
            final Object fixed = loan().get("fixed_emi_amount");
            if (fixed != null) {
                return plain(fixed);
            }
            final List<BigDecimal> rows = jdbc.queryForList(
                    "SELECT COALESCE(principal_amount, 0) + COALESCE(interest_amount, 0) AS instalment FROM m_loan_repayment_schedule "
                            + "WHERE loan_id = ? AND installment > 0 AND COALESCE(principal_amount, 0) > 0 "
                            + "GROUP BY instalment ORDER BY COUNT(*) DESC, instalment DESC LIMIT 1",
                    BigDecimal.class, loanId);
            return rows.isEmpty() || rows.get(0) == null ? null : plain(rows.get(0));
        }

        /** True only when the loan is known to repay on a cycle other than every one month. */
        private boolean repaysOtherThanMonthly() {
            final Object every = loan().get("repay_every");
            final Object frequency = loan().get("repayment_period_frequency_enum");
            if (every == null || frequency == null) {
                return false;
            }
            return ((Number) every).intValue() != 1 || ((Number) frequency).intValue() != REPAYMENT_FREQUENCY_MONTHS;
        }

        /**
         * Next undisbursed tranche (1-based) from this loan's disbursement-detail rows. Omits when there are no rows
         * (a loan without a tranche is not assumed to be tranche 1) or when every tranche is already paid.
         */
        private Object trancheNumber() {
            // Inkomoko schema: expected_disburse_date / disbursedon_date (not Apache's *_disbursement_* names)
            final List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT id, disbursedon_date FROM m_loan_disbursement_detail WHERE loan_id = ? "
                            + "ORDER BY expected_disburse_date IS NULL, expected_disburse_date, id",
                    loanId);
            if (rows.isEmpty()) {
                return null;
            }
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).get("disbursedon_date") == null) {
                    return i + 1;
                }
            }
            return null;
        }

        private Object age() {
            final LocalDate born = date(client().get("date_of_birth"));
            return born == null || born.isAfter(today) ? null : (Object) Period.between(born, today).getYears();
        }

        private Object tenureMonths() {
            final Map<String, Object> client = client();
            LocalDate since = date(client.get("submittedon_date"));
            if (since == null) {
                since = date(client.get("activation_date"));
            }
            return since == null || since.isAfter(today) ? null : (Object) ChronoUnit.MONTHS.between(since, today);
        }

        /** The country on the client's address that is in use, the newest one if there are several. */
        private Object countryOfResidence() {
            final Long id = clientId();
            if (id == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList("SELECT cv.code_value FROM m_client_address ca "
                    + "JOIN m_address a ON a.id = ca.address_id JOIN m_code_value cv ON cv.id = a.country_id "
                    + "WHERE ca.client_id = ? AND ca.is_active = 1 ORDER BY ca.id DESC LIMIT 1", String.class, id);
            return rows.isEmpty() ? null : rows.get(0);
        }

        /**
         * Whole months since the business was started: the earliest start date on the client's business details, or for
         * a business entity the "in business since" date.
         */
        private Object monthsInBusiness() {
            final LocalDate since = businessStartDate();
            return since == null || since.isAfter(today) ? null : (Object) ChronoUnit.MONTHS.between(since, today);
        }

        /** Earliest business start date held on the client's business records, or null when none is recorded. */
        private LocalDate businessStartDate() {
            final Long id = clientId();
            if (id == null) {
                return null;
            }
            final List<Date> rows = jdbc.queryForList("SELECT MIN(started) FROM (SELECT business_creation_date AS started FROM "
                    + "m_business_detail WHERE client_id = ? UNION ALL SELECT in_business_since FROM m_client_non_person WHERE client_id = ?) b",
                    Date.class, id, id);
            return rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).toLocalDate();
        }

        /**
         * The client's active identifier only ({@link ClientIdentifierStatus#ACTIVE} on {@code m_client_identifier.active}).
         * Inactive rows are never used (CGLT-879 D-02). Returns null when the client has none active.
         */
        private Map<String, Object> identifier() {
            if (!identifierLoaded) {
                identifierLoaded = true;
                final Long id = clientId();
                if (id != null) {
                    final List<Map<String, Object>> rows = jdbc.queryForList(
                            "SELECT ci.id, ci.document_key, cv.code_value AS document_type FROM m_client_identifier ci "
                                    + "JOIN m_code_value cv ON cv.id = ci.document_type_id WHERE ci.client_id = ? AND ci.active = ? "
                                    + "ORDER BY ci.id DESC LIMIT 1",
                            id, ClientIdentifierStatus.ACTIVE.getValue());
                    identifier = rows.isEmpty() ? null : rows.get(0);
                }
            }
            return identifier;
        }

        /**
         * ID type / number from the active client identifier when one exists. Most real clients have no identifier row
         * and keep the national ID on Client Other Info instead (CGLT-879 D-01); that number is used when there is no
         * active identifier, with type "National ID".
         */
        private Object identifierField(final String which) {
            final Map<String, Object> row = identifier();
            if (row != null) {
                if ("idType".equals(which)) {
                    return row.get("document_type");
                }
                final Object key = row.get("document_key");
                return key == null || key.toString().isBlank() ? null : key.toString();
            }
            final String nationalId = otherInfoNationalId();
            if (nationalId == null) {
                return null;
            }
            return "idType".equals(which) ? "National ID" : nationalId;
        }

        /** National identification number from Client Other Info, or null when blank / absent. */
        private String otherInfoNationalId() {
            final Long id = clientId();
            if (id == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList(
                    "SELECT national_identification_number FROM m_client_other_info WHERE client_id = ? "
                            + "AND national_identification_number IS NOT NULL AND TRIM(national_identification_number) <> '' "
                            + "ORDER BY id DESC LIMIT 1",
                    String.class, id);
            return rows.isEmpty() ? null : rows.get(0).trim();
        }

        /**
         * Evidence reference for an ID-side document whose name or type mentions {@code side} (front/back). Prefer
         * documents on the chosen identifier over client-level files so a later unrelated client upload cannot win.
         * Label-based only; no verification outcome is inferred when nothing matches.
         */
        private Object identifierPhoto(final String side) {
            final Map<String, Object> row = identifier();
            if (row == null) {
                return null;
            }
            final long identifierId = ((Number) row.get("id")).longValue();
            final String needle = side.toLowerCase(Locale.ROOT);
            final List<Map<String, Object>> docs = jdbc.queryForList(
                    "SELECT d.id, d.name, d.file_name, d.location FROM m_document d "
                            + "LEFT JOIN m_code_value cv ON cv.id = d.document_type_cv_id "
                            + "WHERE ((d.parent_entity_type = 'client_identifiers' AND d.parent_entity_id = ?) "
                            + "OR (d.parent_entity_type = 'clients' AND d.parent_entity_id = ?)) "
                            + "AND (LOWER(COALESCE(d.name, '')) LIKE ? OR LOWER(COALESCE(d.file_name, '')) LIKE ? "
                            + "OR LOWER(COALESCE(cv.code_value, '')) LIKE ?) "
                            + "ORDER BY CASE WHEN d.parent_entity_type = 'client_identifiers' THEN 0 ELSE 1 END, d.id DESC LIMIT 1",
                    identifierId, clientId(), "%" + needle + "%", "%" + needle + "%", "%" + needle + "%");
            return docs.isEmpty() ? null : evidenceRef(docs.get(0));
        }

        private Object clientFacePhoto() {
            final Object imageId = client().get("image_id");
            return imageId == null ? null : imageRef(((Number) imageId).longValue());
        }

        private Object businessDescription() {
            final Object description = loan().get("description");
            return description == null || description.toString().isBlank() ? null : description.toString().trim();
        }

        /** Prefer the Kiva/business profile image on the loan; otherwise omit. */
        private Object businessPhoto() {
            final List<Map<String, Object>> docs = jdbc.queryForList(
                    "SELECT id, name, file_name, location FROM m_document WHERE parent_entity_type = 'loans' AND parent_entity_id = ? "
                            + "AND is_kiva_profile_image = 1 ORDER BY id DESC LIMIT 1",
                    loanId);
            return docs.isEmpty() ? null : evidenceRef(docs.get(0));
        }

        /** Active primary owner by highest ownership share that has an image. */
        private Object businessOwnerPhoto() {
            final Long id = clientId();
            if (id == null) {
                return null;
            }
            final List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT image_id FROM m_business_owners WHERE client_id = ? AND image_id IS NOT NULL AND is_active = 1 "
                            + "ORDER BY ownership DESC, id ASC LIMIT 1",
                    id);
            if (rows.isEmpty() || rows.get(0).get("image_id") == null) {
                return null;
            }
            return imageRef(((Number) rows.get(0).get("image_id")).longValue());
        }

        private Object imageRef(final long imageId) {
            final List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, location FROM m_image WHERE id = ?", imageId);
            if (rows.isEmpty()) {
                return null;
            }
            final Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("imageId", ((Number) rows.get(0).get("id")).longValue());
            final Object location = rows.get(0).get("location");
            if (location != null && !location.toString().isBlank()) {
                ref.put("location", location.toString());
            }
            return ref;
        }

        private Object evidenceRef(final Map<String, Object> doc) {
            final Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("documentId", ((Number) doc.get("id")).longValue());
            final Object name = doc.get("name");
            if (name != null && !name.toString().isBlank()) {
                ref.put("name", name.toString());
            }
            final Object fileName = doc.get("file_name");
            if (fileName != null && !fileName.toString().isBlank()) {
                ref.put("fileName", fileName.toString());
            }
            final Object location = doc.get("location");
            if (location != null && !location.toString().isBlank()) {
                ref.put("location", location.toString());
            }
            return ref;
        }

        private String codeValue(final Object codeValueId) {
            if (codeValueId == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList("SELECT code_value FROM m_code_value WHERE id = ?", String.class,
                    ((Number) codeValueId).longValue());
            return rows.isEmpty() ? null : rows.get(0);
        }

        // ---------------------------------------------------------------- loan history (other loans of the client)

        private long count(final String statusClause) {
            return jdbc.queryForObject("SELECT COUNT(*) FROM m_loan WHERE client_id = ? AND id <> ? AND " + statusClause, Long.class,
                    clientId(), loanId);
        }

        private Object arrears() {
            if (clientId() == null) {
                return null;
            }
            return plain(jdbc.queryForObject("SELECT COALESCE(SUM(a.total_overdue_derived), 0) FROM m_loan_arrears_aging a "
                    + "JOIN m_loan l ON l.id = a.loan_id WHERE l.client_id = ? AND l.id <> ? AND l.loan_status_id = 300", BigDecimal.class,
                    clientId(), loanId));
        }

        private Object previousLoanStatus() {
            if (clientId() == null) {
                return null;
            }
            final List<Integer> rows = jdbc.queryForList("SELECT loan_status_id FROM m_loan WHERE client_id = ? AND id <> ? "
                    + "AND loan_status_id IN (" + CLOSED_STATUSES + ") ORDER BY id DESC LIMIT 1", Integer.class, clientId(), loanId);
            if (rows.isEmpty()) {
                return "NONE";
            }
            return rows.get(0) == 601 ? "WRITTEN_OFF" : "CLOSED";
        }

        /**
         * Most recent paid-off loan for this client (status 600/700), excluding the application under review. "Most
         * recent" is by payoff date: the date of the loan's last repayment, or its closed-on date when no repayment is
         * recorded. Overpaid loans are often never given a closed-on date, and migrated loans can carry a closed-on date
         * from the migration, so the closed-on date alone is not reliable. Ties go to the higher id.
         */
        private Map<String, Object> paidOffLoan() {
            if (paidOffLoaded) {
                return paidOffLoan;
            }
            paidOffLoaded = true;
            if (clientId() == null) {
                return null;
            }
            final List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT m_loan.id, approved_principal, principal_amount_proposed, term_frequency, term_period_frequency_enum, "
                            + "currency_code, disbursedon_date, expected_maturedon_date, closedon_date, "
                            + "(SELECT MAX(t.transaction_date) FROM m_loan_transaction t WHERE t.loan_id = m_loan.id "
                            + "AND t.transaction_type_enum = " + REPAYMENT_TRANSACTION + " AND t.is_reversed = 0) AS last_repayment_date "
                            + "FROM m_loan WHERE client_id = ? AND id <> ? AND loan_status_id IN (" + PAID_OFF_STATUSES + ")",
                    clientId(), loanId);
            Map<String, Object> latest = null;
            LocalDate latestDate = null;
            for (final Map<String, Object> row : rows) {
                final LocalDate payoff = payoffDate(row);
                if (latest == null || isLaterPayoff(payoff, latestDate, row, latest)) {
                    latest = row;
                    latestDate = payoff;
                }
            }
            if (latest != null) {
                latest.put("payoff_date", latestDate);
            }
            paidOffLoan = latest;
            return paidOffLoan;
        }

        /** Last repayment date, or the closed-on date when the loan has no repayment on record. */
        private LocalDate payoffDate(final Map<String, Object> row) {
            final LocalDate lastRepayment = date(row.get("last_repayment_date"));
            return lastRepayment != null ? lastRepayment : date(row.get("closedon_date"));
        }

        /** Later payoff wins; a loan with no payoff date loses to one that has one; equal dates go to the higher id. */
        private static boolean isLaterPayoff(final LocalDate candidate, final LocalDate current, final Map<String, Object> candidateRow,
                final Map<String, Object> currentRow) {
            if (candidate == null) {
                return current == null && idOf(candidateRow) > idOf(currentRow);
            }
            if (current == null) {
                return true;
            }
            final int byDate = candidate.compareTo(current);
            return byDate != 0 ? byDate > 0 : idOf(candidateRow) > idOf(currentRow);
        }

        private static long idOf(final Map<String, Object> row) {
            return ((Number) row.get("id")).longValue();
        }

        private Object paidOffField(final String column) {
            final Map<String, Object> row = paidOffLoan();
            if (row == null) {
                return null;
            }
            final Object value = row.get(column);
            if (value instanceof Number && "id".equals(column)) {
                return ((Number) value).longValue();
            }
            return value;
        }

        private Object paidOffAmount() {
            final Map<String, Object> row = paidOffLoan();
            if (row == null) {
                return null;
            }
            final Object approved = row.get("approved_principal");
            return approved != null ? approved : row.get("principal_amount_proposed");
        }

        private Object paidOffTermMonths() {
            final Map<String, Object> row = paidOffLoan();
            return row == null ? null : months(row.get("term_frequency"), row.get("term_period_frequency_enum"));
        }

        private Object paidOffDate(final String column) {
            final Map<String, Object> row = paidOffLoan();
            if (row == null) {
                return null;
            }
            final LocalDate value = date(row.get(column));
            return value == null ? null : value.toString();
        }

        private Object paidOffMonthsLate() {
            final Map<String, Object> row = paidOffLoan();
            if (row == null) {
                return null;
            }
            final LocalDate maturity = date(row.get("expected_maturedon_date"));
            final LocalDate payoff = date(row.get("payoff_date"));
            if (maturity == null || payoff == null) {
                return null;
            }
            if (!payoff.isAfter(maturity)) {
                return 0L;
            }
            return ChronoUnit.MONTHS.between(maturity, payoff);
        }

        private Object paidOffOnTime() {
            final Map<String, Object> row = paidOffLoan();
            if (row == null) {
                return null;
            }
            final LocalDate maturity = date(row.get("expected_maturedon_date"));
            final LocalDate payoff = date(row.get("payoff_date"));
            if (maturity == null || payoff == null) {
                return null;
            }
            return payoff.isAfter(maturity) ? NO : YES;
        }

        private Object writtenOffRecently() {
            final long found = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM m_loan WHERE client_id = ? AND id <> ? AND loan_status_id = 601 AND writtenoffon_date >= ?",
                    Long.class, clientId(), loanId, Date.valueOf(today.minusMonths(24)));
            return found > 0 ? YES : NO;
        }

        /**
         * Looks at every instalment that fell due in the last 12 months on the client's other loans. An instalment paid
         * late is late by the days between its due date and the day it was settled; an unpaid one by the days since.
         */
        private Delinquency delinquency() {
            if (delinquency != null) {
                return delinquency;
            }
            delinquency = new Delinquency();
            if (clientId() == null) {
                return delinquency;
            }
            delinquency.hasHistory = count("loan_status_id IN (" + HISTORY_STATUSES + ")") > 0;
            if (!delinquency.hasHistory) {
                return delinquency;
            }
            final List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT rs.duedate, rs.obligations_met_on_date, rs.completed_derived FROM m_loan_repayment_schedule rs "
                            + "JOIN m_loan l ON l.id = rs.loan_id WHERE l.client_id = ? AND l.id <> ? AND l.loan_status_id IN ("
                            + HISTORY_STATUSES + ") AND rs.duedate > ? AND rs.duedate <= ?",
                    clientId(), loanId, Date.valueOf(today.minusMonths(12)), Date.valueOf(today));
            for (final Map<String, Object> row : rows) {
                final LocalDate due = date(row.get("duedate"));
                final LocalDate settled = date(row.get("obligations_met_on_date"));
                final long days = ChronoUnit.DAYS.between(due, isTrue(row.get("completed_derived")) && settled != null ? settled : today);
                if (days > 0) {
                    delinquency.late++;
                    delinquency.maxDays = (int) Math.max(delinquency.maxDays, days);
                }
            }
            return delinquency;
        }

        // ---------------------------------------------------------------- credit bureau

        /**
         * The report pulled for this loan, or else the client's latest one, whichever is fresh enough. A report older
         * than the limit is not used: the bureau values come back missing and the profile decides what that means.
         */
        private Long header() {
            if (!headerLoaded) {
                headerLoaded = true;
                final List<Map<String, Object>> candidates = new java.util.ArrayList<>();
                candidates.addAll(jdbc.queryForList(
                        "SELECT id, report_date, created_on_utc FROM m_transunion_crb_header WHERE loan_id = ? ORDER BY id DESC LIMIT 1",
                        loanId));
                if (clientId() != null) {
                    candidates.addAll(jdbc.queryForList(
                            "SELECT id, report_date, created_on_utc FROM m_transunion_crb_header WHERE client_id = ? ORDER BY id DESC LIMIT 1",
                            clientId()));
                }
                Integer newestAge = null;
                boolean anyDated = false;
                for (final Map<String, Object> row : candidates) {
                    final LocalDate reported = reportedOn(row);
                    if (reported == null) {
                        continue;
                    }
                    anyDated = true;
                    final int age = (int) ChronoUnit.DAYS.between(reported, today);
                    if (age <= bureauMaxAgeDays) {
                        headerId = ((Number) row.get("id")).longValue();
                        return headerId;
                    }
                    newestAge = newestAge == null ? age : Math.min(newestAge, age);
                }
                if (!candidates.isEmpty()) {
                    bureauStale = true;
                    bureauAgeDays = anyDated ? newestAge : null;
                }
            }
            return headerId;
        }

        /** The bureau's own report date when it can be read, else the day the report was stored. */
        private LocalDate reportedOn(final Map<String, Object> row) {
            final Object raw = row.get("report_date");
            if (raw != null && !raw.toString().isBlank()) {
                final String text = raw.toString().trim();
                try {
                    return OffsetDateTime.parse(text).toLocalDate();
                } catch (final DateTimeParseException ignored) {
                    // try the next shape
                }
                try {
                    return LocalDateTime.parse(text).toLocalDate();
                } catch (final DateTimeParseException ignored) {
                    // try the next shape
                }
                try {
                    return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
                } catch (final DateTimeParseException ignored) {
                    // fall back to when it was stored
                }
            }
            final Object stored = row.get("created_on_utc");
            if (stored instanceof java.sql.Timestamp) {
                return ((java.sql.Timestamp) stored).toLocalDateTime().toLocalDate();
            }
            if (stored instanceof LocalDateTime) {
                return ((LocalDateTime) stored).toLocalDate();
            }
            return null;
        }

        private Object bureauScore() {
            if (header() == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList(
                    "SELECT positive_score FROM m_transunion_crb_score_output WHERE header_id = ? ORDER BY id DESC LIMIT 1", String.class,
                    header());
            if (rows.isEmpty() || rows.get(0) == null) {
                return null;
            }
            try {
                return new BigDecimal(rows.get(0).trim());
            } catch (final NumberFormatException e) {
                return null;
            }
        }

        private Object bureauNumber(final String column, final boolean asYesNo) {
            if (header() == null) {
                return null;
            }
            if (bureauSummary == null) {
                final List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT npa_accounts_all_sectors, open_accounts_all_sectors, fc_all_sectors FROM m_transunion_crb_summary "
                                + "WHERE header_id = ? "
                                + "ORDER BY id DESC LIMIT 1",
                        header());
                bureauSummary = rows.isEmpty() ? Map.of() : rows.get(0);
            }
            final Object raw = bureauSummary.get(column);
            if (raw == null) {
                return null;
            }
            final long n = ((Number) raw).longValue();
            return asYesNo ? (n > 0 ? YES : NO) : (Object) n;
        }

        private Object bureauReportDate() {
            if (header() == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList("SELECT report_date FROM m_transunion_crb_header WHERE id = ?", String.class,
                    header());
            return rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank() ? null : rows.get(0);
        }

        /** The reference the bureau gave the enquiry, so the engine and the bureau can be matched up. */
        private Object bureauEnquiryReference() {
            if (header() == null) {
                return null;
            }
            final List<String> rows = jdbc.queryForList("SELECT request_no FROM m_transunion_crb_header WHERE id = ?", String.class,
                    header());
            return rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank() ? null : rows.get(0).trim();
        }

        private List<Map<String, Object>> bureauAccounts() {
            if (header() == null) {
                return List.of();
            }
            if (bureauAccounts == null) {
                bureauAccounts = jdbc.queryForList(
                        "SELECT worst_arrear, arrear_days, balance_amount, scheduled_payment_amount, is_my_account "
                                + "FROM m_transunion_crb_account WHERE header_id = ?",
                        header());
            }
            return bureauAccounts;
        }

        private Object bureauMaxLatePayoffDays() {
            final List<Map<String, Object>> accounts = bureauAccounts();
            if (accounts.isEmpty()) {
                return null;
            }
            Integer max = null;
            for (final Map<String, Object> row : accounts) {
                Integer days = parseWholeNumber(row.get("worst_arrear"));
                if (days == null) {
                    days = parseWholeNumber(row.get("arrear_days"));
                }
                if (days != null && (max == null || days > max)) {
                    max = days;
                }
            }
            return max;
        }

        private Object bureauExternalSum(final String column) {
            final List<Map<String, Object>> accounts = bureauAccounts();
            if (accounts.isEmpty()) {
                return null;
            }
            BigDecimal sum = null;
            for (final Map<String, Object> row : accounts) {
                if (isMyAccount(row.get("is_my_account"))) {
                    continue;
                }
                final BigDecimal value = parseDecimal(row.get(column));
                if (value != null) {
                    sum = sum == null ? value : sum.add(value);
                }
            }
            return sum == null ? null : sum.stripTrailingZeros().toPlainString();
        }

        private static boolean isMyAccount(final Object raw) {
            if (raw == null) {
                return false;
            }
            if (raw instanceof Boolean) {
                return (Boolean) raw;
            }
            if (raw instanceof Number) {
                return ((Number) raw).intValue() != 0;
            }
            final String s = raw.toString().trim();
            return "true".equalsIgnoreCase(s) || "1".equals(s) || "yes".equalsIgnoreCase(s);
        }

        private static Integer parseWholeNumber(final Object raw) {
            final BigDecimal d = parseDecimal(raw);
            return d == null ? null : d.intValue();
        }

        private static BigDecimal parseDecimal(final Object raw) {
            if (raw == null) {
                return null;
            }
            if (raw instanceof BigDecimal) {
                return (BigDecimal) raw;
            }
            if (raw instanceof Number) {
                return BigDecimal.valueOf(((Number) raw).doubleValue());
            }
            final String s = raw.toString().trim().replace(",", "");
            if (s.isEmpty()) {
                return null;
            }
            try {
                return new BigDecimal(s);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        // ---------------------------------------------------------------- due diligence

        private Map<String, Object> diligence() {
            if (!diligenceLoaded) {
                diligenceLoaded = true;
                final List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT is_due_diligence_signed, is_reject_due_diligence, due_diligence_recommended_amount, "
                                + "due_diligence_term_frequency, due_diligence_term_period_frequency_type, is_idea_client "
                                + "FROM m_loan_decision WHERE loan_id = ?",
                        loanId);
                diligence = rows.isEmpty() ? null : rows.get(0);
            }
            return diligence;
        }

        // ---------------------------------------------------------------- cashflow (CGLT-880)

        /**
         * Explicit Idea flag from due diligence when set. Null means the flag is not on the decision row yet (scoring
         * often runs at Review Application before due diligence writes it).
         */
        private Boolean ideaClientFlag() {
            if (!ideaClientLoaded) {
                ideaClientLoaded = true;
                final Map<String, Object> d = diligence();
                if (d == null || d.get("is_idea_client") == null) {
                    ideaClient = null;
                } else {
                    ideaClient = isTrue(d.get("is_idea_client"));
                }
            }
            return ideaClient;
        }

        private Object financialAssessmentType() {
            loadCashflow();
            return cachedAssessmentType;
        }

        private Object cashflowAmount(final String which) {
            loadCashflow();
            if ("sales".equals(which)) {
                return plain(cachedSales);
            }
            if ("expenses".equals(which)) {
                return plain(cachedExpenses);
            }
            // a missing side is not a zero — only return net when both sides were sourced
            if (cachedSales == null || cachedExpenses == null) {
                return null;
            }
            return plain(cachedSales.subtract(cachedExpenses));
        }

        /**
         * Idea / Running for cashflow before Due Diligence writes {@code is_idea_client}. Same rule as
         * {@link #businessStage()}: an idea-stage loan product, or a future business start date, is Idea; a start date
         * today or earlier (on a non-idea product) is Running; unknown when neither signal is held.
         */
        private Boolean inferredIdeaBeforeDueDiligence() {
            if (ideaStageProduct()) {
                return Boolean.TRUE;
            }
            final LocalDate started = businessStartDate();
            if (started == null) {
                return null;
            }
            return started.isAfter(today);
        }

        /**
         * CBS idea-stage / starter products are named with "idea-stage" (e.g. Islamic-idea-stage, Proj-Idea-Stage). Used
         * before Due Diligence writes {@code is_idea_client} so Idea applications are not scored on Month0 Actual
         * (CGLT-880 D-07).
         */
        private boolean ideaStageProduct() {
            final Object name = loan().get("product_name");
            if (name == null) {
                return false;
            }
            final String normalized = name.toString().toLowerCase(Locale.ROOT).replace('_', '-').replace(' ', '-');
            return normalized.contains("idea-stage");
        }

        /**
         * Idea-stage uses first projected month amounts — never historical Month0 labelled Actual (CGLT-880 D-07).
         * Running uses Month0 actuals. Before Due Diligence the flag is unset: infer Idea/Running from the idea-stage
         * product name or business start date (same as {@code businessStage}); when that is also unknown, send Month0
         * Actual when those rows exist (D-01). Projection rows alone never force Projected (D-04).
         */
        private void loadCashflow() {
            if (cashflowLoaded) {
                return;
            }
            cashflowLoaded = true;
            Boolean idea = ideaClientFlag();
            if (idea == null) {
                idea = inferredIdeaBeforeDueDiligence();
            }
            final boolean useProjected;
            if (Boolean.TRUE.equals(idea)) {
                useProjected = true;
                cachedAssessmentType = "Projected";
            } else if (Boolean.FALSE.equals(idea)) {
                useProjected = false;
                cachedAssessmentType = "Actual";
            } else {
                // Stage unknown at Review Application. Prefer Actual Month0; omit when none exist (D-01).
                useProjected = false;
                if (!hasActualMonth0Rows()) {
                    cachedAssessmentType = null;
                    return;
                }
                cachedAssessmentType = "Actual";
            }
            if (useProjected) {
                // Idea: projections only — never fall back to Month0 actuals (D-07).
                cachedSales = projectedSum(
                        "cashFlowT.code_value = 'INCOME' AND particularT.code_value IN ('Sales Income', 'Other Income')");
                cachedExpenses = projectedSum(
                        "cashFlowT.code_value = 'EXPENSE' AND particularT.code_value IN ('Purchases', 'Business Expenses', 'Household Expenses')");
                return;
            }
            cachedSales = actualMonth0Sum(
                    "cashFlowT.code_value = 'INCOME' AND particularT.code_value IN ('Sales Income', 'Other Income')");
            cachedExpenses = actualMonth0Sum(
                    "cashFlowT.code_value = 'EXPENSE' AND particularT.code_value IN ('Purchases', 'Business Expenses', 'Household Expenses')");
        }

        private boolean hasActualMonth0Rows() {
            final Long count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM loan_cashflow_information cf "
                            + "JOIN m_code_value cashFlowT ON cashFlowT.id = cf.`CashFlowType_cd_CashFlowType` "
                            + "JOIN m_code_value particularT ON particularT.id = cf.`ParticularType_cd_ParticularType` "
                            + "WHERE cf.loan_id = ? AND (("
                            + "cashFlowT.code_value = 'INCOME' AND particularT.code_value IN ('Sales Income', 'Other Income')) OR ("
                            + "cashFlowT.code_value = 'EXPENSE' AND particularT.code_value IN ('Purchases', 'Business Expenses', 'Household Expenses')))",
                    Long.class, loanId);
            return count != null && count > 0L;
        }

        private BigDecimal actualMonth0Sum(final String typeClause) {
            final List<BigDecimal> rows = jdbc.query(
                    "SELECT COALESCE(SUM(cf.`Month0`), 0) FROM loan_cashflow_information cf "
                            + "JOIN m_code_value cashFlowT ON cashFlowT.id = cf.`CashFlowType_cd_CashFlowType` "
                            + "JOIN m_code_value particularT ON particularT.id = cf.`ParticularType_cd_ParticularType` "
                            + "WHERE cf.loan_id = ? AND " + typeClause,
                    (rs, i) -> rs.getBigDecimal(1), loanId);
            if (rows.isEmpty() || rows.get(0) == null) {
                return null;
            }
            // distinguish "no cashflow rows at all" from a real zero total
            final Long count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM loan_cashflow_information cf "
                            + "JOIN m_code_value cashFlowT ON cashFlowT.id = cf.`CashFlowType_cd_CashFlowType` "
                            + "JOIN m_code_value particularT ON particularT.id = cf.`ParticularType_cd_ParticularType` "
                            + "WHERE cf.loan_id = ? AND " + typeClause,
                    Long.class, loanId);
            return count == null || count == 0L ? null : rows.get(0);
        }

        private BigDecimal projectedSum(final String typeClause) {
            final List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT proj.schedule_id AS installment, COALESCE(SUM(proj.amount), 0) AS total "
                            + "FROM m_loan_cashflow_projection proj "
                            + "JOIN loan_cashflow_information info ON info.id = proj.cashflow_info_id "
                            + "JOIN m_code_value cashFlowT ON cashFlowT.id = info.`CashFlowType_cd_CashFlowType` "
                            + "JOIN m_code_value particularT ON particularT.id = info.`ParticularType_cd_ParticularType` "
                            + "WHERE info.loan_id = ? AND " + typeClause + " GROUP BY proj.schedule_id ORDER BY proj.schedule_id ASC LIMIT 1",
                    loanId);
            if (rows.isEmpty() || rows.get(0).get("total") == null) {
                return null;
            }
            final Object total = rows.get(0).get("total");
            return total instanceof BigDecimal ? (BigDecimal) total : new BigDecimal(total.toString());
        }

        /**
         * Bank / MoMo / statement evidence on the loan. Matches statement or momo in the name/type, or "bank statement"
         * (not a bare "bank", so a bank guarantee letter is not picked — CGLT-880 D-05).
         */
        private Object statementReference() {
            final List<Map<String, Object>> docs = jdbc.queryForList(
                    "SELECT d.id, d.name, d.file_name, d.location FROM m_document d "
                            + "LEFT JOIN m_code_value cv ON cv.id = d.document_type_cv_id "
                            + "WHERE d.parent_entity_type = 'loans' AND d.parent_entity_id = ? AND ("
                            + "LOWER(COALESCE(d.name, '')) LIKE '%statement%' OR LOWER(COALESCE(d.file_name, '')) LIKE '%statement%' "
                            + "OR LOWER(COALESCE(cv.code_value, '')) LIKE '%statement%' "
                            + "OR LOWER(COALESCE(d.name, '')) LIKE '%momo%' OR LOWER(COALESCE(d.file_name, '')) LIKE '%momo%' "
                            + "OR LOWER(COALESCE(cv.code_value, '')) LIKE '%momo%' "
                            + "OR LOWER(COALESCE(d.name, '')) LIKE '%bank statement%' "
                            + "OR LOWER(COALESCE(d.file_name, '')) LIKE '%bank statement%' "
                            + "OR LOWER(COALESCE(cv.code_value, '')) LIKE '%bank statement%') "
                            + "ORDER BY d.id DESC LIMIT 1",
                    loanId);
            if (docs.isEmpty()) {
                return null;
            }
            final Map<String, Object> doc = docs.get(0);
            final Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("documentId", ((Number) doc.get("id")).longValue());
            final Object name = doc.get("name");
            if (name != null && !name.toString().isBlank()) {
                ref.put("name", name.toString());
            }
            final Object fileName = doc.get("file_name");
            if (fileName != null && !fileName.toString().isBlank()) {
                ref.put("fileName", fileName.toString());
            }
            final Object location = doc.get("location");
            if (location != null && !location.toString().isBlank()) {
                ref.put("location", location.toString());
            }
            return ref;
        }

        private Object loanUseNotes() {
            final Object description = loan().get("description");
            return description == null || description.toString().isBlank() ? null : description.toString().trim();
        }

        private Object dueDiligenceResult() {
            final Map<String, Object> d = diligence();
            if (d == null || !isTrue(d.get("is_due_diligence_signed"))) {
                return null;
            }
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("result", isTrue(d.get("is_reject_due_diligence")) ? "REJECTED" : "PASSED");
            out.put("recommendedAmount", plain(d.get("due_diligence_recommended_amount")));
            out.put("recommendedTermMonths",
                    months(d.get("due_diligence_term_frequency"), d.get("due_diligence_term_period_frequency_type")));
            return out;
        }
    }

    private static final class Delinquency {

        private boolean hasHistory;
        private int maxDays;
        private int late;
    }

    /** Whole months for a term given in days (0), weeks (1), months (2) or years (3). */
    static Long months(final Object frequency, final Object type) {
        if (frequency == null || type == null) {
            return null;
        }
        final int n = ((Number) frequency).intValue();
        switch (((Number) type).intValue()) {
            case 0:
                return Math.round(n / 30.0);
            case 1:
                return Math.round(n * 7 / 30.0);
            case 2:
                return (long) n;
            case 3:
                return (long) n * 12;
            default:
                return null;
        }
    }

    /** 40000.000000 as 40000, and never as 4E+4, so the request reads the way a person would write it. */
    static Object plain(final Object value) {
        if (!(value instanceof BigDecimal)) {
            return value;
        }
        final BigDecimal stripped = ((BigDecimal) value).stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static boolean isTrue(final Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return value instanceof Number && ((Number) value).intValue() != 0;
    }

    private static LocalDate date(final Object value) {
        if (value instanceof java.sql.Date) {
            return ((java.sql.Date) value).toLocalDate();
        }
        if (value instanceof java.util.Date) {
            return new java.sql.Date(((java.util.Date) value).getTime()).toLocalDate();
        }
        if (value instanceof LocalDate) {
            return (LocalDate) value;
        }
        return null;
    }
}
