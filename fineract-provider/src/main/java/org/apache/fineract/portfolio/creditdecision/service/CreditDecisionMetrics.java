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
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionLoanData;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Operational metrics for the credit decision control framework (CGLT-849 FR-05). */
@Service
@RequiredArgsConstructor
public class CreditDecisionMetrics {

    /** Protects the TAT percentile queries from unbounded history scans. */
    static final int MAX_RANGE_DAYS = 90;

    private final JdbcTemplate jdbc;

    /** An application should be decided within this many minutes of its first send. */
    @Value("${fineract.creditdecision.tat-sla-minutes:60}")
    private int slaMinutes = 60;

    @Getter
    @Builder
    public static class MetricsData {

        private final String from;
        private final String to;
        private final String currency;
        private final Long productId;
        /** Distinct applications, counted once on their latest recorded step. A resend is not a new application. */
        private final long throughput;
        /**
         * Rows in the decision log for the same filters, left out of the figures: resends, shadow runs and manual
         * entries.
         */
        private final long logRows;
        private final long resends;
        private final long shadowRows;
        private final long manualRows;
        private final long decided;
        private final long autoApprove;
        private final long icReview;
        private final long ineligible;
        private final long held;
        private final long exceptions;
        private final BigDecimal autoApproveRate;
        private final BigDecimal reviewRate;
        private final BigDecimal ineligibleRate;
        private final BigDecimal exceptionRate;
        /** Application turnaround: first send to decision, for decided applications. */
        private final Integer tatP50Ms;
        private final Integer tatP95Ms;
        /** How long the decision engine took to reply, which is only part of the turnaround. */
        private final Integer engineReplyP50Ms;
        private final Integer engineReplyP95Ms;
        private final int slaMinutes;
        private final long withinSla;
        private final long breachedSla;
        private final BigDecimal slaRate;
        private final List<Slice> byProduct;
        private final List<Slice> byRiskTier;
        private final List<Slice> dropOffReasons;
        private final List<DailyPoint> daily;
    }

    /** One bar of a distribution: a product, a risk tier or a reason, and how many applications fall in it. */
    @Getter
    @Builder
    public static class Slice {

        private final String key;
        private final String label;
        private final long count;
        private final long autoApprove;
        private final long icReview;
        private final long ineligible;
    }

    @Getter
    @Builder
    public static class DailyPoint {

        private final String day;
        private final long throughput;
        private final long autoApprove;
        private final long icReview;
        private final long exceptions;
    }

    @Transactional(readOnly = true)
    public MetricsData metrics(final String fromRaw, final String toRaw, final String currency, final Long productId) {
        final Map<String, String> problems = new LinkedHashMap<>();
        final LocalDate from = parseDate(fromRaw, "from", problems);
        final LocalDate to = parseDate(toRaw, "to", problems);
        if (from != null && to != null && from.isAfter(to)) {
            problems.put("from", "The first day cannot be after the last day");
        }
        CreditDecisionRules.throwIfAny(problems);

        final LocalDate end = to == null ? DateUtils.getLocalDateOfTenant() : to;
        final LocalDate start = from == null ? end.minusDays(29) : from;
        if (ChronoUnit.DAYS.between(start, end) > MAX_RANGE_DAYS) {
            problems.put("to", "The range can be at most " + MAX_RANGE_DAYS + " days");
            CreditDecisionRules.throwIfAny(problems);
        }

        final Timestamp windowStart = Timestamp.valueOf(start.atStartOfDay());
        final Timestamp windowEnd = Timestamp.valueOf(end.plusDays(1).atStartOfDay());

        // Which loans the filters let through (currency and product); the log rows themselves are counted separately.
        final StringBuilder loanFilter = new StringBuilder();
        final List<Object> loanArgs = new ArrayList<>();
        if (currency != null && !currency.isBlank()) {
            loanFilter.append(" AND loan.currency_code = ?");
            loanArgs.add(currency.trim().toUpperCase());
        }
        if (productId != null) {
            loanFilter.append(" AND loan.product_id = ?");
            loanArgs.add(productId);
        }

        final String join = " FROM m_credit_decision_log log LEFT JOIN m_loan loan ON loan.id = log.loan_id";
        // every row of the window under the filters, whatever it is
        final List<Object> windowArgs = new ArrayList<>(List.of(windowStart, windowEnd));
        windowArgs.addAll(loanArgs);
        final String windowWhere = " WHERE log.created_on >= ? AND log.created_on < ?" + loanFilter;
        final Map<String, Object> rows = jdbc.queryForMap("SELECT COUNT(*) AS log_rows, " + "SUM(log.mode = 'SHADOW') AS shadow_rows, "
                + "SUM(log.mode <> 'SHADOW' AND (log.request_id IS NULL OR log.loan_id IS NULL OR loan.id IS NULL)) AS manual_rows " + join
                + windowWhere, windowArgs.toArray());
        final long logRows = number(rows.get("log_rows"));
        final long shadowRows = number(rows.get("shadow_rows"));
        final long manualRows = number(rows.get("manual_rows"));

        // An application is counted once, on its latest step in the window. Shadow runs only watch, and rows posted by
        // hand
        // or without a loan did not come from an application, so neither is part of the operating figures.
        final String latest = " AND log.mode <> 'SHADOW' AND log.request_id IS NOT NULL AND log.duplicate_conflict = FALSE "
                + "AND loan.id IS NOT NULL AND log.id = (SELECT MAX(l2.id) FROM m_credit_decision_log l2 WHERE l2.loan_id = log.loan_id "
                + "AND l2.mode <> 'SHADOW' AND l2.request_id IS NOT NULL AND l2.duplicate_conflict = FALSE "
                + "AND l2.created_on >= ? AND l2.created_on < ?)";
        final List<Object> args = new ArrayList<>(windowArgs);
        args.add(windowStart);
        args.add(windowEnd);
        final String where = windowWhere + latest;

        final Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) AS throughput, " + "SUM(log.status = 'DECIDED') AS decided, "
                + "SUM(log.decision = 'AUTO_APPROVE') AS auto_approve, " + "SUM(log.decision = 'IC_REVIEW_REQUIRED') AS ic_review, "
                + "SUM(log.decision = 'INELIGIBLE') AS ineligible, " + "SUM(log.status = 'HELD') AS held, "
                + "SUM(log.status = 'AWAITING' OR log.status = 'HELD') AS exceptions " + join + where, args.toArray());

        final long throughput = number(row.get("throughput"));
        final long decided = number(row.get("decided"));
        final long autoApprove = number(row.get("auto_approve"));
        final long icReview = number(row.get("ic_review"));
        final long ineligible = number(row.get("ineligible"));
        final long held = number(row.get("held"));
        final long exceptions = number(row.get("exceptions"));

        // Turnaround is first send to decision, for decided applications; the engine's own reply time is kept apart.
        // When the first send and the decision are the same log row (synchronous reply), the clock diff is 0 — take at
        // least reply_ms (wall clock of that send) so Application TAT is not stuck at 0 ms (CGLT-849 D-16).
        final String firstSend = "(SELECT MIN(l3.created_on) FROM m_credit_decision_log l3 WHERE l3.loan_id = log.loan_id "
                + "AND l3.mode <> 'SHADOW' AND l3.request_id IS NOT NULL)";
        final String turnaround = "GREATEST(COALESCE(TIMESTAMPDIFF(MICROSECOND, " + firstSend + ", log.created_on) DIV 1000, 0), "
                + "COALESCE(log.reply_ms, 0))";
        final String decidedOnly = where + " AND log.status = 'DECIDED'";
        final Integer tatP50 = percentile(join, decidedOnly, args, turnaround, 0.50);
        final Integer tatP95 = percentile(join, decidedOnly, args, turnaround, 0.95);
        final Integer replyP50 = percentile(join, where + " AND log.reply_ms IS NOT NULL", args, "log.reply_ms", 0.50);
        final Integer replyP95 = percentile(join, where + " AND log.reply_ms IS NOT NULL", args, "log.reply_ms", 0.95);
        final long sla = Math.max(1, slaMinutes);
        final Map<String, Object> slaRow = jdbc.queryForMap(
                "SELECT SUM(" + turnaround + " <= ?) AS within, COUNT(*) AS total " + join + decidedOnly, withArg(args, sla * 60_000L));
        final long withinSla = number(slaRow.get("within"));
        final long slaTotal = number(slaRow.get("total"));

        final List<Slice> byProduct = jdbc.query(
                "SELECT loan.product_id AS id, COALESCE(p.name, CAST(loan.product_id AS CHAR)) AS name, "
                        + "COUNT(*) AS n, SUM(log.decision = 'AUTO_APPROVE') AS a, SUM(log.decision = 'IC_REVIEW_REQUIRED') AS r, "
                        + "SUM(log.decision = 'INELIGIBLE') AS i " + join + " LEFT JOIN m_product_loan p ON p.id = loan.product_id" + where
                        + " GROUP BY loan.product_id, p.name ORDER BY n DESC, name",
                (rs, i) -> Slice.builder().key(String.valueOf(rs.getLong("id"))).label(rs.getString("name")).count(rs.getLong("n"))
                        .autoApprove(rs.getLong("a")).icReview(rs.getLong("r")).ineligible(rs.getLong("i")).build(),
                args.toArray());
        final List<Slice> byRiskTier = jdbc.query(
                "SELECT COALESCE(NULLIF(log.risk_tier, ''), 'NONE') AS tier, COUNT(*) AS n, "
                        + "SUM(log.decision = 'AUTO_APPROVE') AS a, SUM(log.decision = 'IC_REVIEW_REQUIRED') AS r, "
                        + "SUM(log.decision = 'INELIGIBLE') AS i " + join + where + " GROUP BY tier ORDER BY n DESC, tier",
                (rs, i) -> Slice.builder().key(rs.getString("tier")).label(rs.getString("tier")).count(rs.getLong("n"))
                        .autoApprove(rs.getLong("a")).icReview(rs.getLong("r")).ineligible(rs.getLong("i")).build(),
                args.toArray());
        final List<Slice> dropOffReasons = dropOffReasons(join, where, args);

        final List<DailyPoint> daily = jdbc.query(
                "SELECT DATE(log.created_on) AS day, COUNT(*) AS throughput, " + "SUM(log.decision = 'AUTO_APPROVE') AS auto_approve, "
                        + "SUM(log.decision = 'IC_REVIEW_REQUIRED') AS ic_review, "
                        + "SUM(log.status = 'AWAITING' OR log.status = 'HELD') AS exceptions " + join + where
                        + " GROUP BY DATE(log.created_on) ORDER BY day",
                (rs, i) -> DailyPoint.builder().day(rs.getDate("day").toLocalDate().toString()).throughput(rs.getLong("throughput"))
                        .autoApprove(rs.getLong("auto_approve")).icReview(rs.getLong("ic_review")).exceptions(rs.getLong("exceptions"))
                        .build(),
                args.toArray());

        return MetricsData.builder().from(start.toString()).to(end.toString()).currency(currency).productId(productId)
                .throughput(throughput).logRows(logRows).resends(Math.max(0, logRows - shadowRows - manualRows - throughput))
                .shadowRows(shadowRows).manualRows(manualRows).decided(decided).autoApprove(autoApprove).icReview(icReview)
                .ineligible(ineligible).held(held).exceptions(exceptions).autoApproveRate(rate(autoApprove, decided))
                .reviewRate(rate(icReview, decided)).ineligibleRate(rate(ineligible, decided)).exceptionRate(rate(exceptions, throughput))
                .tatP50Ms(tatP50).tatP95Ms(tatP95).engineReplyP50Ms(replyP50).engineReplyP95Ms(replyP95).slaMinutes((int) sla)
                .withinSla(withinSla).breachedSla(Math.max(0, slaTotal - withinSla)).slaRate(rate(withinSla, slaTotal)).byProduct(byProduct)
                .byRiskTier(byRiskTier).dropOffReasons(dropOffReasons).daily(daily).build();
    }

    /** Applications that did not reach a decision, grouped by the reason they are waiting for. */
    private List<Slice> dropOffReasons(final String join, final String where, final List<Object> args) {
        final List<Map<String, Object>> waiting = jdbc.queryForList(
                "SELECT d.request_status AS request_status, d.error_message AS message, " + "log.status AS log_status " + join
                        + " LEFT JOIN m_loan_credit_decision d ON d.loan_id = log.loan_id" + where + " AND log.status <> 'DECIDED'",
                args.toArray());
        final Map<String, Long> counts = new LinkedHashMap<>();
        for (final Map<String, Object> w : waiting) {
            final String requestStatus = (String) w.get("request_status");
            final String kind = CreditDecisionLoanData.FAILED.equals(requestStatus) ? CreditDecisionLoanData.EXCEPTION_FAILED
                    : CreditDecisionLoanData.EXCEPTION_HELD;
            final String message = (String) w.get("message");
            final String reason = "AWAITING".equals(w.get("log_status")) && message == null ? "AWAITING_DECISION"
                    : CreditDecisionReasonCodes.forException(kind, message);
            counts.merge(reason, 1L, Long::sum);
        }
        final List<Slice> out = new ArrayList<>();
        counts.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .forEach(e -> out.add(Slice.builder().key(e.getKey()).label(e.getKey()).count(e.getValue()).build()));
        return out;
    }

    private static Object[] withArg(final List<Object> args, final Object extra) {
        final List<Object> all = new ArrayList<>();
        all.add(extra);
        all.addAll(args);
        return all.toArray();
    }

    /**
     * Reads a single percentile of {@code expression} via COUNT + ORDER BY LIMIT 1 OFFSET n, which avoids loading every
     * value into memory.
     */
    private Integer percentile(final String join, final String where, final List<Object> args, final String expression, final double p) {
        final Long count = jdbc.queryForObject("SELECT COUNT(*) " + join + where, Long.class, args.toArray());
        if (count == null || count == 0) {
            return null;
        }
        final long offset = Math.min(count - 1, Math.max(0, (long) Math.ceil(p * count) - 1));
        final List<Long> one = jdbc.query("SELECT " + expression + " AS v " + join + where + " ORDER BY v ASC LIMIT 1 OFFSET " + offset,
                (rs, i) -> rs.getLong(1), args.toArray());
        return one.isEmpty() ? null : (int) Math.min(Integer.MAX_VALUE, Math.max(0, one.get(0)));
    }

    private static LocalDate parseDate(final String raw, final String field, final Map<String, String> problems) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (final DateTimeParseException e) {
            problems.put(field, "Use yyyy-MM-dd");
            return null;
        }
    }

    private static long number(final Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    private static BigDecimal rate(final long part, final long whole) {
        if (whole <= 0) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(part).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(whole), 4, RoundingMode.HALF_UP);
    }
}
