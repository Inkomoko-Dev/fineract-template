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
package org.apache.fineract.portfolio.loanaccount.bulkreschedule.service;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import javax.ws.rs.core.StreamingOutput;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepository;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.data.BulkRescheduleLoanPreviewDto;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleExecution.BulkRescheduleExecutionStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.domain.BulkRescheduleResult.BulkRescheduleResultStatus;
import org.apache.fineract.portfolio.loanaccount.bulkreschedule.repository.BulkRescheduleResultRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Streams the same result shape used by preview as a spreadsheet-safe CSV file. */
@Service
@RequiredArgsConstructor
public class BulkRescheduleResultExportService {

    private static final List<String> HEADERS = List.of("Loan ID", "Loan Account", "Client", "Office", "Product", "Loan Officer",
            "Loan Status", "Result", "Current Interest Rate", "New Interest Rate", "Current Outstanding", "New Outstanding",
            "Current Term", "New Term", "Next Installment", "Reschedule Reason", "Result Reason", "Entity", "Branch",
            "Interest Method", "Actor", "Timestamp", "Execution Actor", "Execution Timestamp", "Rollback Actor", "Rollback Timestamp",
            "Rollback Reason");

    private static final Set<BulkRescheduleExecutionStatus> BEFORE_EXECUTION = EnumSet.of(BulkRescheduleExecutionStatus.PREVIEWING,
            BulkRescheduleExecutionStatus.PREVIEW, BulkRescheduleExecutionStatus.PENDING_APPROVAL, BulkRescheduleExecutionStatus.APPROVED,
            BulkRescheduleExecutionStatus.REJECTED);

    private final BulkRescheduleResultRepository resultRepository;
    private final OfficeRepository officeRepository;

    @Transactional(readOnly = true)
    public StreamingOutput csv(final BulkRescheduleExecution execution) {
        final String entityName = resolveEntityName(execution.getOfficeId());
        final boolean beforeExecution = execution.getExecutionStartedAt() == null && BEFORE_EXECUTION.contains(execution.getStatus());
        return output -> {
            final BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
            writer.write('\ufeff');
            writeRow(writer, HEADERS);
            int pageNumber = 0;
            boolean hasMore;
            do {
                final var page = resultRepository.findPageByExecutionId(execution.getId(),
                        PageRequest.of(pageNumber, 500, Sort.by("id").ascending()));
                for (final BulkRescheduleResult result : page.getContent()) {
                    final BulkRescheduleLoanPreviewDto row = BulkRescheduleLoanPreviewDto.fromResult(result);
                    writeRow(writer, List.of(value(row.getLoanId()), value(row.getLoanAccountNumber()), value(row.getClientName()),
                            value(row.getOfficeName()), value(row.getLoanProductName()), value(row.getLoanOfficerName()),
                            value(row.getLoanStatus()), value(row.getStatus()), value(row.getCurrentInterestRate()),
                            value(row.getNewInterestRate()), value(row.getTotalOutstanding()), value(row.getNewTotalOutstanding()),
                            value(row.getCurrentTerm()), value(row.getNewTerm()), value(row.getNextScheduledInstallment()),
                            value(row.getRescheduleReason()), value(row.getResultReason()), value(entityName), value(row.getOfficeName()),
                            value(row.getInterestRateMethod()), value(result.getActorUsername()), value(timestamp(result, beforeExecution)),
                            value(result.getExecutionActorUsername()), value(result.getExecutionTimestamp()),
                            value(result.getRollbackActorUsername()), value(result.getRollbackTimestamp()), value(result.getRollbackReason())));
                }
                hasMore = page.hasNext();
                pageNumber++;
            } while (hasMore);
            writer.flush();
        };
    }

    private String resolveEntityName(final Long officeId) {
        if (officeId == null) {
            return null;
        }
        Office entity = officeRepository.findById(officeId).orElse(null);
        if (entity == null || entity.getParent() == null) {
            return null;
        }
        while (entity.getParent().getParent() != null) {
            entity = entity.getParent();
        }
        return entity.getName();
    }

    private LocalDateTime timestamp(final BulkRescheduleResult result, final boolean beforeExecution) {
        if (result.getActionTimestamp() != null) {
            return result.getActionTimestamp();
        }
        final BulkRescheduleResultStatus status = result.getStatus();
        if (status == BulkRescheduleResultStatus.EXCLUDED || (beforeExecution && (status == BulkRescheduleResultStatus.PREVIEW_MATCHED
                || status == BulkRescheduleResultStatus.FAILED || status == BulkRescheduleResultStatus.SKIPPED))) {
            return result.getCreatedAt();
        }
        return null;
    }

    private void writeRow(final BufferedWriter writer, final List<String> values) throws java.io.IOException {
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                writer.write(',');
            }
            writer.write(csvValue(values.get(index)));
        }
        writer.newLine();
    }

    private String value(final Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String csvValue(final String rawValue) {
        String value = rawValue == null ? "" : rawValue;
        if (!value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0) {
            value = "'" + value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
