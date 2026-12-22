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
package org.apache.fineract.portfolio.loanaccount.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.database.DatabaseSpecificSQLGenerator;
import org.apache.fineract.organisation.monetary.data.CurrencyData;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepositoryWrapper;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionEnumData;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.DefaultScheduledDateGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.ScheduledDateGenerator;
import org.apache.fineract.portfolio.loanproduct.service.LoanEnumerations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Late-fee repair in two steps: (1) quietly remove daily/flat late fees that should not have gone to prod;
 * (2) gap-fill missing original Overdue Fees using the Sep-2026 / {@code inkomoko-prod-bkp21092026} rules from
 * {@code applyChargeToOverdueLoanInstallment} (per incomplete installment, fee frequency/interval, maturity cap,
 * max_occurrence), using the original installment principal base (not today's reduced outstanding). Then reprocess
 * repayments so Paid reallocates onto the cleaned charge set (same as a new payment would), and sync
 * charged/paid/outstanding. Independent of {@link LoanDailyLateFeeService}.
 * <p>
 * Safe to run again on the same loan (CGLT-852): the whole rectify of one loan is one transaction, so a failure changes
 * nothing; 2% charges already posted (by rectify or by the overdue job) are kept with their late-fee records, and only
 * charges that are still missing are added. Before this a second run deactivated the earlier gap-fill charges and then
 * failed on their external ids, leaving the loan with neither.
 */
@Service
@RequiredArgsConstructor
public class LoanLateFeeRectifyService {

    private static final int CHARGE_CALC_PERCENT_OF_AMOUNT = ChargeCalculationType.PERCENT_OF_AMOUNT.getValue();
    private static final int OVERDUE_INSTALLMENT = ChargeTimeType.OVERDUE_INSTALLMENT.getValue();
    private static final int SPECIFIED_DUE_DATE = ChargeTimeType.SPECIFIED_DUE_DATE.getValue();
    /** Prefix for {@code m_loan_charge.external_id} on gap-filled monthlies (unique per loan+date). */
    static final String GAP_FILL_EXTERNAL_ID_PREFIX = "CGLT-852-GAPFILL:";

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final DatabaseSpecificSQLGenerator sqlGenerator;
    private final ConfigurationDomainService configurationDomainService;
    private final JournalEntryWritePlatformService journalEntryWritePlatformService;
    private final LoanAssembler loanAssembler;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanTransactionRepository loanTransactionRepository;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final LoanArrearsAgingService loanArrearsAgingService;
    private final ApplicationCurrencyRepositoryWrapper applicationCurrencyRepository;

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * Rectifies one loan in a single new transaction: every step below joins it, so the loan is either fully rectified or
     * left exactly as it was.
     */
    public CommandProcessingResult rectifyLateFeesForLoan(final Long loanId) {
        final TransactionTemplate template = new TransactionTemplate(this.transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> rectifyInTransaction(loanId));
    }

    private CommandProcessingResult rectifyInTransaction(final Long loanId) {
        final LocalDate effectiveDate = DateUtils.getBusinessLocalDate();
        final RectifyContext ctx = loadContext(loanId, effectiveDate);

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("loanId", loanId);

        int removedDaily = 0;
        final Set<Long> removedChargeIds = new HashSet<>();
        for (final Long loanChargeId : ctx.dailyChargeIds) {
            if (removeDailyChargeQuietly(ctx, loanChargeId)) {
                removedDaily++;
                removedChargeIds.add(loanChargeId);
            }
        }
        final int accrualsReversed = reverseAccruedPenaltiesOfRemovedCharges(loanId, removedChargeIds);

        inRectifyTransaction().execute(status -> {
            // Only the records of charges that are no longer active. Records of the 2% charges that stay (earlier
            // gap-fill) remain active, so a second run does not orphan them.
            this.jdbcTemplate.update("update m_loan_daily_late_fee set is_active = 0 where loan_id = ? and is_active = 1"
                    + " and (loan_charge_id is null or loan_charge_id not in"
                    + " (select lc.id from m_loan_charge lc where lc.loan_id = ? and lc.is_active = 1))", loanId, loanId);
            // Drop paid flags on removed dailies; repayment reprocess reallocates cash onto remaining charges.
            clearPaidOnInactivePenaltyCharges(loanId);
            syncPenaltiesFromActiveCharges(loanId);
            return null;
        });

        final int posted = postMissingMonthlyPenalties(ctx);
        final Map<String, Object> refresh = refreshSummaryAndArrears(loanId);

        @SuppressWarnings("unchecked")
        final Map<String, BigDecimal> penaltyTotals = (Map<String, BigDecimal>) refresh.get("penaltyTotals");
        changes.put("removedDailyCharges", removedDaily);
        changes.put("accrualsReversed", accrualsReversed);
        changes.put("postedMonthlyCharges", posted);
        changes.put("repaymentsReprocessed", refresh.get("repaymentsReprocessed"));
        changes.put("penaltyCharged", penaltyTotals.get("charged"));
        changes.put("penaltyPaid", penaltyTotals.get("paid"));
        changes.put("penaltyOutstanding", penaltyTotals.get("outstanding"));
        changes.put("chargeDefinitionId", ctx.chargeDefinitionId);
        changes.put("chargeName", ctx.chargeName);
        changes.put("penaltyPercentFromCharge", ctx.monthlyRate);
        changes.put("feeIntervalMonths", ctx.monthInterval);
        changes.put("penaltyGraceDays", ctx.gracePeriod);
        changes.put("loanStatusId", refresh.get("loanStatusId"));
        changes.put("arrearsRefreshed", true);
        changes.put("recomputed", true);
        return new CommandProcessingResultBuilder().withLoanId(loanId).with(changes).build();
    }

    private RectifyContext loadContext(final Long loanId, final LocalDate effectiveDate) {
        return inRectifyTransaction().execute(status -> {
            final List<Map<String, Object>> loanRows = this.jdbcTemplate.queryForList(
                    "select l.id, l.loan_status_id, coalesce(l.office_id, c.office_id) as office_id, l.product_id,"
                            + " l.currency_code, l.currency_digits, l.currency_multiplesof,"
                            + " coalesce(l.interest_charged_derived, 0) as total_interest_charged,"
                            + " coalesce(l.principal_disbursed_derived, 0) as principal_disbursed,"
                            + " l.expected_maturedon_date,"
                            + " lp.accounting_type, l.fund_id,"
                            + " c.status_enum as client_status, g.status_enum as group_status"
                            + " from m_loan l"
                            + " left join m_client c on c.id = l.client_id"
                            + " left join m_group g on g.id = l.group_id"
                            + " join m_product_loan lp on lp.id = l.product_id"
                            + " where l.id = ?",
                    loanId);
            if (loanRows.isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.not.found",
                        "Loan not found for late-fee rectify.", loanId);
            }
            final Map<String, Object> loan = loanRows.get(0);
            if (loan.get("client_status") != null && ((Number) loan.get("client_status")).intValue() != 300) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.client.not.active",
                        "Client is not active.", loanId);
            }
            if (loan.get("group_status") != null && ((Number) loan.get("group_status")).intValue() != 300) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.group.not.active",
                        "Group is not active.", loanId);
            }
            if (((Number) loan.get("loan_status_id")).intValue() != LoanStatus.ACTIVE.getValue()) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.not.active",
                        "Late fees can only be rectified on an active loan.", loanId);
            }

            // Percentage, frequency and interval always come from the product overdue charge (e.g. Late Fee RW) —
            // never hard-coded. Gap-fill only runs when this definition exists and the loan is past penalty grace.
            final List<Map<String, Object>> chargeDefs = this.jdbcTemplate.queryForList(
                    "select c.id, c.name, c.amount, c.fee_interval, c.fee_frequency, c.charge_calculation_enum,"
                            + " c.max_occurrence"
                            + " from m_product_loan_charge plc"
                            + " join m_charge c on c.id = plc.charge_id"
                            + " where plc.product_loan_id = ? and c.is_active = 1 and c.is_penalty = 1"
                            + " and c.charge_time_enum = ? and c.charge_calculation_enum = ?",
                    loan.get("product_id"), OVERDUE_INSTALLMENT, ChargeCalculationType.PERCENT_OF_AMOUNT.getValue());
            if (chargeDefs.isEmpty()) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.no.charge.definition",
                        "The loan product has no active overdue penalty configured as a percentage of principal.", loanId);
            }
            if (chargeDefs.size() > 1) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.multiple.charge.definitions",
                        "The loan product has more than one overdue percentage penalty; rectify cannot choose one.", loanId);
            }
            final Map<String, Object> chargeDef = chargeDefs.get(0);
            final Long chargeDefinitionId = ((Number) chargeDef.get("id")).longValue();
            final BigDecimal monthlyRate = toBigDecimal(chargeDef.get("amount"));
            if (monthlyRate == null || monthlyRate.compareTo(BigDecimal.ZERO) <= 0) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.late.fee.rectify.invalid.charge.amount",
                        "The overdue penalty charge has no usable percentage amount configured.", loanId);
            }
            final int monthInterval = monthlyPostingInterval(chargeDef);
            final Integer feeFrequency = chargeDef.get("fee_frequency") == null ? null
                    : ((Number) chargeDef.get("fee_frequency")).intValue();
            final Integer feeInterval = chargeDef.get("fee_interval") == null ? null
                    : ((Number) chargeDef.get("fee_interval")).intValue();
            final Integer maxOccurrence = chargeDef.get("max_occurrence") == null ? null
                    : ((Number) chargeDef.get("max_occurrence")).intValue();

            final long gracePeriod = this.configurationDomainService.retrievePenaltyWaitPeriod();
            final LocalDate expectedMaturity = toLocalDate(loan.get("expected_maturedon_date"));
            final LocalDate earliestDue = this.jdbcTemplate.query(
                    "select min(rs.duedate) as earliest_due from m_loan_repayment_schedule rs"
                            + " where rs.loan_id = ? and rs.recalculated_interest_component = 0"
                            + " and coalesce(rs.principal_amount, 0) > 0",
                    rs -> rs.next() ? JdbcSupport.getLocalDate(rs, "earliest_due") : null, loanId);
            final LocalDate firstPenaltyDate = firstPenaltyDateAfterGrace(earliestDue, gracePeriod);

            // Remove every flat late-fee row (daily and the flat “monthly” posts from the daily late-fee job).
            // Keep percentage-of-amount rows — those are the original monthly overdue penalties.
            final List<Map<String, Object>> activeCharges = this.jdbcTemplate.queryForList(
                    "select lc.id, lc.charge_calculation_enum, lc.due_for_collection_as_of_date as due_date"
                            + " from m_loan_charge lc where lc.loan_id = ? and lc.charge_id = ?"
                            + " and lc.is_active = 1 and lc.waived = 0 order by lc.due_for_collection_as_of_date, lc.id",
                    loanId, chargeDefinitionId);

            final List<Long> dailyChargeIds = new ArrayList<>();
            for (final Map<String, Object> charge : activeCharges) {
                final int calc = ((Number) charge.get("charge_calculation_enum")).intValue();
                if (!ChargeCalculationType.fromInt(calc).isPercentageOfAmount()) {
                    dailyChargeIds.add(((Number) charge.get("id")).longValue());
                }
            }

            final String chargeName = chargeDef.get("name") == null ? null : String.valueOf(chargeDef.get("name"));
            return new RectifyContext(loanId, effectiveDate, loan, chargeDefinitionId, chargeName, monthlyRate, monthInterval,
                    feeFrequency, feeInterval, maxOccurrence, gracePeriod, expectedMaturity,
                    firstPenaltyDate, dailyChargeIds);
        });
    }

    /**
     * Deactivate a daily late-fee charge without inserting WAIVE_CHARGES (avoids Accrual+Waive pairs per day). Linked
     * accrual transactions are soft-reversed. Paid amounts on inactive rows are cleared before repayment reprocess
     * reallocates cash onto the remaining active charges.
     */
    private boolean removeDailyChargeQuietly(final RectifyContext ctx, final Long loanChargeId) {
        return Boolean.TRUE.equals(inRectifyTransaction().execute(status -> {
            final List<Map<String, Object>> rows = this.jdbcTemplate.queryForList(
                    "select lc.id, lc.is_active, lc.waived"
                            + " from m_loan_charge lc where lc.id = ? and lc.loan_id = ?",
                    loanChargeId, ctx.loanId);
            if (rows.isEmpty()) {
                return false;
            }
            final Map<String, Object> row = rows.get(0);
            if (!flag(row.get("is_active")) || flag(row.get("waived"))) {
                return false;
            }

            this.jdbcTemplate.update(
                    "update m_loan_charge set is_active = 0, amount_outstanding_derived = 0 where id = ?", loanChargeId);
            deleteChargeChildren(loanChargeId);
            // Accruals of this charge are reversed afterwards through the loan, with GL (reverseAccruedPenaltiesOfRemovedCharges).
            return true;
        }));
    }

    /**
     * CGLT-852 / GL reversal review: reverse only the removed charges' share of each accrual, through the loan so the
     * GL follows. An accrual that also carried interest, fees or other penalties is reversed and re-posted on the same
     * date without the removed penalty. The installment's penalty accrual drops by the removed amount. Before this,
     * accruals were flagged reversed by SQL with no GL entry and the interest bundled with them was dropped too.
     *
     * @return the number of accruals reversed
     */
    private int reverseAccruedPenaltiesOfRemovedCharges(final Long loanId, final Set<Long> removedChargeIds) {
        if (removedChargeIds.isEmpty()) {
            return 0;
        }
        return inRectifyTransaction().execute(status -> {
            refreshPersistenceContext();
            final Loan loan = this.loanAssembler.assembleFrom(loanId);
            final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
            final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());
            final int reversed = reverseAccruedPenalties(loan, removedChargeIds);
            if (reversed > 0) {
                this.loanRepositoryWrapper.saveAndFlush(loan);
                postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);
            }
            return reversed;
        });
    }

    /** The domain part of {@link #reverseAccruedPenaltiesOfRemovedCharges}, kept separate so it can be unit-tested. */
    static int reverseAccruedPenalties(final Loan loan, final Set<Long> removedChargeIds) {
        final MonetaryCurrency currency = loan.getCurrency();
        final List<LoanTransaction> replacements = new ArrayList<>();
        int reversed = 0;
        for (final LoanTransaction accrual : new ArrayList<>(loan.getLoanTransactions())) {
            if (!accrual.isAccrual()) {
                continue;
            }
            BigDecimal removedPenalty = BigDecimal.ZERO;
            final List<LoanChargePaidBy> kept = new ArrayList<>();
            final Map<Integer, BigDecimal> removedByInstallment = new TreeMap<>();
            for (final LoanChargePaidBy paidBy : accrual.getLoanChargesPaid()) {
                if (paidBy.getLoanCharge() != null && removedChargeIds.contains(paidBy.getLoanCharge().getId())) {
                    removedPenalty = removedPenalty.add(paidBy.getAmount());
                    if (paidBy.getInstallmentNumber() != null) {
                        removedByInstallment.merge(paidBy.getInstallmentNumber(), paidBy.getAmount(), BigDecimal::add);
                    }
                } else {
                    kept.add(paidBy);
                }
            }
            if (removedPenalty.signum() <= 0) {
                continue;
            }
            accrual.reverse();
            reversed++;

            final BigDecimal interest = accrual.getInterestPortion(currency).getAmount();
            final BigDecimal fees = accrual.getFeeChargesPortion(currency).getAmount();
            final BigDecimal penalties = accrual.getPenaltyChargesPortion(currency).getAmount().subtract(removedPenalty).max(BigDecimal.ZERO);
            final BigDecimal remaining = interest.add(fees).add(penalties);
            if (remaining.signum() > 0) {
                final LoanTransaction replacement = LoanTransaction.accrueTransaction(loan, accrual.getOffice(),
                        accrual.getTransactionDate(), remaining, nullIfZero(interest), nullIfZero(fees), nullIfZero(penalties));
                for (final LoanChargePaidBy paidBy : kept) {
                    replacement.getLoanChargesPaid().add(
                            new LoanChargePaidBy(replacement, paidBy.getLoanCharge(), paidBy.getAmount(), paidBy.getInstallmentNumber()));
                }
                replacements.add(replacement);
            }
            for (final Map.Entry<Integer, BigDecimal> removed : removedByInstallment.entrySet()) {
                final LoanRepaymentScheduleInstallment installment = loan.fetchRepaymentScheduleInstallment(removed.getKey());
                if (installment != null) {
                    final Money penaltyAccrued = installment.getPenaltyAccrued(currency).minus(Money.of(currency, removed.getValue()));
                    installment.updateAccrualPortion(installment.getInterestAccrued(currency), installment.getFeeAccrued(currency),
                            penaltyAccrued.isLessThanZero() ? Money.zero(currency) : penaltyAccrued);
                }
            }
        }
        for (final LoanTransaction replacement : replacements) {
            loan.addLoanTransaction(replacement);
        }
        return reversed;
    }

    private static LocalDate latestActivePenaltyDate(final Loan loan) {
        LocalDate latest = null;
        for (final LoanCharge charge : loan.charges()) {
            if (charge.isActive() && charge.isPenaltyCharge() && !charge.isWaived() && charge.getDueLocalDate() != null
                    && (latest == null || charge.getDueLocalDate().isAfter(latest))) {
                latest = charge.getDueLocalDate();
            }
        }
        return latest;
    }

    private static BigDecimal nullIfZero(final BigDecimal value) {
        return value == null || value.signum() == 0 ? null : value;
    }

    private void postJournalEntries(final Loan loan, final List<Long> existingTransactionIds,
            final List<Long> existingReversedTransactionIds) {
        final ApplicationCurrency applicationCurrency = this.applicationCurrencyRepository.findOneWithNotFoundDetection(loan.getCurrency());
        final Map<String, Object> accountingBridgeData = loan.deriveAccountingBridgeData(applicationCurrency.toData(),
                existingTransactionIds, existingReversedTransactionIds, false);
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(accountingBridgeData);
    }

    private void deleteChargeChildren(final Long loanChargeId) {
        this.jdbcTemplate.update("delete from m_loan_overdue_installment_charge where loan_charge_id = ?", loanChargeId);
        this.jdbcTemplate.update("delete from m_loan_installment_charge where loan_charge_id = ?", loanChargeId);
    }

    /**
     * The schedule row a charge dated {@code chargeDate} belongs to, the way the loan engine places it
     * ({@code LoanRepaymentScheduleProcessingWrapper}): the row whose period, after the previous row's due date (the
     * disbursement date for the first) up to and including its own due date, contains the date. Rows added for penalties
     * after the last due date count too. Rectify used to take the row due on or before the date, so after rectify the
     * schedule disagreed with the next replay, and an installment could show as completed with its penalty unpaid.
     */
    private Long findScheduleId(final Long loanId, final LocalDate chargeDate) {
        if (chargeDate == null) {
            return null;
        }
        final LocalDate disbursedOn = this.jdbcTemplate.query(
                "select coalesce(disbursedon_date, expected_disbursedon_date) as disbursed from m_loan where id = ?",
                rs -> rs.next() ? JdbcSupport.getLocalDate(rs, "disbursed") : null, loanId);
        final List<ScheduleRow> rows = this.jdbcTemplate.query(
                "select id, duedate from m_loan_repayment_schedule where loan_id = ? order by installment",
                (rs, rowNum) -> new ScheduleRow(rs.getLong("id"), JdbcSupport.getLocalDate(rs, "duedate")), loanId);
        return scheduleRowForChargeDate(rows, disbursedOn, chargeDate);
    }

    record ScheduleRow(Long id, LocalDate dueDate) {}

    /**
     * Pure part of {@link #findScheduleId}. A date after the last due date falls on the last row, as before; the replay
     * adds a row for it first (see {@link LoanDailyLateFeeService#addInstallmentIfPenaltyAppliedAfterLastDueDate}).
     */
    static Long scheduleRowForChargeDate(final List<ScheduleRow> rowsInInstallmentOrder, final LocalDate disbursedOn,
            final LocalDate chargeDate) {
        if (rowsInInstallmentOrder.isEmpty()) {
            return null;
        }
        LocalDate periodStart = disbursedOn;
        for (final ScheduleRow row : rowsInInstallmentOrder) {
            if ((periodStart == null || chargeDate.isAfter(periodStart)) && !chargeDate.isAfter(row.dueDate())) {
                return row.id();
            }
            periodStart = row.dueDate();
        }
        return chargeDate.isAfter(periodStart) ? rowsInInstallmentOrder.get(rowsInInstallmentOrder.size() - 1).id()
                : rowsInInstallmentOrder.get(0).id();
    }

    /**
     * Single source of truth: active penalty charges. Normalize each charge so
     * {@code amount = paid + waived + writtenOff + outstanding}, zero all schedule penalty columns (including
     * recalculated-interest rows), push charge figures onto real installments, then set loan summary penalty Original /
     * Paid / Outstanding from the same charge sums so Charges, Schedule and Summary tally.
     */
    private Map<String, BigDecimal> syncPenaltiesFromActiveCharges(final Long loanId) {
        normalizeActivePenaltyCharges(loanId);
        rebuildSchedulePenaltiesFromActiveCharges(loanId);
        return writeLoanPenaltySummaryFromActiveCharges(loanId);
    }

    private void normalizeActivePenaltyCharges(final Long loanId) {
        this.jdbcTemplate.update(
                "update m_loan_charge set"
                        + " amount_paid_derived = least(coalesce(amount_paid_derived, 0), coalesce(amount, 0)),"
                        + " amount_waived_derived = least(coalesce(amount_waived_derived, 0),"
                        + "   greatest(0, coalesce(amount, 0) - coalesce(amount_paid_derived, 0))),"
                        + " amount_writtenoff_derived = least(coalesce(amount_writtenoff_derived, 0),"
                        + "   greatest(0, coalesce(amount, 0) - coalesce(amount_paid_derived, 0) - coalesce(amount_waived_derived, 0))),"
                        + " amount_outstanding_derived = greatest(0, coalesce(amount, 0) - coalesce(amount_paid_derived, 0)"
                        + "   - coalesce(amount_waived_derived, 0) - coalesce(amount_writtenoff_derived, 0)),"
                        + " is_paid_derived = case"
                        + "   when coalesce(amount, 0) > 0 and coalesce(amount_outstanding_derived, 0) = 0"
                        + "        and coalesce(amount_paid_derived, 0) > 0 then 1 else 0 end"
                        + " where loan_id = ? and is_penalty = 1 and is_active = 1 and waived = 0",
                loanId);
        // Second pass: recompute outstanding after paid/waived/writtenoff caps (MySQL evaluates SET left-to-right).
        this.jdbcTemplate.update(
                "update m_loan_charge set"
                        + " amount_outstanding_derived = greatest(0, coalesce(amount, 0) - coalesce(amount_paid_derived, 0)"
                        + "   - coalesce(amount_waived_derived, 0) - coalesce(amount_writtenoff_derived, 0)),"
                        + " is_paid_derived = case"
                        + "   when coalesce(amount, 0) > 0"
                        + "        and greatest(0, coalesce(amount, 0) - coalesce(amount_paid_derived, 0)"
                        + "          - coalesce(amount_waived_derived, 0) - coalesce(amount_writtenoff_derived, 0)) = 0"
                        + "        and coalesce(amount_paid_derived, 0) > 0 then 1 else 0 end"
                        + " where loan_id = ? and is_penalty = 1 and is_active = 1 and waived = 0",
                loanId);
    }

    private void rebuildSchedulePenaltiesFromActiveCharges(final Long loanId) {
        // Clear every schedule row — including recalculated-interest / post-maturity penalty-only installments.
        // Leaving those uncleared made Schedule Penalties (e.g. +30,000.06) exceed Summary Original from charges.
        this.jdbcTemplate.update(
                "update m_loan_repayment_schedule set penalty_charges_amount = 0,"
                        + " penalty_charges_completed_derived = 0, penalty_charges_waived_derived = 0,"
                        + " penalty_charges_writtenoff_derived = 0"
                        + " where loan_id = ?",
                loanId);

        for (final Map<String, Object> charge : loadActivePenaltyCharges(loanId)) {
            Long scheduleId = findScheduleId(loanId, toLocalDate(charge.get("due_date")));
            if (scheduleId == null) {
                scheduleId = findLastScheduleId(loanId);
            }
            if (scheduleId == null) {
                continue;
            }
            final PenaltyFigures figures = penaltyFigures(charge);
            final BigDecimal amount = figures.amount();
            final BigDecimal paid = figures.paid();
            final BigDecimal waived = figures.waived();
            final BigDecimal writtenOff = figures.writtenOff();
            this.jdbcTemplate.update(
                    "update m_loan_repayment_schedule set"
                            + " penalty_charges_amount = coalesce(penalty_charges_amount, 0) + ?,"
                            + " penalty_charges_completed_derived = coalesce(penalty_charges_completed_derived, 0) + ?,"
                            + " penalty_charges_waived_derived = coalesce(penalty_charges_waived_derived, 0) + ?,"
                            + " penalty_charges_writtenoff_derived = coalesce(penalty_charges_writtenoff_derived, 0) + ?"
                            + " where id = ?",
                    amount, paid, waived, writtenOff, scheduleId);
        }
    }

    private Long findLastScheduleId(final Long loanId) {
        final List<Long> ids = this.jdbcTemplate.queryForList(
                "select id from m_loan_repayment_schedule where loan_id = ? and recalculated_interest_component = 0"
                        + " order by duedate desc, installment desc limit 1",
                Long.class, loanId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /**
     * Active penalty charges, fully waived ones included: a waived fee was still charged, so it stays in the loan's
     * Original and Waived totals (CGLT-852). Leaving waived fees out dropped them from the Summary and Schedule.
     */
    private List<Map<String, Object>> loadActivePenaltyCharges(final Long loanId) {
        return this.jdbcTemplate.queryForList(
                "select coalesce(lc.amount, 0) as amount,"
                        + " coalesce(lc.amount_paid_derived, 0) as amount_paid,"
                        + " coalesce(lc.amount_waived_derived, 0) as amount_waived,"
                        + " coalesce(lc.amount_writtenoff_derived, 0) as amount_writtenoff,"
                        + " coalesce(lc.amount_outstanding_derived, 0) as amount_outstanding,"
                        + " lc.waived as waived_flag,"
                        + " lc.due_for_collection_as_of_date as due_date"
                        + " from m_loan_charge lc"
                        + " where lc.loan_id = ? and lc.is_penalty = 1 and lc.is_active = 1",
                loanId);
    }

    record PenaltyFigures(BigDecimal amount, BigDecimal paid, BigDecimal waived, BigDecimal writtenOff, BigDecimal outstanding) {
    }

    private static PenaltyFigures penaltyFigures(final Map<String, Object> charge) {
        return penaltyFigures(nullToZero(toBigDecimal(charge.get("amount"))), nullToZero(toBigDecimal(charge.get("amount_paid"))),
                nullToZero(toBigDecimal(charge.get("amount_waived"))), nullToZero(toBigDecimal(charge.get("amount_writtenoff"))),
                nullToZero(toBigDecimal(charge.get("amount_outstanding"))), flag(charge.get("waived_flag")));
    }

    /**
     * Figures one penalty charge contributes to the Schedule and Summary. A fee flagged waived owes nothing: whatever
     * was not paid or written off counts as waived, so the fee always balances (amount = paid + waived + written off)
     * even where the stored waived figure is short or over. Other fees use their normalized stored figures.
     */
    static PenaltyFigures penaltyFigures(final BigDecimal amount, final BigDecimal paid, final BigDecimal storedWaived,
            final BigDecimal writtenOff, final BigDecimal outstanding, final boolean waivedFlag) {
        if (!waivedFlag) {
            return new PenaltyFigures(amount, paid, storedWaived, writtenOff, outstanding);
        }
        final BigDecimal waived = amount.subtract(paid).subtract(writtenOff).max(BigDecimal.ZERO);
        return new PenaltyFigures(amount, paid, waived, writtenOff, BigDecimal.ZERO);
    }

    /**
     * Write loan summary penalty columns from active charges (not only schedule), so Summary always matches Charges.
     */
    private Map<String, BigDecimal> writeLoanPenaltySummaryFromActiveCharges(final Long loanId) {
        BigDecimal charged = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal waived = BigDecimal.ZERO;
        BigDecimal writtenOff = BigDecimal.ZERO;
        BigDecimal outstanding = BigDecimal.ZERO;
        for (final Map<String, Object> charge : loadActivePenaltyCharges(loanId)) {
            final PenaltyFigures figures = penaltyFigures(charge);
            charged = charged.add(figures.amount());
            paid = paid.add(figures.paid());
            waived = waived.add(figures.waived());
            writtenOff = writtenOff.add(figures.writtenOff());
            outstanding = outstanding.add(figures.outstanding());
        }

        this.jdbcTemplate.update(
                "update m_loan set"
                        + " penalty_charges_charged_derived = ?,"
                        + " penalty_charges_repaid_derived = ?,"
                        + " penalty_charges_waived_derived = ?,"
                        + " penalty_charges_writtenoff_derived = ?,"
                        + " penalty_charges_outstanding_derived = ?,"
                        + " total_waived_derived = coalesce(interest_waived_derived, 0) + coalesce(fee_charges_waived_derived, 0) + ?,"
                        + " total_expected_repayment_derived = coalesce(principal_disbursed_derived, 0)"
                        + "   + coalesce(interest_charged_derived, 0) + coalesce(fee_charges_charged_derived, 0) + ?,"
                        + " total_expected_costofloan_derived = coalesce(interest_charged_derived, 0)"
                        + "   + coalesce(fee_charges_charged_derived, 0) + ?,"
                        + " total_repayment_derived = coalesce(principal_repaid_derived, 0) + coalesce(interest_repaid_derived, 0)"
                        + "   + coalesce(fee_charges_repaid_derived, 0) + ?,"
                        + " total_outstanding_derived = coalesce(principal_outstanding_derived, 0)"
                        + "   + coalesce(interest_outstanding_derived, 0) + coalesce(fee_charges_outstanding_derived, 0) + ?"
                        + " where id = ?",
                charged, paid, waived, writtenOff, outstanding, waived, charged, charged, paid, outstanding, loanId);

        final Map<String, BigDecimal> totals = new LinkedHashMap<>();
        totals.put("charged", charged);
        totals.put("paid", paid);
        totals.put("waived", waived);
        totals.put("writtenOff", writtenOff);
        totals.put("outstanding", outstanding);
        return totals;
    }

    /**
     * Clear paid flags on inactive penalty rows so repayment reprocess can reallocate that cash onto active charges
     * (idempotent on re-run).
     */
    private void clearPaidOnInactivePenaltyCharges(final Long loanId) {
        this.jdbcTemplate.update(
                "update m_loan_charge set amount_paid_derived = 0, is_paid_derived = 0"
                        + " where loan_id = ? and is_penalty = 1 and is_active = 0"
                        + " and coalesce(amount_paid_derived, 0) > 0",
                loanId);
    }

    private void refreshLoanPrincipalSummary(final Long loanId) {
        this.jdbcTemplate.update("update m_loan l set "
                + "l.principal_repaid_derived = (select coalesce(sum(rs.principal_completed_derived), 0)"
                + " from m_loan_repayment_schedule rs where rs.loan_id = l.id), "
                + "l.principal_outstanding_derived = greatest(0, coalesce(l.principal_disbursed_derived, 0)"
                + " - (select coalesce(sum(rs.principal_completed_derived), 0) from m_loan_repayment_schedule rs"
                + " where rs.loan_id = l.id)"
                + " - coalesce(l.principal_writtenoff_derived, 0))"
                + " where l.id = ?", loanId);
        this.jdbcTemplate.update("update m_loan l set "
                + "l.total_repayment_derived ="
                + " coalesce(l.principal_repaid_derived, 0) + coalesce(l.interest_repaid_derived, 0)"
                + " + coalesce(l.fee_charges_repaid_derived, 0) + coalesce(l.penalty_charges_repaid_derived, 0),"
                + "l.total_outstanding_derived ="
                + " coalesce(l.principal_outstanding_derived, 0) + coalesce(l.interest_outstanding_derived, 0)"
                + " + coalesce(l.fee_charges_outstanding_derived, 0) + coalesce(l.penalty_charges_outstanding_derived, 0)"
                + " where l.id = ?", loanId);
    }

    /**
     * Sync schedule from active charges, reprocess repayments so Paid reallocates onto the cleaned charge set (cash
     * received is not reversed — only component split is recalculated), sync again so Charges/Schedule/Summary tally,
     * then refresh arrears.
     */
    private Map<String, Object> refreshSummaryAndArrears(final Long loanId) {
        return inRectifyTransaction().execute(status -> {
            syncPenaltiesFromActiveCharges(loanId);

            refreshPersistenceContext();
            final Loan loan = this.loanAssembler.assembleFrom(loanId);
            // CGLT-852 / GL reversal review: snapshot first, so the repayments the replay reverses and their replacements
            // reach the GL. Before this, neither did.
            final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
            final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());
            // As the penalty job does: a penalty dated after the last due date gets a row of its own before the replay,
            // or the replay leaves it off the schedule.
            LoanDailyLateFeeService.addInstallmentIfPenaltyAppliedAfterLastDueDate(loan, latestActivePenaltyDate(loan));
            final ChangedTransactionDetail changedTransactionDetail = loan.reprocessTransactions();
            if (changedTransactionDetail != null) {
                for (final Map.Entry<Long, LoanTransaction> mapEntry : changedTransactionDetail.getNewTransactionMappings()
                        .entrySet()) {
                    this.loanTransactionRepository.save(mapEntry.getValue());
                    loan.addLoanTransaction(mapEntry.getValue());
                    this.accountTransfersWritePlatformService.updateLoanTransaction(mapEntry.getKey(), mapEntry.getValue());
                }
            }
            this.loanRepositoryWrapper.saveAndFlush(loan);
            postJournalEntries(loan, existingTransactionIds, existingReversedTransactionIds);

            final Map<String, BigDecimal> totals = syncPenaltiesFromActiveCharges(loanId);
            refreshLoanPrincipalSummary(loanId);

            refreshPersistenceContext();
            final Loan refreshed = this.loanAssembler.assembleFrom(loanId);
            // The replay can settle the loan: cash parked as overpayment now pays a fee it could not reach before. A
            // repayment would then mark the loan overpaid or closed, so rectify does too.
            if (refreshed.updateStatusIfSettled()) {
                this.loanRepositoryWrapper.saveAndFlush(refreshed);
            }
            if (refreshed.isOpen() && refreshed.repaymentScheduleDetail().isInterestRecalculationEnabled()
                    && refreshed.loanProduct().isArrearsBasedOnOriginalSchedule()) {
                this.loanArrearsAgingService.updateLoanArrearsAgeingDetailsWithOriginalSchedule(refreshed);
            } else {
                this.loanArrearsAgingService.updateLoanArrearsAgeingDetails(refreshed);
            }

            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("repaymentsReprocessed", true);
            result.put("penaltyTotals", totals);
            result.put("loanStatusId", refreshed.getLoanStatus());
            return result;
        });
    }

    /**
     * Gap-fill missing Overdue Fees using {@code inkomoko-prod-bkp21092026}
     * {@code applyChargeToOverdueLoanInstallment}: incomplete installments past penalty wait, fee frequency/interval,
     * one occurrence before maturity and recurring through the business date on/after maturity while unpaid, optional
     * max_occurrence. Amount uses the original principal base (existing Overdue Fees {@code calculation_on_amount} or
     * scheduled installment principal) so historical fills match 1,666.67-style originals — not today's reduced
     * outstanding. Clears prior incorrect specified-due-date / gap-fill rows first.
     */
    private int postMissingMonthlyPenalties(final RectifyContext ctx) {
        if (ctx.firstPenaltyDate == null || ctx.effectiveDate.isBefore(ctx.firstPenaltyDate)) {
            return 0;
        }
        final List<Long> deactivated = inRectifyTransaction().execute(status -> deactivateIncorrectPriorGapFillCharges(ctx));
        reverseAccruedPenaltiesOfRemovedCharges(ctx.loanId, new HashSet<>(deactivated));
        return inRectifyTransaction().execute(status -> {
            int posted = 0;
            final int scale = ((Number) ctx.loanRow.get("currency_digits")).intValue();
            final BigDecimal cap = (BigDecimal) ctx.loanRow.get("principal_disbursed");
            BigDecimal cumulative = this.jdbcTemplate.queryForObject(
                    "select coalesce(sum(lc.amount), 0) from m_loan_charge lc"
                            + " where lc.loan_id = ? and lc.is_active = 1 and lc.is_penalty = 1",
                    BigDecimal.class, ctx.loanId);
            if (cumulative == null) {
                cumulative = BigDecimal.ZERO;
            }

            // Same population as the classic overdue job: incomplete schedule rows past penalty wait.
            final List<Map<String, Object>> installments = this.jdbcTemplate.queryForList(
                    "select rs.id as schedule_id, rs.installment, rs.duedate,"
                            + " coalesce(rs.principal_amount, 0) as principal_amount,"
                            + " greatest(coalesce(rs.principal_amount, 0) - coalesce(rs.principal_completed_derived, 0)"
                            + " - coalesce(rs.principal_writtenoff_derived, 0), 0) as outstanding_principal"
                            + " from m_loan_repayment_schedule rs"
                            + " where rs.loan_id = ? and rs.recalculated_interest_component = 0"
                            + " and rs.completed_derived = 0"
                            + " and coalesce(rs.principal_amount, 0) > 0"
                            + " order by rs.duedate, rs.installment",
                    ctx.loanId);

            final ScheduledDateGenerator scheduledDateGenerator = new DefaultScheduledDateGenerator();
            final long chargeDateOffset = penaltyChargeDateOffset(ctx.gracePeriod,
                    this.configurationDomainService.retrieveGraceOnPenaltyPostingPeriod());

            for (final Map<String, Object> installment : installments) {
                if (cumulative.compareTo(cap) >= 0) {
                    break;
                }
                final Integer periodNumber = ((Number) installment.get("installment")).intValue();
                // applyMaxOccurrenceWhileApplyingOverdueChargesForLoan: only installments with period <= max_occurrence
                if (ctx.maxOccurrence != null && ctx.maxOccurrence > 0 && periodNumber > ctx.maxOccurrence) {
                    continue;
                }
                final LocalDate dueDate = toLocalDate(installment.get("duedate"));
                if (dueDate == null) {
                    continue;
                }
                // businessDate > dueDate + wait  ⇔  dueDate + wait < businessDate
                if (!ctx.effectiveDate.isAfter(dueDate.plusDays(ctx.gracePeriod))) {
                    continue;
                }
                final BigDecimal outstandingPrincipal = nullToZero(toBigDecimal(installment.get("outstanding_principal")));
                if (outstandingPrincipal.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }

                final Long scheduleId = ((Number) installment.get("schedule_id")).longValue();
                final BigDecimal principalAmount = nullToZero(toBigDecimal(installment.get("principal_amount")));
                final BigDecimal principalBase = resolveGapFillPrincipalBase(ctx, scheduleId, principalAmount,
                        outstandingPrincipal);
                final Map<Integer, LocalDate> scheduleDates = buildClassicOverdueScheduleDates(ctx, dueDate,
                        scheduledDateGenerator, chargeDateOffset);
                final Set<Integer> existingFrequencies = new HashSet<>(retrieveExistingOverdueFrequencies(ctx.loanId,
                        ctx.chargeDefinitionId, periodNumber));
                for (final Integer frequency : existingFrequencies) {
                    scheduleDates.remove(frequency);
                }

                for (final Map.Entry<Integer, LocalDate> entry : scheduleDates.entrySet()) {
                    if (cumulative.compareTo(cap) >= 0) {
                        break;
                    }
                    final LocalDate postingDate = entry.getValue();
                    if (postingDate == null || postingDate.isAfter(ctx.effectiveDate)) {
                        continue;
                    }
                    if (hasActiveChargeOnDate(ctx, postingDate)) {
                        continue;
                    }

                    BigDecimal penalty = principalBase.multiply(ctx.monthlyRate, MoneyHelper.getMathContext())
                            .divide(BigDecimal.valueOf(100L), scale, MoneyHelper.getRoundingMode());
                    final BigDecimal remainingCap = cap.subtract(cumulative);
                    if (penalty.compareTo(remainingCap) > 0) {
                        penalty = remainingCap.setScale(scale, MoneyHelper.getRoundingMode());
                    }
                    if (penalty.compareTo(BigDecimal.ZERO) <= 0) {
                        continue;
                    }
                    insertMonthlyPenaltyCharge(ctx, postingDate, penalty, principalBase, scheduleId, entry.getKey());
                    cumulative = cumulative.add(penalty);
                    posted++;
                }
            }
            syncPenaltiesFromActiveCharges(ctx.loanId);
            return posted;
        });
    }

    /**
     * Prefer the principal base already used by original (non-gap-fill) Overdue Fees on this installment; otherwise the
     * scheduled installment principal. Avoids using today's reduced outstanding, which understates historical fills.
     * Each installment is charged on its own principal: the base of another installment's fee is never borrowed.
     */
    private BigDecimal resolveGapFillPrincipalBase(final RectifyContext ctx, final Long scheduleId,
            final BigDecimal principalAmount, final BigDecimal outstandingPrincipal) {
        final List<BigDecimal> existingBases = this.jdbcTemplate.queryForList(
                "select lc.calculation_on_amount from m_loan_charge lc"
                        + " inner join m_loan_overdue_installment_charge oic on oic.loan_charge_id = lc.id"
                        + " where oic.loan_schedule_id = ? and lc.charge_id = ? and lc.is_active = 1 and lc.waived = 0"
                        + " and lc.charge_calculation_enum = ?"
                        + " and (lc.external_id is null or lc.external_id not like ?)"
                        + " and coalesce(lc.calculation_on_amount, 0) > 0"
                        + " order by lc.due_for_collection_as_of_date desc, lc.id desc",
                BigDecimal.class, scheduleId, ctx.chargeDefinitionId, CHARGE_CALC_PERCENT_OF_AMOUNT,
                GAP_FILL_EXTERNAL_ID_PREFIX + "%");
        return gapFillPrincipalBase(existingBases.isEmpty() ? null : existingBases.get(0), principalAmount, outstandingPrincipal);
    }

    /**
     * The base for one installment's gap-fill fee, from that installment's own figures only: the base of its own earlier
     * fee, else its scheduled principal, else its outstanding principal.
     */
    static BigDecimal gapFillPrincipalBase(final BigDecimal ownEarlierFeeBase, final BigDecimal principalAmount,
            final BigDecimal outstandingPrincipal) {
        if (ownEarlierFeeBase != null) {
            return ownEarlierFeeBase;
        }
        if (principalAmount.compareTo(BigDecimal.ZERO) > 0) {
            return principalAmount;
        }
        return outstandingPrincipal;
    }

    /**
     * Exact schedule-date generation from {@code inkomoko-prod-bkp21092026}
     * {@code applyChargeToOverdueLoanInstallment}: before maturity only the first fee interval posts; on/after maturity
     * recurrence continues through the business date while the installment is open.
     */
    /**
     * The first day a late fee can post: the due date and the following {@code gracePeriod} days are free. A due date of
     * the 15th with a grace of 5 is free from the 16th through the 20th, so the fee first posts on the 21st. The date
     * written on the fee is earlier, see {@link #penaltyChargeDateOffset}.
     */
    static LocalDate firstPenaltyDateAfterGrace(final LocalDate dueDate, final long gracePeriod) {
        if (dueDate == null) {
            return null;
        }
        return dueDate.plusDays(gracePeriod + 1);
    }

    /**
     * Days between the day a late fee posts and the date written on it, as production has always dated them:
     * {@code penalty-wait-period + 1 - grace-on-penalty-posting}, at least 1. With both settings at 5 the offset is 1, so
     * a fee that posts on the 21st for an installment due on the 15th is dated the 20th (due date + 5). All 84,525
     * first-month 2% fees on the 18 Dec 2026 snapshot are dated due date + 5.
     */
    static long penaltyChargeDateOffset(final long penaltyWaitPeriod, final long graceOnPenaltyPosting) {
        return Math.max(1L, penaltyWaitPeriod + 1 - graceOnPenaltyPosting);
    }

    private Map<Integer, LocalDate> buildClassicOverdueScheduleDates(final RectifyContext ctx, final LocalDate dueDate,
            final ScheduledDateGenerator scheduledDateGenerator, final long chargeDateOffset) {
        final Map<Integer, LocalDate> scheduleDates = new TreeMap<>();
        LocalDate startDate = firstPenaltyDateAfterGrace(dueDate, ctx.gracePeriod);
        LocalDate endDate = ctx.effectiveDate;
        // Backup: if due before maturity and feeInterval is set, endDate = start + one fee interval (one post only).
        if (ctx.expectedMaturity != null && dueDate.isBefore(ctx.expectedMaturity) && ctx.feeInterval != null
                && ctx.feeFrequency != null) {
            endDate = scheduledDateGenerator.getRepaymentPeriodDate(PeriodFrequencyType.fromInt(ctx.feeFrequency), ctx.feeInterval,
                    startDate);
        }
        int frequencyNumber = 1;
        // The loop decides on the posting day; the fee itself is dated chargeDateOffset days earlier.
        if (ctx.feeFrequency == null) {
            scheduleDates.put(frequencyNumber, startDate.minusDays(chargeDateOffset));
            return scheduleDates;
        }
        final int interval = ctx.feeInterval == null ? 1 : Math.max(ctx.feeInterval, 1);
        while (!startDate.isAfter(endDate) && !startDate.isEqual(endDate)) {
            scheduleDates.put(frequencyNumber++, startDate.minusDays(chargeDateOffset));
            startDate = scheduledDateGenerator.getRepaymentPeriodDate(PeriodFrequencyType.fromInt(ctx.feeFrequency), interval,
                    startDate);
        }
        return scheduleDates;
    }

    private Collection<Integer> retrieveExistingOverdueFrequencies(final Long loanId, final Long chargeDefinitionId,
            final Integer periodNumber) {
        return this.jdbcTemplate.queryForList(
                "select oic.frequency_number from m_loan_overdue_installment_charge oic"
                        + " inner join m_loan_charge lc on lc.id = oic.loan_charge_id"
                        + " inner join m_loan_repayment_schedule rs on rs.id = oic.loan_schedule_id"
                        + " where lc.is_active = 1 and rs.loan_id = ? and rs.installment = ? and lc.charge_id = ?",
                Integer.class, loanId, periodNumber, chargeDefinitionId);
    }

    private boolean hasActiveChargeOnDate(final RectifyContext ctx, final LocalDate postingDate) {
        final Integer existing = this.jdbcTemplate.queryForObject(
                "select count(1) from m_loan_charge lc where lc.loan_id = ? and lc.charge_id = ?"
                        + " and lc.is_active = 1 and lc.waived = 0 and lc.due_for_collection_as_of_date = ?",
                Integer.class, ctx.loanId, ctx.chargeDefinitionId, postingDate);
        return existing != null && existing > 0;
    }

    /**
     * Remove late fees an early version of rectify posted as Specified due date charges. Tagged
     * {@link #GAP_FILL_EXTERNAL_ID_PREFIX} gap-fill charges are kept: they follow the 2% per-installment rule, carry their
     * overdue-installment frequency, and are skipped by the gap-fill below. Removing and re-posting them made a second
     * run fail on their external ids.
     */
    private List<Long> deactivateIncorrectPriorGapFillCharges(final RectifyContext ctx) {
        final List<Long> ids = this.jdbcTemplate.queryForList(
                "select lc.id from m_loan_charge lc where lc.loan_id = ? and lc.charge_id = ?"
                        + " and lc.is_active = 1 and lc.waived = 0 and lc.charge_time_enum = ?",
                Long.class, ctx.loanId, ctx.chargeDefinitionId, SPECIFIED_DUE_DATE);
        for (final Long loanChargeId : ids) {
            this.jdbcTemplate.update(
                    "update m_loan_charge set is_active = 0, amount_outstanding_derived = 0 where id = ?", loanChargeId);
            deleteChargeChildren(loanChargeId);
        }
        // Their accruals are reversed by the caller through the loan, with GL.
        return ids;
    }

    static String gapFillExternalId(final Long loanId, final LocalDate postingDate) {
        return GAP_FILL_EXTERNAL_ID_PREFIX + loanId + ":" + postingDate;
    }

    /**
     * The gap-fill external id, made unique: an earlier charge for the same loan and date that was removed (waived,
     * deactivated) keeps its external id, so the new one gets a {@code :2}, {@code :3}, ... suffix.
     */
    static String uniqueGapFillExternalId(final Long loanId, final LocalDate postingDate, final Predicate<String> alreadyUsed) {
        final String base = gapFillExternalId(loanId, postingDate);
        String candidate = base;
        int suffix = 2;
        while (alreadyUsed.test(candidate)) {
            candidate = base + ":" + suffix++;
        }
        return candidate;
    }

    private boolean externalIdUsed(final String externalId) {
        final Integer used = this.jdbcTemplate.queryForObject("select count(1) from m_loan_charge where external_id = ?", Integer.class,
                externalId);
        return used != null && used > 0;
    }

    private void insertMonthlyPenaltyCharge(final RectifyContext ctx, final LocalDate postingDate, final BigDecimal penaltyAmount,
            final BigDecimal overduePrincipal, final Long scheduleId, final Integer frequencyNumber) {
        final Long officeId = ((Number) ctx.loanRow.get("office_id")).longValue();
        final String externalId = uniqueGapFillExternalId(ctx.loanId, postingDate, this::externalIdUsed);
        this.jdbcTemplate.update(
                "insert into m_loan_charge (loan_id, charge_id, is_penalty, charge_time_enum, charge_calculation_enum,"
                        + " charge_payment_mode_enum, calculation_percentage, calculation_on_amount, charge_amount_or_percentage,"
                        + " amount, amount_outstanding_derived, is_paid_derived, waived, is_active,"
                        + " due_for_collection_as_of_date, external_id)"
                        + " values (?, ?, 1, ?, ?, 0, ?, ?, ?, ?, ?, 0, 0, 1, ?, ?)",
                ctx.loanId, ctx.chargeDefinitionId, OVERDUE_INSTALLMENT, CHARGE_CALC_PERCENT_OF_AMOUNT, ctx.monthlyRate,
                overduePrincipal, penaltyAmount, penaltyAmount, penaltyAmount, postingDate, externalId);
        @SuppressWarnings("deprecation")
        final Long loanChargeId = this.jdbcTemplate.queryForObject("SELECT " + this.sqlGenerator.lastInsertId(), Long.class);

        this.jdbcTemplate.update(
                "insert into m_loan_overdue_installment_charge (loan_charge_id, loan_schedule_id, frequency_number)"
                        + " values (?, ?, ?)",
                loanChargeId, scheduleId, frequencyNumber);

        addChargeToSchedule(ctx.loanId, postingDate, penaltyAmount);

        final BigDecimal appliedRate = ctx.monthlyRate.divide(BigDecimal.valueOf(100L), MoneyHelper.getMathContext());
        final Integer metaExists = this.jdbcTemplate.queryForObject(
                "select count(1) from m_loan_daily_late_fee where loan_id = ? and charge_id = ? and penalty_date = ?", Integer.class,
                ctx.loanId, ctx.chargeDefinitionId, postingDate);
        if (metaExists != null && metaExists > 0) {
            this.jdbcTemplate.update(
                    "update m_loan_daily_late_fee set loan_charge_id = ?, overdue_principal_amount = ?, monthly_rate = ?,"
                            + " daily_rate = ?, penalty_amount = ?, is_active = 1"
                            + " where loan_id = ? and charge_id = ? and penalty_date = ?",
                    loanChargeId, overduePrincipal, ctx.monthlyRate, appliedRate, penaltyAmount, ctx.loanId, ctx.chargeDefinitionId,
                    postingDate);
        } else {
            this.jdbcTemplate.update(
                    "insert into m_loan_daily_late_fee (loan_id, charge_id, loan_charge_id, penalty_date,"
                            + " overdue_principal_amount, monthly_rate, daily_rate, penalty_amount, is_active)"
                            + " values (?, ?, ?, ?, ?, ?, ?, ?, 1)",
                    ctx.loanId, ctx.chargeDefinitionId, loanChargeId, postingDate, overduePrincipal, ctx.monthlyRate, appliedRate,
                    penaltyAmount);
        }

        final int accountingType = ((Number) ctx.loanRow.get("accounting_type")).intValue();
        if (accountingType == 3 || accountingType == 4) {
            this.jdbcTemplate.update(
                    "insert into m_loan_transaction (loan_id, office_id, is_reversed, transaction_type_enum, transaction_date,"
                            + " amount, interest_portion_derived, fee_charges_portion_derived, penalty_charges_portion_derived,"
                            + " submitted_on_date, manually_adjusted_or_reversed, is_reversal)"
                            + " values (?, ?, false, ?, ?, ?, null, null, ?, ?, false, false)",
                    ctx.loanId, officeId, LoanTransactionType.ACCRUAL.getValue(), postingDate, penaltyAmount, penaltyAmount,
                    ctx.effectiveDate);
            @SuppressWarnings("deprecation")
            final Long txnId = this.jdbcTemplate.queryForObject("SELECT " + this.sqlGenerator.lastInsertId(), Long.class);
            this.jdbcTemplate.update(
                    "insert into m_loan_charge_paid_by (loan_transaction_id, loan_charge_id, amount, installment_number)"
                            + " values (?, ?, ?, null)",
                    txnId, loanChargeId, penaltyAmount);
            final Map<String, Object> chargeRow = new LinkedHashMap<>();
            chargeRow.put("charge_id", ctx.chargeDefinitionId);
            chargeRow.put("is_penalty", 1);
            chargeRow.put("loan_id", ctx.loanId);
            postAccrualJournal(ctx, chargeRow, txnId, loanChargeId, penaltyAmount, postingDate);
        }
    }

    private void addChargeToSchedule(final Long loanId, final LocalDate dueDate, final BigDecimal amount) {
        if (dueDate == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        final Long scheduleId = findScheduleId(loanId, dueDate);
        if (scheduleId == null) {
            return;
        }
        this.jdbcTemplate.update(
                "update m_loan_repayment_schedule set penalty_charges_amount = coalesce(penalty_charges_amount, 0) + ? where id = ?",
                amount, scheduleId);
    }

    private void postAccrualJournal(final RectifyContext ctx, final Map<String, Object> chargeRow, final Long transactionId,
            final Long loanChargeId, final BigDecimal amount, final LocalDate transactionDate) {
        postJournal(ctx, chargeRow, transactionId, loanChargeId, amount, transactionDate, LoanTransactionType.ACCRUAL, true);
    }

    private void postJournal(final RectifyContext ctx, final Map<String, Object> chargeRow, final Long transactionId,
            final Long loanChargeId, final BigDecimal amount, final LocalDate transactionDate, final LoanTransactionType type,
            final boolean penalty) {
        final String currencyCode = (String) ctx.loanRow.get("currency_code");
        final int digits = ((Number) ctx.loanRow.get("currency_digits")).intValue();
        final Integer multiples = ctx.loanRow.get("currency_multiplesof") == null ? null
                : ((Number) ctx.loanRow.get("currency_multiplesof")).intValue();
        final CurrencyData currencyData = new CurrencyData(currencyCode, digits, multiples);
        final Long officeId = ((Number) ctx.loanRow.get("office_id")).longValue();
        final Long productId = ((Number) ctx.loanRow.get("product_id")).longValue();
        final Long chargeDefinitionId = ((Number) chargeRow.get("charge_id")).longValue();
        final int accountingType = ((Number) ctx.loanRow.get("accounting_type")).intValue();
        final boolean cash = accountingType == 2;
        final boolean periodic = accountingType == 3;
        final boolean upfront = accountingType == 4;

        final LoanTransactionEnumData transactionType = LoanEnumerations.transactionType(type);
        final Map<String, Object> transactionMap = new LinkedHashMap<>();
        transactionMap.put("id", transactionId);
        transactionMap.put("officeId", officeId);
        transactionMap.put("type", transactionType);
        transactionMap.put("reversed", false);
        transactionMap.put("date", transactionDate);
        transactionMap.put("currency", currencyData);
        transactionMap.put("amount", amount);
        transactionMap.put("principalPortion", null);
        transactionMap.put("interestPortion", null);
        transactionMap.put("feeChargesPortion", penalty ? null : amount);
        transactionMap.put("penaltyChargesPortion", penalty ? amount : null);
        transactionMap.put("overPaymentPortion", null);

        final Map<String, Object> paid = new LinkedHashMap<>();
        paid.put("chargeId", chargeDefinitionId);
        paid.put("isPenalty", penalty);
        paid.put("loanChargeId", loanChargeId);
        paid.put("amount", amount);
        final List<Map<String, Object>> paidList = new ArrayList<>();
        paidList.add(paid);
        transactionMap.put("loanChargesPaid", paidList);

        final Map<String, Object> bridge = new LinkedHashMap<>();
        bridge.put("loanId", ctx.loanId);
        bridge.put("loanProductId", productId);
        bridge.put("officeId", officeId);
        bridge.put("currency", currencyData);
        bridge.put("calculatedInterest", ctx.loanRow.get("total_interest_charged"));
        bridge.put("cashBasedAccountingEnabled", cash);
        bridge.put("upfrontAccrualBasedAccountingEnabled", upfront);
        bridge.put("periodicAccrualBasedAccountingEnabled", periodic);
        bridge.put("isAccountTransfer", false);
        bridge.put("fundId", ctx.loanRow.get("fund_id") == null ? null : ((Number) ctx.loanRow.get("fund_id")).longValue());
        final List<Map<String, Object>> newTxns = new ArrayList<>();
        newTxns.add(transactionMap);
        bridge.put("newLoanTransactions", newTxns);
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(bridge);
    }

    private int monthlyPostingInterval(final Map<String, Object> chargeDef) {
        final Integer frequency = chargeDef.get("fee_frequency") == null ? null : ((Number) chargeDef.get("fee_frequency")).intValue();
        int interval = chargeDef.get("fee_interval") == null ? 1 : ((Number) chargeDef.get("fee_interval")).intValue();
        if (interval < 1) {
            interval = 1;
        }
        if (frequency != null && PeriodFrequencyType.YEARS.getValue().equals(frequency)) {
            return interval * 12;
        }
        return interval;
    }

    /** Joins the transaction {@link #rectifyLateFeesForLoan} opened. */
    private TransactionTemplate inRectifyTransaction() {
        final TransactionTemplate template = new TransactionTemplate(this.transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template;
    }

    /**
     * Rectify mixes JDBC updates with JPA. In one transaction the persistence context would hand back a loan loaded before
     * the JDBC changes, so write pending JPA changes and start the next load from the database.
     */
    private void refreshPersistenceContext() {
        this.entityManager.flush();
        this.entityManager.clear();
    }

    private static boolean flag(final Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue() != 0;
        }
        return false;
    }

    private static LocalDate toLocalDate(final Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDate) {
            return (LocalDate) value;
        }
        if (value instanceof java.sql.Date) {
            return ((java.sql.Date) value).toLocalDate();
        }
        if (value instanceof java.util.Date) {
            return new java.sql.Date(((java.util.Date) value).getTime()).toLocalDate();
        }
        return null;
    }

    private static BigDecimal toBigDecimal(final Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal) {
            return (BigDecimal) value;
        }
        if (value instanceof Number) {
            return BigDecimal.valueOf(((Number) value).doubleValue());
        }
        return new BigDecimal(value.toString());
    }

    private static BigDecimal nullToZero(final BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static final class RectifyContext {
        private final Long loanId;
        private final LocalDate effectiveDate;
        private final Map<String, Object> loanRow;
        private final Long chargeDefinitionId;
        private final String chargeName;
        private final BigDecimal monthlyRate;
        private final int monthInterval;
        private final Integer feeFrequency;
        private final Integer feeInterval;
        private final Integer maxOccurrence;
        private final long gracePeriod;
        private final LocalDate expectedMaturity;
        private final LocalDate firstPenaltyDate;
        private final List<Long> dailyChargeIds;

        private RectifyContext(final Long loanId, final LocalDate effectiveDate, final Map<String, Object> loanRow,
                final Long chargeDefinitionId, final String chargeName, final BigDecimal monthlyRate, final int monthInterval,
                final Integer feeFrequency, final Integer feeInterval, final Integer maxOccurrence, final long gracePeriod,
                final LocalDate expectedMaturity, final LocalDate firstPenaltyDate, final List<Long> dailyChargeIds) {
            this.loanId = loanId;
            this.effectiveDate = effectiveDate;
            this.loanRow = loanRow;
            this.chargeDefinitionId = chargeDefinitionId;
            this.chargeName = chargeName;
            this.monthlyRate = monthlyRate;
            this.monthInterval = monthInterval;
            this.feeFrequency = feeFrequency;
            this.feeInterval = feeInterval;
            this.maxOccurrence = maxOccurrence;
            this.gracePeriod = gracePeriod;
            this.expectedMaturity = expectedMaturity;
            this.firstPenaltyDate = firstPenaltyDate;
            this.dailyChargeIds = dailyChargeIds;
        }
    }
}
