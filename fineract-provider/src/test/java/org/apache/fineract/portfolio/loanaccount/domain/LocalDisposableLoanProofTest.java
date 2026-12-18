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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.FineractStyleLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.service.LoanLateFeeRectifyService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Writes one disposable client on the local restored database. No HTTP call is made.
 * Skipped unless FINERACT_LOCAL_PROOF=1.
 */
class LocalDisposableLoanProofTest {

    private static final MonetaryCurrency KES = new MonetaryCurrency("KES", 2, 0);
    private static final LocalDate DISBURSED_ON = LocalDate.of(2026, 1, 1);
    private static final LocalDate DUE_ON = LocalDate.of(2026, 1, 31);

    private RoundingMode originalRoundingMode;
    private MathContext originalMathContext;

    @BeforeEach
    void setUp() {
        assumeTrue("1".equals(System.getenv("FINERACT_LOCAL_PROOF")));
        this.originalRoundingMode = (RoundingMode) ReflectionTestUtils.getField(MoneyHelper.class, "roundingMode");
        this.originalMathContext = (MathContext) ReflectionTestUtils.getField(MoneyHelper.class, "mathContext");
        ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", RoundingMode.HALF_EVEN);
        ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", new MathContext(12, RoundingMode.HALF_EVEN));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Nairobi", null));
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, DISBURSED_ON)));
    }

    @AfterEach
    void tearDown() {
        if (this.originalRoundingMode != null) {
            ReflectionTestUtils.setField(MoneyHelper.class, "roundingMode", this.originalRoundingMode);
            ReflectionTestUtils.setField(MoneyHelper.class, "mathContext", this.originalMathContext);
            ThreadLocalContextUtil.clearTenant();
        }
    }

    @Test
    void persistDisposableProofsAndReadThemBack() throws Exception {
        final String url = "jdbc:mysql://localhost:3307/fineract_default?allowPublicKeyRetrieval=true&useSSL=false";
        try (Connection connection = DriverManager.getConnection(url, "root", "mysql")) {
            connection.setAutoCommit(false);
            removePreviousProof(connection);
            final long clientId = insertClient(connection);
            final long shortLoanId = insertLoan(connection, clientId, "QAPROOF-SHORT", 300, "1000.000000", "0.000000", 2);
            final long payoffLoanId = insertLoan(connection, clientId, "QAPROOF-PAY", 600, "1000.000000", "0.000000", 2);
            final long reversalLoanId = insertLoan(connection, clientId, "QAPROOF-REV", 600, "500000.000000", "50000.000000", 1);
            final long excessLoanId = insertLoan(connection, clientId, "QAPROOF-EXCESS", 700, "100.000000", "0.000000", 1);
            final long penaltyLoanId = insertLoan(connection, clientId, "QAPROOF-PEN", 300, "100.000000", "0.000000", 1);

            persistShortPayment(connection, shortLoanId);
            persistPayoff(connection, payoffLoanId);
            persistReversalAndRepost(connection, reversalLoanId);
            persistExcessAndJournal(connection, excessLoanId);
            persistPenaltyDate(connection, penaltyLoanId);
            connection.commit();

            assertReadBack(connection);
        }
    }

    private void persistShortPayment(final Connection connection, final long loanId) throws Exception {
        final LoanRepaymentScheduleInstallment current = installment(1, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "500.00", "50.00");
        final LoanRepaymentScheduleInstallment later = installment(2, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 1), "500.00", "50.00");
        final LoanTransaction payment = LoanTransaction.repayment(null, Money.of(KES, new BigDecimal("550.00")), null,
                LocalDate.of(2026, 1, 16), null);
        new FineractStyleLoanRepaymentScheduleTransactionProcessor().handleTransaction(payment, KES, List.of(current, later), Set.of());
        assertEquals(0, BigDecimal.ZERO.compareTo(later.getInterestCancelled(KES).getAmount()));
        insertInstallment(connection, loanId, current);
        insertInstallment(connection, loanId, later);
        insertTransaction(connection, loanId, 1, false, DISBURSED_ON, "1000.000000", "1000.000000", "0.000000", "0.000000", null);
        insertTransaction(connection, loanId, 2, false, LocalDate.of(2026, 1, 16), "550.000000",
                current.getPrincipalCompleted(KES).getAmount().toPlainString(),
                current.getInterestPaid(KES).getAmount().toPlainString(), "0.000000", null);
    }

    private void persistPayoff(final Connection connection, final long loanId) throws Exception {
        final LoanRepaymentScheduleInstallment current = installment(1, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "500.00", "50.00");
        final LoanRepaymentScheduleInstallment later = installment(2, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 1), "500.00", "50.00");
        final LoanTransaction payment = LoanTransaction.repayment(null, Money.of(KES, new BigDecimal("1025.00")), null,
                LocalDate.of(2026, 1, 16), null);
        new FineractStyleLoanRepaymentScheduleTransactionProcessor().handleTransaction(payment, KES, List.of(current, later), Set.of());
        assertTrue(later.getInterestCancelled(KES).getAmount().compareTo(BigDecimal.ZERO) > 0);
        insertInstallment(connection, loanId, current);
        insertInstallment(connection, loanId, later);
        final BigDecimal cancelled = current.getInterestCancelled(KES).getAmount().add(later.getInterestCancelled(KES).getAmount());
        try (PreparedStatement statement = connection.prepareStatement(
                "update m_loan set interest_cancelled_derived = ? where id = ?")) {
            statement.setBigDecimal(1, cancelled);
            statement.setLong(2, loanId);
            statement.executeUpdate();
        }
        insertTransaction(connection, loanId, 1, false, DISBURSED_ON, "1000.000000", "1000.000000", "0.000000", "0.000000", null);
        final long payoffId = insertTransaction(connection, loanId, 2, false, LocalDate.of(2026, 1, 16), "1025.000000",
                "1000.000000", current.getInterestPaid(KES).getAmount().toPlainString(), "0.000000", null);
        insertTransaction(connection, loanId, 34, false, LocalDate.of(2026, 1, 16), cancelled.toPlainString(), "0.000000",
                cancelled.toPlainString(), "0.000000", payoffId);
    }

    private void persistReversalAndRepost(final Connection connection, final long loanId) throws Exception {
        final LoanTransaction disbursement = transaction(1L, LoanTransaction.disbursement(mock(Office.class),
                Money.of(KES, new BigDecimal("500000.00")), null, DISBURSED_ON, null));
        final LoanTransaction payoff = transaction(2L, LoanTransaction.repayment(mock(Office.class),
                Money.of(KES, new BigDecimal("500000.00")), null, DISBURSED_ON, null));
        final Loan loan = loan(disbursement, payoff);
        loan.reprocessTransactions();
        payoff.reverse();
        loan.reprocessTransactions();
        final LoanTransaction reposted = transaction(3L, LoanTransaction.repayment(mock(Office.class),
                Money.of(KES, new BigDecimal("500000.00")), null, DISBURSED_ON, null));
        reposted.updateLoan(loan);
        loan.addLoanTransaction(reposted);
        loan.reprocessTransactions();
        LoanTransaction recreated = null;
        for (final LoanTransaction candidate : loan.getLoanTransactions()) {
            if (candidate.isFutureInterestCancellation() && !candidate.isReversed()) {
                recreated = candidate;
            }
        }
        assertNotNull(recreated);
        assertEquals(0, new BigDecimal("50000.00").compareTo(recreated.getAmount(KES).getAmount()));
        insertInstallment(connection, loanId, loan.getRepaymentScheduleInstallments().get(0));
        final long disbursementId = insertTransaction(connection, loanId, 1, false, DISBURSED_ON, "500000.000000", "500000.000000",
                "0.000000", "0.000000", null);
        final long reversedPayoffId = insertTransaction(connection, loanId, 2, true, DISBURSED_ON, "500000.000000", "500000.000000",
                "0.000000", "0.000000", null);
        insertTransaction(connection, loanId, 34, true, DISBURSED_ON, "50000.000000", "0.000000", "50000.000000", "0.000000",
                reversedPayoffId);
        final long repostId = insertTransaction(connection, loanId, 2, false, DISBURSED_ON, "500000.000000", "500000.000000",
                "0.000000", "0.000000", null);
        insertTransaction(connection, loanId, 34, false, DISBURSED_ON, "50000.000000", "0.000000", "50000.000000", "0.000000",
                repostId);
        assertTrue(disbursementId > 0);
        try (PreparedStatement statement = connection.prepareStatement(
                "update m_loan set interest_cancelled_derived = 50000.000000, total_outstanding_derived = 0 where id = ?")) {
            statement.setLong(1, loanId);
            statement.executeUpdate();
        }
    }

    private void persistExcessAndJournal(final Connection connection, final long loanId) throws Exception {
        final LoanRepaymentScheduleInstallment installment = installment(1, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), "100.00",
                "0.00");
        installment.payPrincipalComponent(LocalDate.of(2026, 2, 1), Money.of(KES, new BigDecimal("100.00")));
        final LoanTransaction excess = LoanTransaction.repayment(null, Money.of(KES, new BigDecimal("25.00")), null,
                LocalDate.of(2026, 3, 2), null);
        new FineractStyleLoanRepaymentScheduleTransactionProcessor().handleTransaction(excess, KES, List.of(installment), Set.of());
        assertEquals(0, new BigDecimal("25.00").compareTo(excess.getOverPaymentPortion(KES).getAmount()));
        assertTrue(!excess.isDepositRedraw());
        insertInstallment(connection, loanId, installment);
        insertTransaction(connection, loanId, 1, false, LocalDate.of(2026, 1, 1), "100.000000", "100.000000", "0.000000", "0.000000", null);
        insertTransaction(connection, loanId, 2, false, LocalDate.of(2026, 2, 1), "100.000000", "100.000000", "0.000000", "0.000000", null);
        final long excessId = insertTransaction(connection, loanId, 2, false, LocalDate.of(2026, 3, 2), "25.000000", "0.000000",
                "0.000000", "25.000000", null);
        try (PreparedStatement statement = connection.prepareStatement(
                "update m_loan set total_overpaid_derived = 25.000000, total_outstanding_derived = 0 where id = ?")) {
            statement.setLong(1, loanId);
            statement.executeUpdate();
        }
        final long fundSource = glAccount(connection, 1);
        final long overpayment = glAccount(connection, 11);
        insertJournal(connection, fundSource, excessId, loanId, 2, "25.000000");
        insertJournal(connection, overpayment, excessId, loanId, 1, "25.000000");
    }

    private void persistPenaltyDate(final Connection connection, final long loanId) throws Exception {
        final LocalDate due = LocalDate.of(2026, 11, 15);
        final Method penaltyDate = LoanLateFeeRectifyService.class.getDeclaredMethod("firstPenaltyDateAfterGrace", LocalDate.class, long.class);
        penaltyDate.setAccessible(true);
        final LocalDate chargeDate = (LocalDate) penaltyDate.invoke(null, due, 5L);
        assertEquals(LocalDate.of(2026, 11, 21), chargeDate);
        final LoanRepaymentScheduleInstallment installment = installment(1, LocalDate.of(2026, 10, 15), due, "100.00", "0.00");
        insertInstallment(connection, loanId, installment);
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into m_loan_charge (loan_id, charge_id, is_penalty, charge_time_enum, charge_calculation_enum,"
                        + " charge_payment_mode_enum, amount, amount_outstanding_derived, is_paid_derived, waived, is_active,"
                        + " due_for_collection_as_of_date) values (?, 1, 1, 9, 2, 0, 2.000000, 2.000000, 0, 0, 1, ?)")) {
            statement.setLong(1, loanId);
            statement.setDate(2, Date.valueOf(chargeDate));
            statement.executeUpdate();
        }
    }

    private void assertReadBack(final Connection connection) throws Exception {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "select l.account_no, l.loan_status_id, l.interest_cancelled_derived, l.total_overpaid_derived,"
                                + " (select coalesce(sum(s.interest_cancelled_derived),0) from m_loan_repayment_schedule s where s.loan_id=l.id) schedule_cancelled,"
                                + " (select count(*) from m_loan_transaction t where t.loan_id=l.id and t.transaction_type_enum=34 and t.is_reversed=0) open_memos,"
                                + " (select min(c.due_for_collection_as_of_date) from m_loan_charge c where c.loan_id=l.id) penalty_date"
                                + " from m_loan l join m_client cl on cl.id=l.client_id where cl.account_no='QAPROOF' order by l.account_no")) {
            int seen = 0;
            while (rows.next()) {
                seen++;
                final String account = rows.getString("account_no");
                if ("QAPROOF-SHORT".equals(account)) {
                    assertEquals(0, BigDecimal.ZERO.compareTo(rows.getBigDecimal("schedule_cancelled")));
                }
                if ("QAPROOF-PAY".equals(account)) {
                    assertTrue(rows.getBigDecimal("schedule_cancelled").compareTo(BigDecimal.ZERO) > 0);
                    assertEquals(1, rows.getInt("open_memos"));
                }
                if ("QAPROOF-REV".equals(account)) {
                    assertEquals(0, new BigDecimal("50000.000000").compareTo(rows.getBigDecimal("interest_cancelled_derived")));
                    assertEquals(1, rows.getInt("open_memos"));
                }
                if ("QAPROOF-EXCESS".equals(account)) {
                    assertEquals(700, rows.getInt("loan_status_id"));
                    assertEquals(0, new BigDecimal("25.000000").compareTo(rows.getBigDecimal("total_overpaid_derived")));
                }
                if ("QAPROOF-PEN".equals(account)) {
                    assertEquals(Date.valueOf(LocalDate.of(2026, 11, 21)), rows.getDate("penalty_date"));
                }
            }
            assertEquals(5, seen);
        }
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(
                        "select je.type_enum, je.amount from acc_gl_journal_entry je"
                                + " join m_loan_transaction t on t.id = je.loan_transaction_id"
                                + " join m_loan l on l.id = t.loan_id where l.account_no='QAPROOF-EXCESS' and t.amount=25 order by je.type_enum")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt("type_enum"));
            assertEquals(0, new BigDecimal("25.000000").compareTo(rows.getBigDecimal("amount")));
            assertTrue(rows.next());
            assertEquals(2, rows.getInt("type_enum"));
            assertEquals(0, new BigDecimal("25.000000").compareTo(rows.getBigDecimal("amount")));
        }
    }

    private static void removePreviousProof(final Connection connection) throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("delete je from acc_gl_journal_entry je"
                    + " join m_loan_transaction t on t.id = je.loan_transaction_id"
                    + " join m_loan l on l.id = t.loan_id where l.account_no like 'QAPROOF-%'");
            statement.executeUpdate("delete c from m_loan_charge c join m_loan l on l.id=c.loan_id where l.account_no like 'QAPROOF-%'");
            statement.executeUpdate("delete t from m_loan_transaction t join m_loan l on l.id=t.loan_id where l.account_no like 'QAPROOF-%'");
            statement.executeUpdate("delete s from m_loan_repayment_schedule s join m_loan l on l.id=s.loan_id where l.account_no like 'QAPROOF-%'");
            statement.executeUpdate("delete from m_loan where account_no like 'QAPROOF-%'");
            statement.executeUpdate("delete from m_client where account_no = 'QAPROOF'");
        }
    }

    private static long insertClient(final Connection connection) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into m_client (account_no, status_enum, office_id, display_name, firstname, lastname,"
                        + " activation_date, office_joining_date, submittedon_date, is_staff, legal_form_enum)"
                        + " values ('QAPROOF', 300, 1, 'QA Disposable Proof', 'QA', 'Disposable', '2026-01-01', '2026-01-01', '2026-01-01', 0, 1)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                return keys.getLong(1);
            }
        }
    }

    private static long insertLoan(final Connection connection, final long clientId, final String accountNo, final int status,
            final String principal, final String interestCancelled, final int installments) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into m_loan (account_no, client_id, product_id, loan_status_id, loan_type_enum, currency_code, currency_digits,"
                        + " principal_amount_proposed, principal_amount, approved_principal, net_disbursal_amount,"
                        + " interest_method_enum, term_frequency, term_period_frequency_enum, repay_every, repayment_period_frequency_enum,"
                        + " number_of_repayments, amortization_method_enum, submittedon_date, expected_disbursedon_date,"
                        + " disbursedon_date, expected_maturedon_date, interest_cancelled_derived)"
                        + " values (?, ?, 1, ?, 1, 'KES', 2, ?, ?, ?, ?, 1, ?, 2, 1, 2, ?, 1, '2026-01-01', '2026-01-01', '2026-01-01', '2026-03-01', ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, accountNo);
            statement.setLong(2, clientId);
            statement.setInt(3, status);
            statement.setBigDecimal(4, new BigDecimal(principal));
            statement.setBigDecimal(5, new BigDecimal(principal));
            statement.setBigDecimal(6, new BigDecimal(principal));
            statement.setBigDecimal(7, new BigDecimal(principal));
            statement.setInt(8, installments);
            statement.setInt(9, installments);
            statement.setBigDecimal(10, new BigDecimal(interestCancelled));
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                return keys.getLong(1);
            }
        }
    }

    private static void insertInstallment(final Connection connection, final long loanId, final LoanRepaymentScheduleInstallment installment)
            throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into m_loan_repayment_schedule (loan_id, fromdate, duedate, installment, principal_amount, interest_amount,"
                        + " principal_completed_derived, interest_completed_derived, interest_cancelled_derived, completed_derived,"
                        + " recalculated_interest_component) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)")) {
            statement.setLong(1, loanId);
            statement.setDate(2, Date.valueOf(installment.getFromDate()));
            statement.setDate(3, Date.valueOf(installment.getDueDate()));
            statement.setInt(4, installment.getInstallmentNumber());
            statement.setBigDecimal(5, installment.getPrincipal(KES).getAmount());
            statement.setBigDecimal(6, installment.getInterestCharged(KES).getAmount());
            statement.setBigDecimal(7, installment.getPrincipalCompleted(KES).getAmount());
            statement.setBigDecimal(8, installment.getInterestPaid(KES).getAmount());
            statement.setBigDecimal(9, installment.getInterestCancelled(KES).getAmount());
            statement.setBoolean(10, installment.isObligationsMet());
            statement.executeUpdate();
        }
    }

    private static long insertTransaction(final Connection connection, final long loanId, final int type, final boolean reversed,
            final LocalDate date, final String amount, final String principal, final String interest, final String overpayment,
            final Long originalId) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into m_loan_transaction (loan_id, office_id, is_reversed, transaction_type_enum, transaction_date, amount,"
                        + " principal_portion_derived, interest_portion_derived, overpayment_portion_derived, submitted_on_date,"
                        + " original_transaction_id, created_date) values (?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, loanId);
            statement.setBoolean(2, reversed);
            statement.setInt(3, type);
            statement.setDate(4, Date.valueOf(date));
            statement.setBigDecimal(5, new BigDecimal(amount));
            statement.setBigDecimal(6, new BigDecimal(principal));
            statement.setBigDecimal(7, new BigDecimal(interest));
            statement.setBigDecimal(8, new BigDecimal(overpayment));
            statement.setDate(9, Date.valueOf(date));
            if (originalId == null) {
                statement.setObject(10, null);
            } else {
                statement.setLong(10, originalId);
            }
            statement.setTimestamp(11, Timestamp.valueOf(LocalDateTime.of(2026, 1, 1, 10, 0)));
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertTrue(keys.next());
                return keys.getLong(1);
            }
        }
    }

    private static long glAccount(final Connection connection, final int financialAccountType) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "select gl_account_id from acc_product_mapping where product_id = 1 and product_type = 1"
                        + " and financial_account_type = ? and payment_type is null limit 1")) {
            statement.setInt(1, financialAccountType);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }

    private static void insertJournal(final Connection connection, final long accountId, final long transactionId, final long loanId,
            final int entryType, final String amount) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into acc_gl_journal_entry (account_id, office_id, currency_code, transaction_id, loan_transaction_id,"
                        + " entity_type_enum, entity_id, reversed, manual_entry, entry_date, type_enum, amount, createdby_id,"
                        + " lastmodifiedby_id, created_date, lastmodified_date) values (?, 1, 'KES', ?, ?, 1, ?, 0, 0, '2026-03-02', ?, ?,"
                        + " 1, 1, ?, ?)")) {
            statement.setLong(1, accountId);
            statement.setString(2, "QAPROOF-" + transactionId);
            statement.setLong(3, transactionId);
            statement.setLong(4, loanId);
            statement.setInt(5, entryType);
            statement.setBigDecimal(6, new BigDecimal(amount));
            final Timestamp now = Timestamp.valueOf(LocalDateTime.of(2026, 3, 2, 10, 0));
            statement.setTimestamp(7, now);
            statement.setTimestamp(8, now);
            statement.executeUpdate();
        }
    }

    private static LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due,
            final String principal, final String interest) {
        return new LoanRepaymentScheduleInstallment(null, number, from, due, new BigDecimal(principal), new BigDecimal(interest),
                BigDecimal.ZERO, BigDecimal.ZERO, false, null);
    }

    private Loan loan(final LoanTransaction... transactions) {
        final Loan loan = new Loan();
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getCurrency()).thenReturn(KES);
        when(detail.getPrincipal()).thenReturn(Money.of(KES, new BigDecimal("500000.00")));
        ReflectionTestUtils.setField(loan, "loanStatus", LoanStatus.ACTIVE.getValue());
        ReflectionTestUtils.setField(loan, "office", mock(Office.class));
        ReflectionTestUtils.setField(loan, "expectedDisbursementDate", DISBURSED_ON);
        ReflectionTestUtils.setField(loan, "actualDisbursementDate", DISBURSED_ON);
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", detail);
        ReflectionTestUtils.setField(loan, "summary", LoanSummary.create(BigDecimal.ZERO));
        ReflectionTestUtils.setField(loan, "repaymentScheduleInstallments",
                new ArrayList<>(List.of(installment(1, DISBURSED_ON, DUE_ON, "500000.00", "50000.00"))));
        ReflectionTestUtils.setField(loan, "loanTransactions", new ArrayList<>(List.of(transactions)));
        ReflectionTestUtils.setField(loan, "charges", Collections.emptySet());
        loan.setHelpers(new DefaultLoanLifecycleStateMachine(List.of(LoanStatus.values())), new LoanSummaryWrapper(),
                new LoanRepaymentScheduleTransactionProcessorFactory());
        for (final LoanTransaction transaction : transactions) {
            transaction.updateLoan(loan);
        }
        return loan;
    }

    private LoanTransaction transaction(final Long id, final LoanTransaction transaction) {
        ReflectionTestUtils.setField(transaction, "id", id);
        transaction.setCreatedDate(OffsetDateTime.of(2026, 1, 1, 10, 0, 0, 0, ZoneOffset.UTC));
        return transaction;
    }
}
