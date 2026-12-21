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

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * Records a loan note and a transaction note whenever a replay reverses a payment and posts a replacement with a
 * different allocation.
 */
@Service
@RequiredArgsConstructor
public class LoanReplayNoteWriter {

    private static final int MAX_NOTE_LENGTH = 1000;

    private final NoteRepository noteRepository;
    private final PlatformSecurityContext context;

    public void record(final Loan loan, final ChangedTransactionDetail detail, final String trigger) {
        if (loan == null || detail == null || detail.getNewTransactionMappings().isEmpty()) {
            return;
        }
        final String action = triggerText(trigger);
        final String actor = actorName();
        final MonetaryCurrency currency = loan.getCurrency();
        final List<String> reallocated = new ArrayList<>();

        for (final Map.Entry<Long, LoanTransaction> entry : detail.getNewTransactionMappings().entrySet()) {
            final Long reversedId = entry.getKey();
            final LoanTransaction replacement = entry.getValue();
            if (reversedId == null || reversedId <= 0 || replacement == null) {
                continue;
            }
            final LoanTransaction reversed = findTransaction(loan, reversedId);
            if (reversed == null) {
                continue;
            }
            final String previousAllocation = allocation(reversed, currency);
            final String newAllocation = allocation(replacement, currency);
            final String replacementRef = replacement.getId() == null ? "unknown" : replacement.getId().toString();
            this.noteRepository.save(Note.loanTransactionNote(loan, reversed, fit("Reversed by replay. Trigger: " + action
                    + ". Performed by: " + actor + ". Previous allocation: " + previousAllocation + ". New allocation: " + newAllocation
                    + ". Replacement transaction: " + replacementRef + ".")));
            if (replacement.getId() != null) {
                this.noteRepository.save(Note.loanTransactionNote(loan, replacement, fit("Reallocated by replay. Trigger: " + action
                        + ". Performed by: " + actor + ". Replaces transaction: " + reversedId + ". Previous allocation: "
                        + previousAllocation + ". New allocation: " + newAllocation + ".")));
            }
            reallocated.add(reversedId + " -> " + replacementRef);
        }

        if (reallocated.isEmpty()) {
            return;
        }
        this.noteRepository.save(Note.loanNote(loan, fit("Replay triggered by " + action + ", performed by " + actor + ". Reallocated "
                + reallocated.size() + " transaction(s): " + String.join(", ", reallocated) + ".")));
    }

    private String triggerText(final String trigger) {
        final String action = StringUtils.defaultIfBlank(StringUtils.trimToNull(trigger), "unknown");
        final String jobName = ThreadLocalContextUtil.getJobName();
        final Date jobStartedAt = ThreadLocalContextUtil.getJobStartedAt();
        if (StringUtils.isBlank(jobName) || jobStartedAt == null) {
            return action;
        }
        final String started = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC).format(jobStartedAt.toInstant());
        return "job: " + jobName + ", started " + started + " UTC (" + action + ")";
    }

    private LoanTransaction findTransaction(final Loan loan, final Long transactionId) {
        if (loan.getLoanTransactions() == null) {
            return null;
        }
        for (final LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transactionId.equals(transaction.getId())) {
                return transaction;
            }
        }
        return null;
    }

    private String allocation(final LoanTransaction transaction, final MonetaryCurrency currency) {
        if (transaction == null || currency == null) {
            return "unknown";
        }
        return "principal " + amount(transaction.getPrincipalPortion(currency)) + ", interest "
                + amount(transaction.getInterestPortion(currency)) + ", fees " + amount(transaction.getFeeChargesPortion(currency))
                + ", penalties " + amount(transaction.getPenaltyChargesPortion(currency)) + ", overpayment "
                + amount(transaction.getOverPaymentPortion(currency));
    }

    private String amount(final Money money) {
        if (money == null || money.getAmount() == null) {
            return "0";
        }
        return money.getAmount().stripTrailingZeros().toPlainString();
    }

    private String actorName() {
        try {
            final AppUser user = this.context == null ? null : this.context.getAuthenticatedUserIfPresent();
            if (user == null) {
                return "unknown";
            }
            if (StringUtils.isNotBlank(user.getDisplayName())) {
                return user.getDisplayName();
            }
            if (StringUtils.isNotBlank(user.getUsername())) {
                return user.getUsername();
            }
        } catch (RuntimeException ignored) {
            return "unknown";
        }
        return "unknown";
    }

    private String fit(final String note) {
        if (StringUtils.isBlank(note)) {
            return "unknown";
        }
        if (note.length() <= MAX_NOTE_LENGTH) {
            return note;
        }
        return note.substring(0, MAX_NOTE_LENGTH - 3) + "...";
    }
}
