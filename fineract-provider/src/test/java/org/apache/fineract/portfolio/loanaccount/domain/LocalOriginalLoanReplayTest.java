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

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.common.base.Splitter;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.accounting.journalentry.service.JournalEntryWritePlatformService;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenantConnection;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.domain.AppUserRepository;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrency;
import org.apache.fineract.organisation.monetary.domain.ApplicationCurrencyRepository;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.service.LoanAssembler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.apache.fineract.infrastructure.core.boot.AbstractApplicationConfiguration;

/**
 * Replays the original interest-rule loans on this local database with the current allocation code. Gated so a normal
 * suite does not touch those loans. Prints loan ids and cancelled-interest totals only.
 */
@SpringBootTest(classes = LocalOriginalLoanReplayTest.ReplayConfiguration.class, webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "spring.liquibase.enabled=false",
        "fineract.mode.batch-manager-enabled=false", "fineract.mode.batch-worker-enabled=false", "fineract.mode.batch-enabled=false",
        "server.port=0" })
// Skipped before Spring starts unless FINERACT_LOCAL_REPLAY=1: the context needs a live tenant database.
@EnabledIfEnvironmentVariable(named = "FINERACT_LOCAL_REPLAY", matches = "1")
public class LocalOriginalLoanReplayTest {

    @SpringBootConfiguration
    public static class ReplayConfiguration extends AbstractApplicationConfiguration {}

    static {
        System.setProperty("spring.liquibase.enabled", "false");
        System.setProperty("fineract.mode.batch-manager-enabled", "false");
        System.setProperty("fineract.mode.batch-worker-enabled", "false");
        System.setProperty("fineract.mode.batch-enabled", "false");
        System.setProperty("FINERACT_HIKARI_JDBC_URL",
                "jdbc:mysql://localhost:3307/fineract_tenants?allowPublicKeyRetrieval=true&useSSL=false");
        System.setProperty("FINERACT_HIKARI_PASSWORD", "mysql");
        System.setProperty("FINERACT_DEFAULT_TENANTDB_PORT", "3307");
        System.setProperty("FINERACT_DEFAULT_TENANTDB_HOSTNAME", "localhost");
    }

    @Autowired
    @Qualifier("hikariTenantDataSource")
    private DataSource tenantStore;

    @Autowired
    private AppUserRepository appUserRepository;

    @Autowired
    private LoanAssembler loanAssembler;

    @Autowired
    private LoanRepositoryWrapper loanRepositoryWrapper;

    @Autowired
    private LoanTransactionRepository loanTransactionRepository;

    @Autowired
    private AccountTransfersWritePlatformService accountTransfersWritePlatformService;

    @Autowired
    private ApplicationCurrencyRepository applicationCurrencyRepository;

    @Autowired
    private JournalEntryWritePlatformService journalEntryWritePlatformService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    public void replayConfiguredLoansOnThisDatabase() {
        assumeTrue("1".equals(System.getenv("FINERACT_LOCAL_REPLAY")), "replay is off unless FINERACT_LOCAL_REPLAY=1");
        final String configured = System.getenv("FINERACT_REPLAY_LOAN_IDS");
        assumeTrue(configured != null && !configured.isBlank(), "no loan ids configured");

        final FineractPlatformTenant tenant = loadDefaultTenant();
        System.out.println("TENANT schema=" + tenant.getConnection().getSchemaName() + " port="
                + tenant.getConnection().getSchemaServerPort() + " maxActive=" + tenant.getConnection().getMaxActive());
        ThreadLocalContextUtil.setTenant(tenant);
        final HashMap<BusinessDateType, LocalDate> dates = new HashMap<>();
        final LocalDate today = LocalDate.now(ZoneOffset.UTC);
        dates.put(BusinessDateType.BUSINESS_DATE, today);
        dates.put(BusinessDateType.COB_DATE, today);
        ThreadLocalContextUtil.setBusinessDates(dates);
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        final TransactionTemplate template = new TransactionTemplate(this.transactionManager);
        final AppUser user = template.execute(status -> {
            final AppUser loaded = this.appUserRepository.findById(1L)
                    .orElseThrow(() -> new IllegalStateException("local user 1 is missing"));
            loaded.getAuthorities().size();
            return loaded;
        });
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, "local", user.getAuthorities()));
        for (final String token : Splitter.on(',').trimResults().omitEmptyStrings().split(configured)) {
            final Long loanId = Long.valueOf(token.trim());
            template.executeWithoutResult(status -> replayOne(loanId));
        }
    }

    private FineractPlatformTenant loadDefaultTenant() {
        final String url = ((HikariDataSource) this.tenantStore).getJdbcUrl();
        System.out.println("TENANT STORE url=" + url);
        final JdbcTemplate jdbc = new JdbcTemplate(this.tenantStore);
        return jdbc.queryForObject(
                "select t.id, t.identifier, t.name, t.timezone_id, ts.id connection_id, ts.schema_name, ts.schema_server, "
                        + "ts.schema_server_port, ts.schema_connection_parameters, ts.schema_username, ts.schema_password, ts.auto_update, "
                        + "ts.pool_initial_size, ts.pool_validation_interval, ts.pool_remove_abandoned, ts.pool_remove_abandoned_timeout, "
                        + "ts.pool_log_abandoned, ts.pool_abandon_when_percentage_full, ts.pool_test_on_borrow, ts.pool_max_active, "
                        + "ts.pool_min_idle, ts.pool_max_idle, ts.pool_suspect_timeout, ts.pool_time_between_eviction_runs_millis, "
                        + "ts.pool_min_evictable_idle_time_millis, ts.deadlock_max_retries, ts.deadlock_max_retry_interval "
                        + "from tenants t join tenant_server_connections ts on t.oltp_id = ts.id where t.identifier = 'default'",
                (rs, rowNum) -> {
                    final FineractPlatformTenantConnection connection = new FineractPlatformTenantConnection(rs.getLong("connection_id"),
                            rs.getString("schema_name"), rs.getString("schema_server"), rs.getString("schema_server_port"),
                            rs.getString("schema_connection_parameters"), rs.getString("schema_username"), rs.getString("schema_password"),
                            rs.getBoolean("auto_update"), rs.getInt("pool_initial_size"), rs.getLong("pool_validation_interval"),
                            rs.getBoolean("pool_remove_abandoned"), rs.getInt("pool_remove_abandoned_timeout"),
                            rs.getBoolean("pool_log_abandoned"), rs.getInt("pool_abandon_when_percentage_full"), rs.getInt("pool_max_active"),
                            rs.getInt("pool_min_idle"), rs.getInt("pool_max_idle"), rs.getInt("pool_suspect_timeout"),
                            rs.getInt("pool_time_between_eviction_runs_millis"), rs.getInt("pool_min_evictable_idle_time_millis"),
                            rs.getInt("deadlock_max_retries"), rs.getInt("deadlock_max_retry_interval"), rs.getBoolean("pool_test_on_borrow"),
                            null, null, null, null, null, null);
                    return new FineractPlatformTenant(rs.getLong("id"), rs.getString("identifier"), rs.getString("name"),
                            rs.getString("timezone_id"), connection);
                });
    }

    private void replayOne(final Long loanId) {
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        final List<Long> existingTransactionIds = new ArrayList<>(loan.findExistingTransactionIds());
        final List<Long> existingReversedTransactionIds = new ArrayList<>(loan.findExistingReversedTransactionIds());
        final ChangedTransactionDetail changed = loan.reprocessTransactions();
        if (changed != null && changed.getNewTransactionMappings() != null) {
            for (final Map.Entry<Long, LoanTransaction> entry : changed.getNewTransactionMappings().entrySet()) {
                this.loanTransactionRepository.save(entry.getValue());
                loan.addLoanTransaction(entry.getValue());
                this.accountTransfersWritePlatformService.updateLoanTransaction(entry.getKey(), entry.getValue());
            }
        }
        if (loan.status().isClosedObligationsMet() && loan.getLoanSummary().getTotalOutstanding(loan.getCurrency()).isGreaterThanZero()) {
            try {
                final java.lang.reflect.Field statusField = Loan.class.getDeclaredField("loanStatus");
                statusField.setAccessible(true);
                statusField.set(loan, LoanStatus.ACTIVE.getValue());
                final java.lang.reflect.Field closedOn = Loan.class.getDeclaredField("closedOnDate");
                closedOn.setAccessible(true);
                closedOn.set(loan, null);
            } catch (final ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        this.loanRepositoryWrapper.saveAndFlush(loan);
        final ApplicationCurrency currency = this.applicationCurrencyRepository.findOneByCode(loan.getCurrencyCode());
        if (currency == null) {
            throw new IllegalStateException("No application currency for loan " + loanId);
        }
        this.journalEntryWritePlatformService.createJournalEntriesForLoan(loan.deriveAccountingBridgeData(currency.toData(),
                existingTransactionIds, existingReversedTransactionIds, false));

        BigDecimal cancelled = BigDecimal.ZERO;
        int openMemos = 0;
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            if (installment.getInterestCancelled() != null) {
                cancelled = cancelled.add(installment.getInterestCancelled());
            }
        }
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isNotReversed() && transaction.getTypeOf() != null && transaction.getTypeOf().isFutureInterestCancellation()) {
                openMemos++;
            }
        }
        System.out.println("REPLAY loanId=" + loanId + " status=" + loan.getLoanStatus() + " interestCancelled=" + cancelled
                + " openFutureInterestMemos=" + openMemos);
    }
}
