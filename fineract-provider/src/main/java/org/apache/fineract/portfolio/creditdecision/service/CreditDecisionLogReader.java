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

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.OfficeAccessPredicate;
import org.apache.fineract.organisation.office.domain.OfficeAccessScope;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogCounts;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogEntryData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogFilter;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogPageData;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionOutcome;
import org.apache.fineract.portfolio.creditdecision.exception.CreditDecisionLogNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the decision log a page at a time or exports filtered entries for audit. The list leaves out the large raw
 * request/reply JSON bodies; full rule arrays and raw payloads are loaded when an entry is opened or exported.
 */
@Service
@RequiredArgsConstructor
public class CreditDecisionLogReader {

    public static final int DEFAULT_PAGE_SIZE = 25;
    public static final int MAX_PAGE_SIZE = 100;
    public static final int MAX_EXPORT_ROWS = 5000;
    /** The root office: every office hierarchy starts with it. */
    private static final String ROOT_OFFICE = ".";

    private static final Set<String> DECISIONS = Set.of(CreditDecisionOutcome.AUTO_APPROVE, CreditDecisionOutcome.IC_REVIEW_REQUIRED,
            CreditDecisionOutcome.INELIGIBLE, "NONE");
    private static final Set<String> STATUSES = Set.of("DECIDED", "HELD", "AWAITING");
    private static final Set<String> ASSESSMENT_STATUSES = Set.of(CreditDecisionEngineReply.STATUS_COMPLETED,
            CreditDecisionEngineReply.STATUS_INCOMPLETE, CreditDecisionEngineReply.STATUS_FAILED);
    private static final Map<String, String> SORTS = Map.of("date_desc", "created_on DESC, id DESC", "date_asc",
            "created_on ASC, id ASC", "score_desc", "score DESC, id DESC", "score_asc", "score IS NULL, score ASC, id ASC");

    private static final String LIST_COLUMNS = "id, application_ref, loan_id, customer_ref, profile_id, profile_name, version_no, mode, "
            + "provider, status, decision, score, reason_codes, reply_ms, next_step, created_on, risk_tier, max_exposure, model_version, "
            + "request_id, request_hash, reply_hash, decision_id, decision_scenario, tranche_number, recommended_action, policy_version, "
            + "decision_timestamp, assessment_status, workflow_state, duplicate_conflict, actor_id, actor_name";

    private final JdbcTemplate jdbcTemplate;
    private final PlatformSecurityContext context;

    /** The conditions of a query and the values that go with them. */
    static final class Where {

        final StringBuilder sql = new StringBuilder(" WHERE 1 = 1");
        final List<Object> args = new ArrayList<>();

        Where and(final String condition, final Object... values) {
            sql.append(" AND ").append(condition);
            args.addAll(List.of(values));
            return this;
        }
    }

    @Transactional(readOnly = true)
    public LogPageData page(final LogFilter filter) {
        final ValidatedFilter vf = validate(filter);
        final Where base = baseConditions(filter, vf.mode, vf.assessmentStatus, vf.from, vf.to);
        final LogCounts counts = counts(base);

        final Where narrowed = narrowedConditions(filter, vf);
        final long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_credit_decision_log" + narrowed.sql, Long.class,
                narrowed.args.toArray());

        final int pageSize = Math.max(1, Math.min(filter.getPageSize() <= 0 ? DEFAULT_PAGE_SIZE : filter.getPageSize(), MAX_PAGE_SIZE));
        final int totalPages = (int) Math.max(1, (total + pageSize - 1) / pageSize);
        final int page = Math.max(1, Math.min(filter.getPage(), totalPages));

        final List<Object> args = new ArrayList<>(narrowed.args);
        args.add(pageSize);
        args.add((long) (page - 1) * pageSize);
        final List<LogEntryData> rows = jdbcTemplate.query("SELECT " + LIST_COLUMNS + " FROM m_credit_decision_log" + narrowed.sql
                + " ORDER BY " + SORTS.get(vf.sortKey) + " LIMIT ? OFFSET ?", (rs, i) -> entry(rs, false, false), args.toArray());
        return new LogPageData(rows, total, page, pageSize, totalPages, counts, distinct("risk_tier"), distinct("model_version"));
    }

    /**
     * The filtered rows with rule arrays for Excel export (CGLT-883). An export is never cut short: when more rows match than
     * {@link #MAX_EXPORT_ROWS}, the export is refused and the person is asked to narrow the filters.
     */
    @Transactional(readOnly = true)
    public List<LogEntryData> forExport(final LogFilter filter, final boolean withPayloads) {
        final ValidatedFilter vf = validate(filter);
        final Where narrowed = narrowedConditions(filter, vf);
        final long matching = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_credit_decision_log" + narrowed.sql, Long.class,
                narrowed.args.toArray());
        if (matching > MAX_EXPORT_ROWS) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditdecision.log.export.too.large",
                    matching + " entries match, and an export holds at most " + MAX_EXPORT_ROWS
                            + ". Narrow the filters (for example a date range or one loan) and export again.");
        }
        return jdbcTemplate.query("SELECT * FROM m_credit_decision_log" + narrowed.sql + " ORDER BY " + SORTS.get(vf.sortKey),
                (rs, i) -> entry(rs, true, withPayloads), narrowed.args.toArray());
    }

    /**
     * What a column holds, for the filters to offer. Capped, since a model version is free text from the engine. Only the
     * entries the user may see count, so values from other offices do not show up.
     */
    private List<String> distinct(final String column) {
        final Where scope = new Where();
        officeScope(scope);
        return jdbcTemplate.queryForList("SELECT DISTINCT " + column + " FROM m_credit_decision_log" + scope.sql + " AND " + column
                + " IS NOT NULL AND " + column + " <> '' ORDER BY " + column + " LIMIT 50", String.class, scope.args.toArray());
    }

    /**
     * One entry in full, with the rule-level explanations. The raw request and reply are included only when
     * {@code withPayloads} is set, since they carry borrower data beyond what the explanations need.
     */
    @Transactional(readOnly = true)
    public LogEntryData entry(final Long id, final boolean withPayloads) {
        final Where where = new Where();
        where.and("id = ?", id);
        officeScope(where);
        final List<LogEntryData> rows = jdbcTemplate.query("SELECT * FROM m_credit_decision_log" + where.sql,
                (rs, i) -> entry(rs, true, withPayloads), where.args.toArray());
        if (rows.isEmpty()) {
            throw new CreditDecisionLogNotFoundException(id);
        }
        return rows.get(0);
    }

    private ValidatedFilter validate(final LogFilter filter) {
        final Map<String, String> problems = new LinkedHashMap<>();
        final String decision = decision(filter.getDecision(), problems);
        final String status = choice(filter.getStatus(), STATUSES, "status", "DECIDED, HELD or AWAITING", problems);
        final String mode = choice(filter.getMode(), CreditDecisionService.MODES, "mode", "OFF, SHADOW or LIVE", problems);
        final String assessmentStatus = choice(filter.getAssessmentStatus(), ASSESSMENT_STATUSES, "assessmentStatus",
                "COMPLETED, INCOMPLETE or FAILED", problems);
        final LocalDate from = date(filter.getFrom(), "from", problems);
        final LocalDate to = date(filter.getTo(), "to", problems);
        if (from != null && to != null && from.isAfter(to)) {
            problems.put("from", "The first day cannot be after the last day");
        }
        final String sortKey = blank(filter.getSort()) ? "date_desc" : filter.getSort().trim().toLowerCase(Locale.ROOT);
        if (!SORTS.containsKey(sortKey)) {
            problems.put("sort", "Sort must be date_desc, date_asc, score_desc or score_asc");
        }
        CreditDecisionRules.throwIfAny(problems);
        return new ValidatedFilter(decision, status, mode, assessmentStatus, from, to, sortKey);
    }

    private Where narrowedConditions(final LogFilter filter, final ValidatedFilter vf) {
        final Where narrowed = baseConditions(filter, vf.mode, vf.assessmentStatus, vf.from, vf.to);
        if (vf.decision != null) {
            if ("NONE".equals(vf.decision)) {
                narrowed.and("decision IS NULL");
            } else {
                narrowed.and("decision = ?", vf.decision);
            }
        }
        if (vf.status != null) {
            narrowed.and("status = ?", vf.status);
        }
        return narrowed;
    }

    private Where baseConditions(final LogFilter filter, final String mode, final String assessmentStatus, final LocalDate from,
            final LocalDate to) {
        final Where where = new Where();
        if (filter.getProfileId() != null) {
            where.and("profile_id = ?", filter.getProfileId());
        }
        if (mode != null) {
            where.and("mode = ?", mode);
        }
        if (assessmentStatus != null) {
            where.and("assessment_status = ?", assessmentStatus);
        }
        if (filter.getTrancheNumber() != null) {
            where.and("tranche_number = ?", filter.getTrancheNumber());
        }
        if (!blank(filter.getSearch())) {
            final String trimmed = filter.getSearch().trim();
            final String like = "%" + escapeLike(trimmed) + "%";
            final Long exactLoanId = parsePositiveLong(trimmed);
            if (exactLoanId != null) {
                where.and("(loan_id = ? OR application_ref LIKE ? OR customer_ref LIKE ? OR request_id LIKE ? OR decision_id LIKE ?)",
                        exactLoanId, like, like, like, like);
            } else {
                where.and("(application_ref LIKE ? OR customer_ref LIKE ? OR request_id LIKE ? OR decision_id LIKE ?)", like, like, like,
                        like);
            }
        }
        if (!blank(filter.getRiskTier())) {
            where.and("risk_tier = ?", filter.getRiskTier().trim());
        }
        if (!blank(filter.getModelVersion())) {
            where.and("model_version = ?", filter.getModelVersion().trim());
        }
        if (!blank(filter.getReason())) {
            where.and("reason_codes LIKE ?", "%" + escapeLike(filter.getReason().trim()) + "%");
        }
        if (filter.getLoanId() != null) {
            where.and("loan_id = ?", filter.getLoanId());
        }
        // the engine's decision date; rows whose timestamp could not be read fall back to the day CBS received them
        if (from != null) {
            where.and("(decision_date >= ? OR (decision_date IS NULL AND created_on >= ?))", java.sql.Date.valueOf(from),
                    Timestamp.valueOf(from.atStartOfDay()));
        }
        if (to != null) {
            where.and("(decision_date <= ? OR (decision_date IS NULL AND created_on < ?))", java.sql.Date.valueOf(to),
                    Timestamp.valueOf(to.plusDays(1).atStartOfDay()));
        }
        officeScope(where);
        return where;
    }

    /**
     * Only entries whose loan is in one of the user's offices. A user whose scope is the root office sees every entry, as
     * everywhere else on the platform. Anyone else fails closed: an entry with no loan, or a loan with no office, is not shown.
     */
    private void officeScope(final Where where) {
        final OfficeAccessScope scope = context.officeAccessScope();
        if (scope.covers(ROOT_OFFICE)) {
            return;
        }
        final OfficeAccessPredicate access = scope.predicate("co.hierarchy", "go.hierarchy");
        where.and("loan_id IN (SELECT l.id FROM m_loan l LEFT JOIN m_client c ON c.id = l.client_id "
                + "LEFT JOIN m_office co ON co.id = c.office_id LEFT JOIN m_group g ON g.id = l.group_id "
                + "LEFT JOIN m_office go ON go.id = g.office_id WHERE " + access.getSql() + ")", access.getArguments());
    }

    private LogCounts counts(final Where base) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) AS total, SUM(decision = 'AUTO_APPROVE') AS auto_approve, "
                + "SUM(decision = 'IC_REVIEW_REQUIRED') AS ic_review, SUM(decision = 'INELIGIBLE') AS ineligible, "
                + "SUM(status = 'HELD') AS held, SUM(status = 'AWAITING') AS awaiting " + "FROM m_credit_decision_log" + base.sql,
                (rs, i) -> new LogCounts(rs.getLong("total"), rs.getLong("auto_approve"), rs.getLong("ic_review"), rs.getLong("ineligible"),
                        rs.getLong("held"), rs.getLong("awaiting")),
                base.args.toArray());
    }

    /**
     * @param withDetail rule arrays are included (detail and export, not the list)
     * @param withPayloads the raw request and reply are included; only for readers allowed to see raw payloads
     */
    private static LogEntryData entry(final java.sql.ResultSet rs, final boolean withDetail, final boolean withPayloads)
            throws java.sql.SQLException {
        final String requestJson = withPayloads ? rs.getString("request_json") : null;
        final String replyJson = withPayloads ? rs.getString("reply_json") : null;
        final String requestHash = rs.getString("request_hash");
        final String replyHash = rs.getString("reply_hash");
        return new LogEntryData(rs.getLong("id"), rs.getString("application_ref"), (Long) rs.getObject("loan_id"),
                rs.getString("customer_ref"), (Long) rs.getObject("profile_id"), rs.getString("profile_name"),
                (Integer) rs.getObject("version_no"), rs.getString("mode"), rs.getString("provider"), rs.getString("status"),
                rs.getString("decision"), rs.getBigDecimal("score"), rs.getString("reason_codes"), (Integer) rs.getObject("reply_ms"),
                rs.getString("next_step"), requestJson, replyJson, rs.getTimestamp("created_on").toLocalDateTime().toString(),
                rs.getString("risk_tier"), rs.getBigDecimal("max_exposure"), rs.getString("model_version"), rs.getString("request_id"),
                requestHash, replyHash, withPayloads ? integrity(requestJson, requestHash, replyJson, replyHash) : null,
                rs.getString("decision_id"), rs.getString("decision_scenario"), (Integer) rs.getObject("tranche_number"),
                rs.getString("recommended_action"), withDetail ? rs.getString("failed_rules_json") : null,
                withDetail ? rs.getString("passed_rules_json") : null, withDetail ? rs.getString("not_applicable_rules_json") : null,
                withDetail ? rs.getString("deferred_rules_json") : null, withDetail ? rs.getString("failure_reasons_json") : null,
                withDetail ? rs.getString("missing_fields_json") : null, rs.getString("policy_version"),
                rs.getString("decision_timestamp"), rs.getString("assessment_status"), rs.getString("workflow_state"),
                rs.getBoolean("duplicate_conflict"), null, (Long) rs.getObject("actor_id"), rs.getString("actor_name"), false);
    }

    /** INTACT when every stored body still hashes to its stored value, CHANGED when one does not, null without hashes. */
    static String integrity(final String requestJson, final String requestHash, final String replyJson, final String replyHash) {
        if (requestHash == null && replyHash == null) {
            return null;
        }
        final boolean requestOk = requestHash == null || CreditDecisionHash.matches(requestJson, requestHash);
        final boolean replyOk = replyHash == null || CreditDecisionHash.matches(replyJson, replyHash);
        return requestOk && replyOk ? "INTACT" : "CHANGED";
    }

    private static Long parsePositiveLong(final String text) {
        try {
            final long value = Long.parseLong(text);
            return value > 0 ? value : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static String decision(final String raw, final Map<String, String> problems) {
        if (blank(raw)) {
            return null;
        }
        final String value = raw.trim().toUpperCase(Locale.ROOT);
        final String decision = "NONE".equals(value) ? value : CreditDecisionOutcome.normalise(value);
        if (decision == null || !DECISIONS.contains(decision)) {
            problems.put("decision", "Decision must be AUTO_APPROVE, IC_REVIEW_REQUIRED, INELIGIBLE or NONE");
            return null;
        }
        return decision;
    }

    private static String choice(final String raw, final Set<String> allowed, final String param, final String expected,
            final Map<String, String> problems) {
        if (blank(raw)) {
            return null;
        }
        final String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            problems.put(param, param.substring(0, 1).toUpperCase(Locale.ROOT) + param.substring(1) + " must be " + expected);
            return null;
        }
        return value;
    }

    private static LocalDate date(final String raw, final String param, final Map<String, String> problems) {
        if (blank(raw)) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (final DateTimeParseException e) {
            problems.put(param, "Use the date format yyyy-MM-dd");
            return null;
        }
    }

    /** So a typed % or _ is searched for as itself and not as a wildcard. */
    static String escapeLike(final String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static boolean blank(final String text) {
        return text == null || text.isBlank();
    }

    private static final class ValidatedFilter {

        final String decision;
        final String status;
        final String mode;
        final String assessmentStatus;
        final LocalDate from;
        final LocalDate to;
        final String sortKey;

        ValidatedFilter(final String decision, final String status, final String mode, final String assessmentStatus, final LocalDate from,
                final LocalDate to, final String sortKey) {
            this.decision = decision;
            this.status = status;
            this.mode = mode;
            this.assessmentStatus = assessmentStatus;
            this.from = from;
            this.to = to;
            this.sortKey = sortKey;
        }
    }
}
