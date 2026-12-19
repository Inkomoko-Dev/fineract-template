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
package org.apache.fineract.portfolio.loanaccount.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import javax.persistence.CascadeType;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.FetchType;
import javax.persistence.JoinColumn;
import javax.persistence.ManyToOne;
import javax.persistence.OneToMany;
import javax.persistence.Table;

import lombok.Getter;
import lombok.Setter;
import org.apache.fineract.infrastructure.core.domain.AbstractAuditableCustom;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.domain.PostDatedChecks;

@Getter
@Setter
@Entity
@Table(name = "m_loan_repayment_schedule")
public final class LoanRepaymentScheduleInstallment extends AbstractAuditableCustom
        implements Comparable<LoanRepaymentScheduleInstallment> {

    @ManyToOne(optional = false)
    @JoinColumn(name = "loan_id", referencedColumnName = "id")
    private Loan loan;

    @Column(name = "installment", nullable = false)
    private Integer installmentNumber;

    @Column(name = "fromdate", nullable = true)
    private LocalDate fromDate;

    @Column(name = "duedate", nullable = false)
    private LocalDate dueDate;

    @Column(name = "principal_amount", scale = 6, precision = 19, nullable = true)
    private BigDecimal principal;

    @Column(name = "principal_completed_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal principalCompleted;

    @Column(name = "principal_writtenoff_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal principalWrittenOff;

    @Column(name = "interest_amount", scale = 6, precision = 19, nullable = true)
    private BigDecimal interestCharged;

    @Column(name = "interest_completed_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal interestPaid;

    @Column(name = "interest_waived_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal interestWaived;

    @Column(name = "interest_writtenoff_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal interestWrittenOff;

    /** CGLT-658: future unaccrued interest dropped from the schedule on early settlement. Never a write-off. */
    @Column(name = "interest_cancelled_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal interestCancelled;

    @Column(name = "accrual_interest_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal interestAccrued;

    @Column(name = "reschedule_interest_portion", scale = 6, precision = 19, nullable = true)
    private BigDecimal rescheduleInterestPortion;

    @Column(name = "fee_charges_amount", scale = 6, precision = 19, nullable = true)
    private BigDecimal feeChargesCharged;

    @Column(name = "fee_charges_completed_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal feeChargesPaid;

    @Column(name = "fee_charges_writtenoff_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal feeChargesWrittenOff;

    @Column(name = "fee_charges_waived_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal feeChargesWaived;

    @Column(name = "accrual_fee_charges_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal feeAccrued;

    @Column(name = "penalty_charges_amount", scale = 6, precision = 19, nullable = true)
    private BigDecimal penaltyCharges;

    @Column(name = "penalty_charges_completed_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal penaltyChargesPaid;

    @Column(name = "penalty_charges_writtenoff_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal penaltyChargesWrittenOff;

    @Column(name = "penalty_charges_waived_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal penaltyChargesWaived;

    @Column(name = "accrual_penalty_charges_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal penaltyAccrued;

    @Column(name = "total_paid_in_advance_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal totalPaidInAdvance;

    @Column(name = "total_paid_late_derived", scale = 6, precision = 19, nullable = true)
    private BigDecimal totalPaidLate;

    @Column(name = "completed_derived", nullable = false)
    private boolean obligationsMet;

    @Column(name = "obligations_met_on_date")
    private LocalDate obligationsMetOnDate;

    @Column(name = "recalculated_interest_component", nullable = false)
    private boolean recalculatedInterestComponent;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER, mappedBy = "loanRepaymentScheduleInstallment")
    private Set<LoanInterestRecalcualtionAdditionalDetails> loanCompoundingDetails = new HashSet<>();

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER, mappedBy = "loanRepaymentScheduleInstallment")
    private Set<PostDatedChecks> postDatedChecks;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY, mappedBy = "installment")
    private Set<LoanInstallmentCharge> installmentCharges = new HashSet<>();

    LoanRepaymentScheduleInstallment() {
        this.installmentNumber = null;
        this.fromDate = null;
        this.dueDate = null;
        this.obligationsMet = false;
    }

    public LoanRepaymentScheduleInstallment(final Loan loan, final Integer installmentNumber, final LocalDate fromDate,
            final LocalDate dueDate, final BigDecimal principal, final BigDecimal interest, final BigDecimal feeCharges,
            final BigDecimal penaltyCharges, final boolean recalculatedInterestComponent,
            final Set<LoanInterestRecalcualtionAdditionalDetails> compoundingDetails, final BigDecimal rescheduleInterestPortion) {
        this.loan = loan;
        this.installmentNumber = installmentNumber;
        this.fromDate = fromDate;
        this.dueDate = dueDate;
        this.principal = defaultToNullIfZero(principal);
        this.interestCharged = defaultToNullIfZero(interest);
        this.feeChargesCharged = defaultToNullIfZero(feeCharges);
        this.penaltyCharges = defaultToNullIfZero(penaltyCharges);
        this.obligationsMet = false;
        this.recalculatedInterestComponent = recalculatedInterestComponent;
        if (compoundingDetails != null) {
            compoundingDetails.forEach(cd -> cd.setLoanRepaymentScheduleInstallment(this));
        }
        this.loanCompoundingDetails = compoundingDetails;
        this.rescheduleInterestPortion = rescheduleInterestPortion;
    }

    public LoanRepaymentScheduleInstallment(final Loan loan, final Integer installmentNumber, final LocalDate fromDate,
            final LocalDate dueDate, final BigDecimal principal, final BigDecimal interest, final BigDecimal feeCharges,
            final BigDecimal penaltyCharges, final boolean recalculatedInterestComponent,
            final Set<LoanInterestRecalcualtionAdditionalDetails> compoundingDetails) {
        this.loan = loan;
        this.installmentNumber = installmentNumber;
        this.fromDate = fromDate;
        this.dueDate = dueDate;
        this.principal = defaultToNullIfZero(principal);
        this.interestCharged = defaultToNullIfZero(interest);
        this.feeChargesCharged = defaultToNullIfZero(feeCharges);
        this.penaltyCharges = defaultToNullIfZero(penaltyCharges);
        this.obligationsMet = false;
        this.recalculatedInterestComponent = recalculatedInterestComponent;
        if (compoundingDetails != null) {
            compoundingDetails.forEach(cd -> cd.setLoanRepaymentScheduleInstallment(this));
        }
        this.loanCompoundingDetails = compoundingDetails;
    }

    public LoanRepaymentScheduleInstallment(final Loan loan) {
        this.loan = loan;
        this.installmentNumber = null;
        this.fromDate = null;
        this.dueDate = null;
        this.obligationsMet = false;
    }

    private BigDecimal defaultToNullIfZero(final BigDecimal value) {
        BigDecimal result = value;
        if (BigDecimal.ZERO.compareTo(value) == 0) {
            result = null;
        }
        return result;
    }

    public Loan getLoan() {
        return this.loan;
    }

    // CGLT-562: a loan that has run past its maturity date has no future interest left to forgo. Replaying its
    // history (e.g. after a disbursement-charge edit) must not treat an old payment as a prepayment, otherwise
    // interest the borrower already earned and paid is retro-written-off and the cash becomes a phantom overpayment.
    public boolean isLoanPastMaturity() {
        final Loan owningLoan = getLoan();
        if (owningLoan == null) {
            return false;
        }
        final LocalDate maturityDate = owningLoan.getMaturityDate() != null ? owningLoan.getMaturityDate()
                : owningLoan.getExpectedMaturityDate();
        return maturityDate != null && DateUtils.getBusinessLocalDate().isAfter(maturityDate);
    }

    /**
     * CGLT-819: {@link #isLoanPastMaturity()} for one payment. A payment that keeps the discount it got when first
     * entered (see {@code EarlyPaymentInterestCancellationPolicy.earnedInterestKnownOn}) cannot have interest
     * retro-written-off by a replay, so for it the loan is past maturity only if the payment itself is dated after
     * maturity. Without this, replaying a matured loan took away every discount its early payments had been given.
     */
    public boolean isLoanPastMaturityFor(final LoanTransaction loanTransaction) {
        if (loanTransaction == null || loanTransaction.getEarlyPaymentInterestKnownOn() == null) {
            return isLoanPastMaturity();
        }
        final Loan owningLoan = getLoan();
        if (owningLoan == null) {
            return false;
        }
        final LocalDate maturityDate = owningLoan.getMaturityDate() != null ? owningLoan.getMaturityDate()
                : owningLoan.getExpectedMaturityDate();
        return maturityDate != null && loanTransaction.getTransactionDate().isAfter(maturityDate);
    }

    public Integer getInstallmentNumber() {
        return this.installmentNumber;
    }

    public LocalDate getFromDate() {
        return this.fromDate;
    }

    public void setPostDatedChecksToNull() {
        this.postDatedChecks = null;
    }

    public Set<PostDatedChecks> getPostDatedCheck() {
        return this.postDatedChecks;
    }

    public LocalDate getDueDate() {
        return this.dueDate;
    }

    public Money getPrincipal(final MonetaryCurrency currency) {
        return Money.of(currency, this.principal);
    }

    public Money getPrincipalCompleted(final MonetaryCurrency currency) {
        return Money.of(currency, this.principalCompleted);
    }

    public void updateLoanRepaymentSchedule(final BigDecimal amountWaived) {
        this.feeChargesWaived = this.feeChargesWaived.subtract(amountWaived);
    }

    public Money getPrincipalWrittenOff(final MonetaryCurrency currency) {
        return Money.of(currency, this.principalWrittenOff);
    }

    public Money getPrincipalOutstanding(final MonetaryCurrency currency) {
        final Money principalAccountedFor = getPrincipalCompleted(currency).plus(getPrincipalWrittenOff(currency));
        return getPrincipal(currency).minus(principalAccountedFor);
    }

    public Money getInterestCharged(final MonetaryCurrency currency) {
        return Money.of(currency, this.interestCharged);
    }

    public Money getInterestPaid(final MonetaryCurrency currency) {
        return Money.of(currency, this.interestPaid);
    }

    public Money getInterestWaived(final MonetaryCurrency currency) {
        return Money.of(currency, this.interestWaived);
    }

    public Money getInterestWrittenOff(final MonetaryCurrency currency) {
        return Money.of(currency, this.interestWrittenOff);
    }

    public Money getInterestCancelled(final MonetaryCurrency currency) {
        return Money.of(currency, this.interestCancelled);
    }

    public Money getInterestOutstanding(final MonetaryCurrency currency) {
        final Money interestAccountedFor = getInterestPaid(currency).plus(getInterestWaived(currency))
                .plus(getInterestWrittenOff(currency)).plus(getInterestCancelled(currency));
        return getInterestCharged(currency).minus(interestAccountedFor);
    }

    public Money getInterestAccrued(final MonetaryCurrency currency) {
        return Money.of(currency, this.interestAccrued);
    }

    public Money getFeeChargesCharged(final MonetaryCurrency currency) {
        return Money.of(currency, this.feeChargesCharged);
    }

    public Money getFeeChargesPaid(final MonetaryCurrency currency) {
        return Money.of(currency, this.feeChargesPaid);
    }

    public Money getFeeChargesWaived(final MonetaryCurrency currency) {
        return Money.of(currency, this.feeChargesWaived);
    }

    public Money getFeeChargesWrittenOff(final MonetaryCurrency currency) {
        return Money.of(currency, this.feeChargesWrittenOff);
    }

    public Money getFeeChargesOutstanding(final MonetaryCurrency currency) {
        final Money feeChargesAccountedFor = getFeeChargesPaid(currency).plus(getFeeChargesWaived(currency))
                .plus(getFeeChargesWrittenOff(currency));
        return getFeeChargesCharged(currency).minus(feeChargesAccountedFor);
    }

    public Money getFeeAccrued(final MonetaryCurrency currency) {
        return Money.of(currency, this.feeAccrued);
    }

    public Money getPenaltyChargesCharged(final MonetaryCurrency currency) {
        return Money.of(currency, this.penaltyCharges);
    }

    public Money getPenaltyChargesPaid(final MonetaryCurrency currency) {
        return Money.of(currency, this.penaltyChargesPaid);
    }

    public Money getPenaltyChargesWaived(final MonetaryCurrency currency) {
        return Money.of(currency, this.penaltyChargesWaived);
    }

    public Money getPenaltyChargesWrittenOff(final MonetaryCurrency currency) {
        return Money.of(currency, this.penaltyChargesWrittenOff);
    }

    public Money getPenaltyChargesOutstanding(final MonetaryCurrency currency) {
        final Money feeChargesAccountedFor = getPenaltyChargesPaid(currency).plus(getPenaltyChargesWaived(currency))
                .plus(getPenaltyChargesWrittenOff(currency));
        return getPenaltyChargesCharged(currency).minus(feeChargesAccountedFor);
    }

    public Money getPenaltyAccrued(final MonetaryCurrency currency) {
        return Money.of(currency, this.penaltyAccrued);
    }

    public boolean isInterestDue(final MonetaryCurrency currency) {
        return getInterestOutstanding(currency).isGreaterThanZero();
    }

    public Money getTotalPrincipalAndInterest(final MonetaryCurrency currency) {
        return getPrincipal(currency).plus(getInterestCharged(currency));
    }

    public Money getTotalOutstanding(final MonetaryCurrency currency) {
        return getPrincipalOutstanding(currency).plus(getInterestOutstanding(currency)).plus(getFeeChargesOutstanding(currency))
                .plus(getPenaltyChargesOutstanding(currency));
    }

    public void updateLoan(final Loan loan) {
        this.loan = loan;
    }

    public boolean isPartlyPaid() {
        return !this.obligationsMet && (this.interestPaid != null || this.feeChargesPaid != null || this.principalCompleted != null);
    }

    public boolean isObligationsMet() {
        return this.obligationsMet;
    }

    public boolean isNotFullyPaidOff() {
        return !this.obligationsMet;
    }

    @Override
    public int compareTo(LoanRepaymentScheduleInstallment o) {
        return this.installmentNumber.compareTo(o.installmentNumber);
    }

    public boolean isPrincipalNotCompleted(final MonetaryCurrency currency) {
        return !isPrincipalCompleted(currency);
    }

    public boolean isPrincipalCompleted(final MonetaryCurrency currency) {
        return getPrincipalOutstanding(currency).isZero();
    }

    public void resetDerivedComponents() {
        this.principalCompleted = null;
        this.principalWrittenOff = null;
        this.interestPaid = null;
        this.interestWaived = null;
        this.interestWrittenOff = null;
        this.interestCancelled = null;
        this.feeChargesPaid = null;
        this.feeChargesWaived = null;
        this.feeChargesWrittenOff = null;
        this.penaltyChargesPaid = null;
        this.penaltyChargesWaived = null;
        this.penaltyChargesWrittenOff = null;
        this.totalPaidInAdvance = null;
        this.totalPaidLate = null;

        this.obligationsMet = false;
        this.obligationsMetOnDate = null;
    }

    public void resetAccrualComponents() {
        this.interestAccrued = null;
        this.feeAccrued = null;
        this.penaltyAccrued = null;
    }

    public void resetChargesCharged() {
        this.feeChargesCharged = null;
        this.penaltyCharges = null;
    }

    public void resetInterestDue() {
        this.interestCharged = null;
    }

    public void resetPrincipalDue() {
        this.principal = null;
    }

    public Money payPenaltyChargesComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money penaltyPortionOfTransaction = Money.zero(currency);

        final Money penaltyChargesDue = getPenaltyChargesOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(penaltyChargesDue)) {
            this.penaltyChargesPaid = getPenaltyChargesPaid(currency).plus(penaltyChargesDue).getAmount();
            penaltyPortionOfTransaction = penaltyPortionOfTransaction.plus(penaltyChargesDue);
        } else {
            this.penaltyChargesPaid = getPenaltyChargesPaid(currency).plus(transactionAmountRemaining).getAmount();
            penaltyPortionOfTransaction = penaltyPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.penaltyChargesPaid = defaultToNullIfZero(this.penaltyChargesPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return penaltyPortionOfTransaction;
    }

    public Money payFeeChargesComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money feePortionOfTransaction = Money.zero(currency);

        final Money feeChargesDue = getFeeChargesOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(feeChargesDue)) {
            this.feeChargesPaid = getFeeChargesPaid(currency).plus(feeChargesDue).getAmount();
            feePortionOfTransaction = feePortionOfTransaction.plus(feeChargesDue);
        } else {
            this.feeChargesPaid = getFeeChargesPaid(currency).plus(transactionAmountRemaining).getAmount();
            feePortionOfTransaction = feePortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.feeChargesPaid = defaultToNullIfZero(this.feeChargesPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        trackAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, feePortionOfTransaction);

        return feePortionOfTransaction;
    }

    public Money payInterestComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money interestPortionOfTransaction = Money.zero(currency);

        final Money interestDue = getInterestOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(interestDue)) {
            this.interestPaid = getInterestPaid(currency).plus(interestDue).getAmount();
            interestPortionOfTransaction = interestPortionOfTransaction.plus(interestDue);
        } else {
            this.interestPaid = getInterestPaid(currency).plus(transactionAmountRemaining).getAmount();
            interestPortionOfTransaction = interestPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.interestPaid = defaultToNullIfZero(this.interestPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        trackAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, interestPortionOfTransaction);

        return interestPortionOfTransaction;
    }

    // CGLT-658: pay only interest earned to date; cancel the future unaccrued remainder (no GL impact).
    public Money payAccruedInterestComponentAndCancelUnearned(final LocalDate transactionDate, final Money transactionAmountRemaining) {
        return payAccruedInterestComponentAndCancelUnearned(transactionDate, null, transactionAmountRemaining);
    }

    /**
     * CGLT-819: as above, counting as already recognised only the accruals dated on or before {@code firstSubmittedOn},
     * the day the payment was first entered. A replay then gives an early payment the discount it got when posted; the
     * accruals booked later, up to the due date, no longer count as earned. Null keeps the installment's accrued total.
     */
    public Money payAccruedInterestComponentAndCancelUnearned(final LocalDate transactionDate, final LocalDate firstSubmittedOn,
            final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money interestPortionOfTransaction = Money.zero(currency);

        final Money interestPayable = getInterestPayableOnEarlySettlement(currency, transactionDate, firstSubmittedOn);
        final Money cancellableInterest = interestOutstandingLess(currency, interestPayable);

        if (transactionAmountRemaining.isGreaterThanOrEqualTo(interestPayable)) {
            this.interestPaid = getInterestPaid(currency).plus(interestPayable).getAmount();
            interestPortionOfTransaction = interestPortionOfTransaction.plus(interestPayable);
        } else {
            this.interestPaid = getInterestPaid(currency).plus(transactionAmountRemaining).getAmount();
            interestPortionOfTransaction = interestPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.interestPaid = defaultToNullIfZero(this.interestPaid);

        // Only cancel once the earned interest has been settled in full.
        if (interestPortionOfTransaction.isGreaterThanOrEqualTo(interestPayable) && cancellableInterest.isGreaterThanZero()) {
            this.interestCancelled = getInterestCancelled(currency).plus(cancellableInterest).getAmount();
            this.interestCancelled = defaultToNullIfZero(this.interestCancelled);
        }

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        trackAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, interestPortionOfTransaction);

        return interestPortionOfTransaction;
    }

    // Interest payable on early settlement: greater of pro-rata earned and interest already accrued to the GL.
    // Left as is for repayments before the CGLT-819 cutoff, so replaying them gives the result they have today.
    public Money getInterestPayableOnEarlySettlement(final MonetaryCurrency currency, final LocalDate asOfDate) {
        return getInterestPayableOnEarlySettlement(currency, asOfDate, null);
    }

    private Money getInterestPayableOnEarlySettlement(final MonetaryCurrency currency, final LocalDate asOfDate,
            final LocalDate recognisedBy) {
        final Money interestOutstanding = getInterestOutstanding(currency);
        final Money proRataEarned = calculateAccruedInterestToDate(currency, asOfDate);
        final Money recognisedInGl = recognisedBy == null ? getAccruedInterestOutstanding(currency)
                : getAccruedInterestOutstandingAsOf(currency, recognisedBy);
        final Money payable = recognisedInGl.isGreaterThan(proRataEarned) ? recognisedInGl : proRataEarned;
        if (payable.isLessThanZero()) {
            return Money.zero(currency);
        }
        return payable.isGreaterThan(interestOutstanding) ? interestOutstanding : payable;
    }

    public Money getCancellableFutureInterest(final MonetaryCurrency currency, final LocalDate asOfDate) {
        return interestOutstandingLess(currency, getInterestPayableOnEarlySettlement(currency, asOfDate));
    }

    private Money interestOutstandingLess(final MonetaryCurrency currency, final Money interestPayable) {
        final Money cancellable = getInterestOutstanding(currency).minus(interestPayable);
        return cancellable.isLessThanZero() ? Money.zero(currency) : cancellable;
    }

    // CGLT-819: accrued interest still unpaid, counting only accruals dated on or before asOfDate. Before the due date
    // it never exceeds the installment's accrued total, so it can only lower what is treated as already recognised.
    // Only the new rule uses it: on a replay the installment's accrued total also holds the due-date accrual posted after
    // an early payment, which made all its interest look earned and undid the cancellation (loan 432147's false arrears).
    public Money getAccruedInterestOutstandingAsOf(final MonetaryCurrency currency, final LocalDate asOfDate) {
        if (this.loan == null || asOfDate == null || this.dueDate == null || !asOfDate.isBefore(this.dueDate)) {
            return getAccruedInterestOutstanding(currency);
        }
        final Money accruedToDate = this.loan.getInterestAccruedBetween(this.fromDate, asOfDate);
        if (accruedToDate == null) {
            return getAccruedInterestOutstanding(currency);
        }
        final Money accrued = accruedToDate.isLessThan(getInterestAccrued(currency)) ? accruedToDate : getInterestAccrued(currency);
        final Money interestAccountedFor = getInterestPaid(currency).plus(getInterestWaived(currency))
                .plus(getInterestWrittenOff(currency)).plus(getInterestCancelled(currency));
        return accrued.minus(interestAccountedFor);
    }

    // CGLT-819: the part of the interest still owed on this installment that is not yet earned on asOfDate: all of it
    // before the period starts, none from the due date, otherwise interest owed x days left / days in the period. It
    // never includes interest the GL has already accrued by asOfDate.
    public Money getUnearnedInterestOutstandingAsOf(final MonetaryCurrency currency, final LocalDate asOfDate) {
        final Money interestOutstanding = getInterestOutstanding(currency);
        if (!interestOutstanding.isGreaterThanZero() || asOfDate == null || this.dueDate == null || !asOfDate.isBefore(this.dueDate)) {
            return Money.zero(currency);
        }
        Money unearned = interestOutstanding;
        if (this.fromDate != null && asOfDate.isAfter(this.fromDate)) {
            final long daysInPeriod = ChronoUnit.DAYS.between(this.fromDate, this.dueDate);
            final long daysLeft = ChronoUnit.DAYS.between(asOfDate, this.dueDate);
            unearned = daysInPeriod <= 0 ? Money.zero(currency)
                    : interestOutstanding.multipliedBy(
                            BigDecimal.valueOf(daysLeft).divide(BigDecimal.valueOf(daysInPeriod), 10, RoundingMode.HALF_UP));
        }
        final Money accruedOutstanding = getAccruedInterestOutstandingAsOf(currency, asOfDate);
        if (accruedOutstanding.isGreaterThanZero()) {
            final Money notYetAccrued = interestOutstanding.minus(accruedOutstanding);
            if (unearned.isGreaterThan(notYetAccrued)) {
                unearned = notYetAccrued;
            }
        }
        return unearned.isLessThanZero() ? Money.zero(currency) : unearned;
    }

    // CGLT-819: what settles this installment on asOfDate: principal, fees and penalties outstanding plus the interest
    // owed less its unearned part.
    public Money getEarlySettlementAmount(final MonetaryCurrency currency, final LocalDate asOfDate) {
        return getPrincipalOutstanding(currency).plus(getInterestOutstanding(currency))
                .minus(getUnearnedInterestOutstandingAsOf(currency, asOfDate)).plus(getFeeChargesOutstanding(currency))
                .plus(getPenaltyChargesOutstanding(currency));
    }

    // CGLT-819: cancel the unearned interest on the share of this installment that a payment settles early. The share
    // is the payment over the early-settlement amount, capped at one, so paying that amount in full cancels all of the
    // unearned interest and a part-payment cancels the same fraction of it. Returns the interest cancelled.
    public Money cancelUnearnedInterestInProportionTo(final Money paymentAvailable, final LocalDate asOfDate) {
        final MonetaryCurrency currency = paymentAvailable.getCurrency();
        final Money unearned = getUnearnedInterestOutstandingAsOf(currency, asOfDate);
        if (!unearned.isGreaterThanZero() || !paymentAvailable.isGreaterThanZero()) {
            return Money.zero(currency);
        }
        final Money settlementAmount = getEarlySettlementAmount(currency, asOfDate);
        Money toCancel = unearned;
        if (settlementAmount.isGreaterThan(paymentAvailable)) {
            final BigDecimal share = paymentAvailable.getAmount().divide(settlementAmount.getAmount(), 10, RoundingMode.HALF_UP);
            toCancel = unearned.multipliedBy(share);
            if (toCancel.isGreaterThan(unearned)) {
                toCancel = unearned;
            }
        }
        if (!toCancel.isGreaterThanZero()) {
            return Money.zero(currency);
        }
        this.interestCancelled = defaultToNullIfZero(getInterestCancelled(currency).plus(toCancel).getAmount());
        checkIfRepaymentPeriodObligationsAreMet(asOfDate, currency);
        return toCancel;
    }

    public Money payPrincipalComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money principalPortionOfTransaction = Money.zero(currency);

        final Money principalDue = getPrincipalOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(principalDue)) {
            this.principalCompleted = getPrincipalCompleted(currency).plus(principalDue).getAmount();
            principalPortionOfTransaction = principalPortionOfTransaction.plus(principalDue);
        } else {
            this.principalCompleted = getPrincipalCompleted(currency).plus(transactionAmountRemaining).getAmount();
            principalPortionOfTransaction = principalPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.principalCompleted = defaultToNullIfZero(this.principalCompleted);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        trackAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, principalPortionOfTransaction);

        return principalPortionOfTransaction;
    }

    public Money applyPrincipalBalanceCredit(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money principalPortionOfTransaction = Money.zero(currency);

        final Money principalDue = getPrincipalOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(principalDue)) {
            this.principalCompleted = getPrincipalCompleted(currency).plus(principalDue).getAmount();
            principalPortionOfTransaction = principalPortionOfTransaction.plus(principalDue);
        } else {
            this.principalCompleted = getPrincipalCompleted(currency).plus(transactionAmountRemaining).getAmount();
            principalPortionOfTransaction = principalPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.principalCompleted = defaultToNullIfZero(this.principalCompleted);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return principalPortionOfTransaction;
    }

    public Money applyInterestBalanceCredit(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money interestPortionOfTransaction = Money.zero(currency);

        final Money interestDue = getInterestOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(interestDue)) {
            this.interestPaid = getInterestPaid(currency).plus(interestDue).getAmount();
            interestPortionOfTransaction = interestPortionOfTransaction.plus(interestDue);
        } else {
            this.interestPaid = getInterestPaid(currency).plus(transactionAmountRemaining).getAmount();
            interestPortionOfTransaction = interestPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.interestPaid = defaultToNullIfZero(this.interestPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return interestPortionOfTransaction;
    }

    public Money applyPenaltyBalanceCredit(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money penaltyPortionOfTransaction = Money.zero(currency);

        final Money penaltyChargesDue = getPenaltyChargesOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(penaltyChargesDue)) {
            this.penaltyChargesPaid = getPenaltyChargesPaid(currency).plus(penaltyChargesDue).getAmount();
            penaltyPortionOfTransaction = penaltyPortionOfTransaction.plus(penaltyChargesDue);
        } else {
            this.penaltyChargesPaid = getPenaltyChargesPaid(currency).plus(transactionAmountRemaining).getAmount();
            penaltyPortionOfTransaction = penaltyPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.penaltyChargesPaid = defaultToNullIfZero(this.penaltyChargesPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return penaltyPortionOfTransaction;
    }

    public Money restorePrincipalBalanceCredit(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money principalPortionOfTransactionRestored = Money.zero(currency);

        final Money principalCompleted = getPrincipalCompleted(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(principalCompleted)) {
            this.principalCompleted = Money.zero(currency).getAmount();
            principalPortionOfTransactionRestored = principalCompleted;
        } else {
            this.principalCompleted = principalCompleted.minus(transactionAmountRemaining).getAmount();
            principalPortionOfTransactionRestored = transactionAmountRemaining;
        }

        this.principalCompleted = defaultToNullIfZero(this.principalCompleted);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return principalPortionOfTransactionRestored;
    }

    public Money restoreInterestBalanceCredit(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money interestPortionOfTransactionRestored = Money.zero(currency);

        final Money interestPaid = getInterestPaid(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(interestPaid)) {
            this.interestPaid = Money.zero(currency).getAmount();
            interestPortionOfTransactionRestored = interestPaid;
        } else {
            this.interestPaid = interestPaid.minus(transactionAmountRemaining).getAmount();
            interestPortionOfTransactionRestored = transactionAmountRemaining;
        }

        this.interestPaid = defaultToNullIfZero(this.interestPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return interestPortionOfTransactionRestored;
    }

    public Money restorePenaltyBalanceCredit(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money penaltyPortionOfTransactionRestored = Money.zero(currency);

        final Money penaltyChargesPaid = getPenaltyChargesPaid(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(penaltyChargesPaid)) {
            this.penaltyChargesPaid = Money.zero(currency).getAmount();
            penaltyPortionOfTransactionRestored = penaltyChargesPaid;
        } else {
            this.penaltyChargesPaid = penaltyChargesPaid.minus(transactionAmountRemaining).getAmount();
            penaltyPortionOfTransactionRestored = transactionAmountRemaining;
        }

        this.penaltyChargesPaid = defaultToNullIfZero(this.penaltyChargesPaid);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return penaltyPortionOfTransactionRestored;
    }

    public Money waiveInterestComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {
        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money waivedInterestPortionOfTransaction = Money.zero(currency);

        final Money interestDue = getInterestOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(interestDue)) {
            this.interestWaived = getInterestWaived(currency).plus(interestDue).getAmount();
            waivedInterestPortionOfTransaction = waivedInterestPortionOfTransaction.plus(interestDue);
        } else {
            this.interestWaived = getInterestWaived(currency).plus(transactionAmountRemaining).getAmount();
            waivedInterestPortionOfTransaction = waivedInterestPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.interestWaived = defaultToNullIfZero(this.interestWaived);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return waivedInterestPortionOfTransaction;
    }

    public Money waivePenaltyChargesComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {
        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money waivedPenaltyChargesPortionOfTransaction = Money.zero(currency);

        final Money penanltiesDue = getPenaltyChargesOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(penanltiesDue)) {
            this.penaltyChargesWaived = getPenaltyChargesWaived(currency).plus(penanltiesDue).getAmount();
            waivedPenaltyChargesPortionOfTransaction = waivedPenaltyChargesPortionOfTransaction.plus(penanltiesDue);
        } else {
            this.penaltyChargesWaived = getPenaltyChargesWaived(currency).plus(transactionAmountRemaining).getAmount();
            waivedPenaltyChargesPortionOfTransaction = waivedPenaltyChargesPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.penaltyChargesWaived = defaultToNullIfZero(this.penaltyChargesWaived);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return waivedPenaltyChargesPortionOfTransaction;
    }

    public Money waiveFeeChargesComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {
        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money waivedFeeChargesPortionOfTransaction = Money.zero(currency);

        final Money feesDue = getFeeChargesOutstanding(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(feesDue)) {
            this.feeChargesWaived = getFeeChargesWaived(currency).plus(feesDue).getAmount();
            waivedFeeChargesPortionOfTransaction = waivedFeeChargesPortionOfTransaction.plus(feesDue);
        } else {
            this.feeChargesWaived = getFeeChargesWaived(currency).plus(transactionAmountRemaining).getAmount();
            waivedFeeChargesPortionOfTransaction = waivedFeeChargesPortionOfTransaction.plus(transactionAmountRemaining);
        }

        this.feeChargesWaived = defaultToNullIfZero(this.feeChargesWaived);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return waivedFeeChargesPortionOfTransaction;
    }

    public Money writeOffOutstandingPrincipal(final LocalDate transactionDate, final MonetaryCurrency currency) {

        final Money principalDue = getPrincipalOutstanding(currency);
        this.principalWrittenOff = defaultToNullIfZero(principalDue.getAmount());

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return principalDue;
    }

    public Money writeOffOutstandingInterest(final LocalDate transactionDate, final MonetaryCurrency currency) {

        final Money interestDue = getInterestOutstanding(currency);
        this.interestWrittenOff = defaultToNullIfZero(interestDue.getAmount());

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return interestDue;
    }

    // CGLT-632: write off only interest earned by the write-off date; cancel the unearned remainder (no GL impact).
    public Money writeOffOutstandingInterestAndCancelUnearned(final LocalDate writeOffDate, final MonetaryCurrency currency) {

        final Money recognisedInterest = getInterestPayableOnEarlySettlement(currency, writeOffDate);
        final Money cancellableInterest = getCancellableFutureInterest(currency, writeOffDate);

        this.interestWrittenOff = defaultToNullIfZero(recognisedInterest.getAmount());

        if (cancellableInterest.isGreaterThanZero()) {
            this.interestCancelled = getInterestCancelled(currency).plus(cancellableInterest).getAmount();
            this.interestCancelled = defaultToNullIfZero(this.interestCancelled);
        }

        checkIfRepaymentPeriodObligationsAreMet(writeOffDate, currency);

        return recognisedInterest;
    }

    public Money writeOffOutstandingFeeCharges(final LocalDate transactionDate, final MonetaryCurrency currency) {
        final Money feeChargesOutstanding = getFeeChargesOutstanding(currency);
        this.feeChargesWrittenOff = defaultToNullIfZero(feeChargesOutstanding.getAmount());

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return feeChargesOutstanding;
    }

    public Money writeOffOutstandingPenaltyCharges(final LocalDate transactionDate, final MonetaryCurrency currency) {
        final Money penaltyChargesOutstanding = getPenaltyChargesOutstanding(currency);
        this.penaltyChargesWrittenOff = defaultToNullIfZero(penaltyChargesOutstanding.getAmount());

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return penaltyChargesOutstanding;
    }

    public Money writeOffPartialPrincipal(final LocalDate transactionDate, final MonetaryCurrency currency, Money amountToWriteOff) {
        final Money principalOutstanding = getPrincipalOutstanding(currency);
        Money writeOffAmount = amountToWriteOff;
        
        if (principalOutstanding.isLessThan(amountToWriteOff)) {
            writeOffAmount = principalOutstanding;
        }
        
        this.principalWrittenOff = (this.principalWrittenOff != null ? this.principalWrittenOff : BigDecimal.ZERO)
                .add(writeOffAmount.getAmount());
        this.principalWrittenOff = defaultToNullIfZero(this.principalWrittenOff);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return writeOffAmount;
    }

    public Money writeOffPartialInterest(final LocalDate transactionDate, final MonetaryCurrency currency, Money amountToWriteOff) {
        final Money interestOutstanding = getInterestOutstanding(currency);
        Money writeOffAmount = amountToWriteOff;
        
        if (interestOutstanding.isLessThan(amountToWriteOff)) {
            writeOffAmount = interestOutstanding;
        }
        
        this.interestWrittenOff = (this.interestWrittenOff != null ? this.interestWrittenOff : BigDecimal.ZERO)
                .add(writeOffAmount.getAmount());
        this.interestWrittenOff = defaultToNullIfZero(this.interestWrittenOff);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return writeOffAmount;
    }

    public Money writeOffPartialFeeCharges(final LocalDate transactionDate, final MonetaryCurrency currency, Money amountToWriteOff) {
        final Money feeChargesOutstanding = getFeeChargesOutstanding(currency);
        Money writeOffAmount = amountToWriteOff;
        
        if (feeChargesOutstanding.isLessThan(amountToWriteOff)) {
            writeOffAmount = feeChargesOutstanding;
        }
        
        this.feeChargesWrittenOff = (this.feeChargesWrittenOff != null ? this.feeChargesWrittenOff : BigDecimal.ZERO)
                .add(writeOffAmount.getAmount());
        this.feeChargesWrittenOff = defaultToNullIfZero(this.feeChargesWrittenOff);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return writeOffAmount;
    }

    public Money writeOffPartialPenaltyCharges(final LocalDate transactionDate, final MonetaryCurrency currency, Money amountToWriteOff) {
        final Money penaltyChargesOutstanding = getPenaltyChargesOutstanding(currency);
        Money writeOffAmount = amountToWriteOff;
        
        if (penaltyChargesOutstanding.isLessThan(amountToWriteOff)) {
            writeOffAmount = penaltyChargesOutstanding;
        }
        
        this.penaltyChargesWrittenOff = (this.penaltyChargesWrittenOff != null ? this.penaltyChargesWrittenOff : BigDecimal.ZERO)
                .add(writeOffAmount.getAmount());
        this.penaltyChargesWrittenOff = defaultToNullIfZero(this.penaltyChargesWrittenOff);

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return writeOffAmount;
    }

    public boolean isOverdueOn(final LocalDate date) {
        return getDueDate().isBefore(date);
    }

    public void updateChargePortion(final Money feeChargesDue, final Money feeChargesWaived, final Money feeChargesWrittenOff,
            final Money penaltyChargesDue, final Money penaltyChargesWaived, final Money penaltyChargesWrittenOff) {
        this.feeChargesCharged = defaultToNullIfZero(feeChargesDue.getAmount());
        this.feeChargesWaived = defaultToNullIfZero(feeChargesWaived.getAmount());
        this.feeChargesWrittenOff = defaultToNullIfZero(feeChargesWrittenOff.getAmount());
        this.penaltyCharges = defaultToNullIfZero(penaltyChargesDue.getAmount());
        this.penaltyChargesWaived = defaultToNullIfZero(penaltyChargesWaived.getAmount());
        this.penaltyChargesWrittenOff = defaultToNullIfZero(penaltyChargesWrittenOff.getAmount());
        if (this.loan != null && getTotalOutstanding(this.loan.getCurrency()).isGreaterThanZero()) {
            this.obligationsMet = false;
            this.obligationsMetOnDate = null;
        }
    }

    public void updateAccrualPortion(final Money interest, final Money feeCharges, final Money penalityCharges) {
        this.interestAccrued = defaultToNullIfZero(interest.getAmount());
        this.feeAccrued = defaultToNullIfZero(feeCharges.getAmount());
        this.penaltyAccrued = defaultToNullIfZero(penalityCharges.getAmount());
    }

    public void updateDerivedFields(final MonetaryCurrency currency, final LocalDate actualDisbursementDate) {
        if (getTotalOutstanding(currency).isZero()) {
            if (!this.obligationsMet) {
                this.obligationsMet = true;
            }
            // obligationsMetOnDate should only be set during actual payment transactions
            // via checkIfRepaymentPeriodObligationsAreMet, not during disbursement
        } else if (this.obligationsMet) {
            this.obligationsMet = false;
            this.obligationsMetOnDate = null;
        }
    }

    private void trackAdvanceAndLateTotalsForRepaymentPeriod(final LocalDate transactionDate, final MonetaryCurrency currency,
            final Money amountPaidInRepaymentPeriod) {
        if (isInAdvance(transactionDate)) {
            this.totalPaidInAdvance = asMoney(this.totalPaidInAdvance, currency).plus(amountPaidInRepaymentPeriod).getAmount();
        } else if (isLatePayment(transactionDate)) {
            this.totalPaidLate = asMoney(this.totalPaidLate, currency).plus(amountPaidInRepaymentPeriod).getAmount();
        }
    }

    private Money asMoney(final BigDecimal decimal, final MonetaryCurrency currency) {
        return Money.of(currency, decimal);
    }

    private boolean isInAdvance(final LocalDate transactionDate) {
        return transactionDate.isBefore(getDueDate());
    }

    private boolean isLatePayment(final LocalDate transactionDate) {
        return transactionDate.isAfter(getDueDate());
    }

    private void checkIfRepaymentPeriodObligationsAreMet(final LocalDate transactionDate, final MonetaryCurrency currency) {
        this.obligationsMet = getTotalOutstanding(currency).isZero();
        if (this.obligationsMet) {
            this.obligationsMetOnDate = transactionDate;
        } else {
            this.obligationsMetOnDate = null;
        }
    }

    public void updateDueDate(final LocalDate newDueDate) {
        if (newDueDate != null) {
            this.dueDate = newDueDate;
        }
    }

    public void updateFromDate(final LocalDate newFromDate) {
        if (newFromDate != null) {
            this.fromDate = newFromDate;
        }
    }

    public Money getTotalPaidInAdvance(final MonetaryCurrency currency) {
        return Money.of(currency, this.totalPaidInAdvance);
    }

    public Money getTotalPaidLate(final MonetaryCurrency currency) {
        return Money.of(currency, this.totalPaidLate);
    }

    public boolean isRecalculatedInterestComponent() {
        return this.recalculatedInterestComponent;
    }

    public void setRecalculatedInterestComponent(boolean recalculatedInterestComponent) {
        this.recalculatedInterestComponent = recalculatedInterestComponent;
    }

    public void updateInstallmentNumber(final Integer installmentNumber) {
        if (installmentNumber != null) {
            this.installmentNumber = installmentNumber;
        }
    }

    public void updateInterestCharged(final BigDecimal interestCharged) {
        this.interestCharged = interestCharged;
    }

    public void updateObligationMet(final Boolean obligationMet) {
        this.obligationsMet = obligationMet;
    }

    public void updateObligationMetOnDate(final LocalDate obligationsMetOnDate) {
        this.obligationsMetOnDate = obligationsMetOnDate;
    }

    public void updateInterestCancelled(final BigDecimal interestCancelled) {
        this.interestCancelled = interestCancelled;
    }

    public void updateInterestWrittenOff(final BigDecimal interestWrittenOff) {
        this.interestWrittenOff = interestWrittenOff;
    }

    public void updatePrincipal(final BigDecimal principal) {
        this.principal = principal;
    }

    public static Comparator<LoanRepaymentScheduleInstallment> installmentNumberComparator = new Comparator<LoanRepaymentScheduleInstallment>() {

        @Override
        public int compare(LoanRepaymentScheduleInstallment arg0, LoanRepaymentScheduleInstallment arg1) {

            return arg0.getInstallmentNumber().compareTo(arg1.getInstallmentNumber());
        }
    };

    public BigDecimal getTotalPaidInAdvance() {
        return this.totalPaidInAdvance;
    }

    public BigDecimal getTotalPaidLate() {
        return this.totalPaidLate;
    }

    public LocalDate getObligationsMetOnDate() {
        return this.obligationsMetOnDate;
    }

    /********** UNPAY COMPONENTS ****/

    public Money unpayPenaltyChargesComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money penaltyPortionOfTransactionDeducted = Money.zero(currency);

        final Money penaltyChargesCompleted = getPenaltyChargesPaid(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(penaltyChargesCompleted)) {
            this.penaltyChargesPaid = Money.zero(currency).getAmount();
            penaltyPortionOfTransactionDeducted = penaltyChargesCompleted;
        } else {
            this.penaltyChargesPaid = penaltyChargesCompleted.minus(transactionAmountRemaining).getAmount();
            penaltyPortionOfTransactionDeducted = transactionAmountRemaining;
        }

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        return penaltyPortionOfTransactionDeducted;
    }

    public Money unpayFeeChargesComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money feePortionOfTransactionDeducted = Money.zero(currency);

        final Money feeChargesCompleted = getFeeChargesPaid(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(feeChargesCompleted)) {
            this.feeChargesPaid = Money.zero(currency).getAmount();
            feePortionOfTransactionDeducted = feeChargesCompleted;
        } else {
            this.feeChargesPaid = feeChargesCompleted.minus(transactionAmountRemaining).getAmount();
            feePortionOfTransactionDeducted = transactionAmountRemaining;
        }

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        reduceAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, feePortionOfTransactionDeducted);

        return feePortionOfTransactionDeducted;
    }

    public Money unpayInterestComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money interestPortionOfTransactionDeducted = Money.zero(currency);

        final Money interestCompleted = getInterestPaid(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(interestCompleted)) {
            this.interestPaid = Money.zero(currency).getAmount();
            interestPortionOfTransactionDeducted = interestCompleted;
        } else {
            this.interestPaid = interestCompleted.minus(transactionAmountRemaining).getAmount();
            interestPortionOfTransactionDeducted = transactionAmountRemaining;
        }

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        reduceAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, interestPortionOfTransactionDeducted);

        return interestPortionOfTransactionDeducted;
    }

    public Money unpayPrincipalComponent(final LocalDate transactionDate, final Money transactionAmountRemaining) {

        final MonetaryCurrency currency = transactionAmountRemaining.getCurrency();
        Money principalPortionOfTransactionDeducted = Money.zero(currency);

        final Money principalCompleted = getPrincipalCompleted(currency);
        if (transactionAmountRemaining.isGreaterThanOrEqualTo(principalCompleted)) {
            this.principalCompleted = Money.zero(currency).getAmount();
            principalPortionOfTransactionDeducted = principalCompleted;
        } else {
            this.principalCompleted = principalCompleted.minus(transactionAmountRemaining).getAmount();
            principalPortionOfTransactionDeducted = transactionAmountRemaining;
        }

        checkIfRepaymentPeriodObligationsAreMet(transactionDate, currency);

        reduceAdvanceAndLateTotalsForRepaymentPeriod(transactionDate, currency, principalPortionOfTransactionDeducted);

        return principalPortionOfTransactionDeducted;
    }

    private void reduceAdvanceAndLateTotalsForRepaymentPeriod(final LocalDate transactionDate, final MonetaryCurrency currency,
            final Money amountDeductedInRepaymentPeriod) {

        if (isInAdvance(transactionDate)) {
            Money mTotalPaidInAdvance = Money.of(currency, this.totalPaidInAdvance);

            if (mTotalPaidInAdvance.isLessThan(amountDeductedInRepaymentPeriod)
                    || mTotalPaidInAdvance.isEqualTo(amountDeductedInRepaymentPeriod)) {
                this.totalPaidInAdvance = Money.zero(currency).getAmount();
            } else {
                this.totalPaidInAdvance = mTotalPaidInAdvance.minus(amountDeductedInRepaymentPeriod).getAmount();
            }
        } else if (isLatePayment(transactionDate)) {
            Money mTotalPaidLate = Money.of(currency, this.totalPaidLate);

            if (mTotalPaidLate.isLessThan(amountDeductedInRepaymentPeriod) || mTotalPaidLate.isEqualTo(amountDeductedInRepaymentPeriod)) {
                this.totalPaidLate = Money.zero(currency).getAmount();
            } else {
                this.totalPaidLate = mTotalPaidLate.minus(amountDeductedInRepaymentPeriod).getAmount();
            }
        }
    }

    public Money getDue(MonetaryCurrency currency) {
        return getPrincipal(currency).plus(getInterestCharged(currency)).plus(getFeeChargesCharged(currency))
                .plus(getPenaltyChargesCharged(currency));
    }

    public Set<LoanInterestRecalcualtionAdditionalDetails> getLoanCompoundingDetails() {
        return this.loanCompoundingDetails;
    }

    public Money getAccruedInterestOutstanding(final MonetaryCurrency currency) {
        final Money interestAccountedFor = getInterestPaid(currency).plus(getInterestWaived(currency))
                .plus(getInterestWrittenOff(currency)).plus(getInterestCancelled(currency));
        return getInterestAccrued(currency).minus(interestAccountedFor);
    }

    public Money getTotalPaid(final MonetaryCurrency currency) {
        return getPenaltyChargesPaid(currency).plus(getFeeChargesPaid(currency)).plus(getInterestPaid(currency))
                .plus(getPrincipalCompleted(currency));
    }

    public BigDecimal getRescheduleInterestPortion() {
        return rescheduleInterestPortion;
    }

    public void setRescheduleInterestPortion(BigDecimal rescheduleInterestPortion) {
        this.rescheduleInterestPortion = rescheduleInterestPortion;
    }

    public void setFeeChargesWaived(final BigDecimal newFeeChargesCharged) {
        this.feeChargesWaived = newFeeChargesCharged;
    }

    public Set<LoanInstallmentCharge> getInstallmentCharges() {
        return installmentCharges;
    }

    public void resetBalances() {
        resetDerivedComponents();
        resetPrincipalDue();
        resetChargesCharged();
        resetInterestDue();
    }
    public void copyFrom(final LoanRepaymentScheduleInstallment installment) {
        if (nonNullAndEqual(getId(), installment.getId())) {
            return;
        }
        // Reset balances
        resetBalances();
        // Dates
        setFromDate(installment.getFromDate());
        setDueDate(installment.getDueDate());
        setObligationsMetOnDate(installment.getObligationsMetOnDate());
        // Flags
        setObligationsMet(installment.isObligationsMet());
        // Principal
        setPrincipal(installment.getPrincipal());
        setPrincipalCompleted(installment.getPrincipalCompleted());
        setPrincipalWrittenOff(installment.getPrincipalWrittenOff());
        // Interest
        setInterestCharged(installment.getInterestCharged());
        setInterestAccrued(installment.getInterestAccrued());
        setInterestPaid(installment.getInterestPaid());
        setInterestWaived(installment.getInterestWaived());
        setInterestWrittenOff(installment.getInterestWrittenOff());
        setInterestCancelled(installment.getInterestCancelled());
        setRescheduleInterestPortion(installment.getRescheduleInterestPortion());
        setRecalculatedInterestComponent(installment.isRecalculatedInterestComponent());
        // Fee
        setFeeChargesCharged(installment.getFeeChargesCharged());
        setFeeChargesPaid(installment.getFeeChargesPaid());
        setFeeAccrued(installment.getFeeAccrued());
        setFeeChargesWaived(installment.getFeeChargesWaived());
        setFeeChargesWrittenOff(installment.getFeeChargesWrittenOff());
        // Penalty
        setPenaltyCharges(installment.getPenaltyCharges());
        setPenaltyAccrued(installment.getPenaltyAccrued());
        setPenaltyChargesWaived(installment.getPenaltyChargesWaived());
        setPenaltyChargesPaid(installment.getPenaltyChargesPaid());
        setPenaltyChargesWrittenOff(installment.getPenaltyChargesWrittenOff());
        // paid in advance / late
        setTotalPaidInAdvance(installment.getTotalPaidInAdvance());
        setTotalPaidLate(installment.getTotalPaidLate());
    }

    private static boolean nonNullAndEqual(Object a, Object b) {
        return a != null && b != null && Objects.equals(a, b);
    }

    /**
     * Calculates the pro-rata accrued interest for this installment up to a given date.
     * This method is used for prepayment/early settlement calculations to ensure
     * only accrued (earned) interest is charged, not future/unearned interest.
     *
     * @param currency the monetary currency
     * @param toDate the date up to which interest should be calculated
     * @return the pro-rata accrued interest amount
     */
    public Money calculateAccruedInterestToDate(final MonetaryCurrency currency, final LocalDate toDate) {
        if (toDate == null || this.fromDate == null || this.dueDate == null) {
            return getInterestOutstanding(currency);
        }

        // If the installment is already fully paid, return zero
        if (this.obligationsMet) {
            return Money.zero(currency);
        }

        // If toDate is on or after the due date, return full outstanding interest
        if (!toDate.isBefore(this.dueDate)) {
            return getInterestOutstanding(currency);
        }

        // If toDate is on or before the from date, no interest has accrued for this installment
        if (!toDate.isAfter(this.fromDate)) {
            return Money.zero(currency);
        }

        // Calculate pro-rata interest for partial period
        final long totalDaysInPeriod = java.time.temporal.ChronoUnit.DAYS.between(this.fromDate, this.dueDate);
        if (totalDaysInPeriod <= 0) {
            return getInterestOutstanding(currency);
        }

        final long accruedDays = java.time.temporal.ChronoUnit.DAYS.between(this.fromDate, toDate);

        // Get total interest charged for this period
        final Money totalInterestForPeriod = getInterestCharged(currency);

        // Calculate pro-rata portion based on days elapsed
        final BigDecimal proRataFraction = BigDecimal.valueOf(accruedDays)
                .divide(BigDecimal.valueOf(totalDaysInPeriod), 10, RoundingMode.HALF_UP);

        final Money proRataInterest = totalInterestForPeriod.multipliedBy(proRataFraction);

        // Subtract any interest already paid/waived/written-off/cancelled
        final Money interestAccountedFor = getInterestPaid(currency)
                .plus(getInterestWaived(currency))
                .plus(getInterestWrittenOff(currency))
                .plus(getInterestCancelled(currency));

        // Return the lesser of pro-rata accrued or remaining outstanding
        // (in case some interest was already paid)
        final Money accruedOutstanding = proRataInterest.minus(interestAccountedFor);

        // Don't return negative amount
        if (accruedOutstanding.isLessThanZero()) {
            return Money.zero(currency);
        }

        final Money interestOutstanding = getInterestOutstanding(currency);
        return accruedOutstanding.isGreaterThan(interestOutstanding) ? interestOutstanding : accruedOutstanding;
    }

    /**
     * Checks if this installment's interest period includes the given date.
     *
     * @param date the date to check
     * @return true if the date falls within this installment's period (from date exclusive, due date inclusive)
     */
    public boolean isInterestPeriodIncludesDate(final LocalDate date) {
        if (date == null || this.fromDate == null || this.dueDate == null) {
            return false;
        }
        return date.isAfter(this.fromDate) && !date.isAfter(this.dueDate);
    }

    /**
     * Checks if this installment is a future installment relative to the given date.
     * A future installment is one where the entire period (from date) starts after the given date.
     *
     * @param date the reference date
     * @return true if this installment period starts after the given date
     */
    public boolean isFutureInstallment(final LocalDate date) {
        if (date == null || this.fromDate == null) {
            return false;
        }
        return this.fromDate.isAfter(date) || this.fromDate.isEqual(date);
    }
}
