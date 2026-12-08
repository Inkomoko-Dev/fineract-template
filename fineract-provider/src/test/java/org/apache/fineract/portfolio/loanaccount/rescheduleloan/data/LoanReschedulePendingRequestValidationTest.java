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
package org.apache.fineract.portfolio.loanaccount.rescheduleloan.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequestRepository;
import org.junit.jupiter.api.Test;

class LoanReschedulePendingRequestValidationTest {

    private final LoanRescheduleRequestRepository loanRescheduleRequestRepository = mock(LoanRescheduleRequestRepository.class);
    private final LoanRescheduleRequestDataValidator validator = new LoanRescheduleRequestDataValidator(new FromJsonHelper(),
            loanRescheduleRequestRepository);

    @Test
    void rejectsSecondCreateWhilePendingRequestExists() {
        when(loanRescheduleRequestRepository.findPendingForUpdate(eq(438152L), eq(LoanStatus.SUBMITTED_AND_PENDING_APPROVAL.getValue())))
                .thenReturn(List.of(mock(LoanRescheduleRequest.class)));

        final PlatformApiDataValidationException thrown = assertThrows(PlatformApiDataValidationException.class, this::validateCreate);
        final List<String> codes = thrown.getErrors().stream().map(error -> error.getUserMessageGlobalisationCode())
                .collect(Collectors.toList());
        assertTrue(codes.stream().anyMatch(code -> code != null && code.contains("pending.reschedule.request")),
                "expected pending-request error but got " + codes);
        assertEquals("This loan already has a reschedule request waiting for approval",
                thrown.getErrors().stream().filter(error -> error.getUserMessageGlobalisationCode().contains("pending.reschedule.request"))
                        .findFirst().orElseThrow().getDefaultUserMessage());
    }

    @Test
    void rejectsNoChangeWithReadableMessage() {
        final PlatformApiDataValidationException thrown = assertThrows(PlatformApiDataValidationException.class, () -> validateCreate(""));
        assertTrue(thrown.getErrors().stream().anyMatch(error -> error.getUserMessageGlobalisationCode()
                .endsWith("loan.reschedule.no.change.selected") && "Select at least one change to reschedule".equals(error.getDefaultUserMessage())));
    }

    @Test
    void rejectsNullChangeWithReadableMessage() {
        final PlatformApiDataValidationException thrown = assertThrows(PlatformApiDataValidationException.class,
                () -> validateCreate("\"newInterestRate\":null,"));
        assertTrue(thrown.getErrors().stream().anyMatch(error -> error.getUserMessageGlobalisationCode()
                .endsWith("loan.reschedule.no.change.selected")));
    }

    @Test
    void rejectsAlreadyApprovedRequestWithReadableMessage() {
        assertApprovalRejected(LoanStatus.APPROVED, "This reschedule request has already been approved");
    }

    @Test
    void rolledBackRequestHasTerminalStatusAndCannotBeApproved() {
        final LoanRescheduleRequestStatusEnumData status = LoanRescheduleRequestEnumerations
                .status(LoanStatus.UNDO_LOAN_RESCHEDULE.getValue());

        assertEquals(800L, status.id().longValue());
        assertEquals("Rolled Back", status.value());
        assertTrue(status.isRolledBack());
        assertFalse(status.isPendingApproval());
        assertFalse(status.isApproved());
        assertApprovalRejected(LoanStatus.UNDO_LOAN_RESCHEDULE, "This reschedule request has been rolled back");
    }

    private void assertApprovalRejected(final LoanStatus status, final String message) {
        final LoanRescheduleRequest request = mock(LoanRescheduleRequest.class);
        when(request.getStatusEnum()).thenReturn(status.getValue());
        when(request.getSubmittedOnDate()).thenReturn(LocalDate.of(2026, 11, 19));
        final String json = "{\"approvedOnDate\":\"19 November 2026\",\"dateFormat\":\"dd MMMM yyyy\",\"locale\":\"en\"}";
        final JsonCommand command = JsonCommand.from(json, JsonParser.parseString(json), new FromJsonHelper(), null, null, null, null, null,
                null, null, null, null, null, null, null);
        final PlatformApiDataValidationException thrown = assertThrows(PlatformApiDataValidationException.class,
                () -> validator.validateForApproveAction(command, request));
        assertTrue(thrown.getErrors().stream().anyMatch(error -> error.getUserMessageGlobalisationCode()
                .endsWith("request.is.not.in.submitted.and.pending.state") && message.equals(error.getDefaultUserMessage())));
    }

    private void validateCreate() {
        validateCreate("\"newInterestRate\":\"10\",");
    }

    private void validateCreate(final String changes) {
        final String json = "{\"submittedOnDate\":\"19 November 2026\",\"rescheduleFromDate\":\"01 July 2026\",\"rescheduleReasonId\":693,"
                + "\"overdueChargeHandling\":{\"id\":1326,\"name\":\"Ignore Charges\"}," + changes
                + "\"loanId\":\"438152\",\"dateFormat\":\"dd MMMM yyyy\",\"locale\":\"en\"}";
        final JsonCommand command = JsonCommand.from(json, JsonParser.parseString(json), new FromJsonHelper(), null, null, null, null, null,
                null, null, null, null, null, null, null);
        this.validator.validateForCreateAction(command, loan());
    }

    private Loan loan() {
        final Loan loan = mock(Loan.class);
        when(loan.status()).thenReturn(LoanStatus.ACTIVE);
        when(loan.getId()).thenReturn(438152L);
        when(loan.getDisbursementDate()).thenReturn(LocalDate.of(2025, 12, 1));
        final LoanRepaymentScheduleInstallment installment = new LoanRepaymentScheduleInstallment(loan, 7, LocalDate.of(2026, 6, 1),
                LocalDate.of(2026, 7, 1), new BigDecimal("70000"), new BigDecimal("5833.33"), BigDecimal.ZERO, BigDecimal.ZERO, false,
                new HashSet<>());
        when(loan.getRepaymentScheduleInstallment(any(LocalDate.class))).thenReturn(installment);
        when(loan.getLoanCharges()).thenReturn(new ArrayList<>());
        when(loan.getTotal_extensions()).thenReturn(null);
        return loan;
    }
}
