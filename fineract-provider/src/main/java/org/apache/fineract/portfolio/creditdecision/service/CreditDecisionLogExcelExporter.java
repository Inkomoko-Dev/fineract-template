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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogEntryData;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

/**
 * Generates an Excel (.xlsx) workbook of Credit Decision Log entries containing all 16 scoring-engine response
 * parameters plus CBS receipt and workflow handoff metadata (CGLT-883).
 */
@Component
public class CreditDecisionLogExcelExporter {

    private static final int MAX_CELL_CHARS = 32760;
    private static final String CUT_MARKER = " [cut: the cell holds more text than Excel allows; see the entry in the log]";


    private static final String[] HEADERS = { "Log ID", "Decision ID", "Request ID", "Loan ID", "Application Ref", "Customer Ref",
            "Decision Scenario", "Tranche Number", "Decision", "Recommended Action", "Assessment Status", "Workflow State",
            "Duplicate Conflict", "Policy Version", "Model Version", "Score", "Risk Tier", "Profile", "Profile Mode", "Decision Timestamp",
            "CBS Receipt Timestamp", "Failed Rules", "Passed Rules", "Not Applicable Rules", "Deferred Rules", "Failure Reasons",
            "Missing Fields", "Reason Codes", "Actor ID", "Actor" };

    public byte[] export(final List<LogEntryData> entries) {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            final Sheet sheet = workbook.createSheet("Credit Decision Log");
            final CellStyle headerStyle = workbook.createCellStyle();
            final Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);

            final Row headerRow = sheet.createRow(0);
            for (int c = 0; c < HEADERS.length; c++) {
                final Cell cell = headerRow.createCell(c);
                cell.setCellValue(HEADERS[c]);
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (final LogEntryData e : entries) {
                final Row row = sheet.createRow(rowIdx++);
                int c = 0;
                set(row, c++, e.getId());
                set(row, c++, e.getDecisionId());
                set(row, c++, e.getRequestId());
                set(row, c++, e.getLoanId());
                set(row, c++, e.getApplicationRef());
                set(row, c++, e.getCustomerRef());
                set(row, c++, e.getDecisionScenario());
                set(row, c++, e.getTrancheNumber());
                set(row, c++, e.getDecision());
                set(row, c++, e.getRecommendedAction());
                set(row, c++, e.getAssessmentStatus());
                set(row, c++, e.getWorkflowState());
                set(row, c++, e.isDuplicateConflict() ? "YES" : "NO");
                set(row, c++, e.getPolicyVersion());
                set(row, c++, e.getModelVersion());
                set(row, c++, e.getScore() == null ? null : e.getScore().toPlainString());
                set(row, c++, e.getRiskTier());
                set(row, c++, e.getProfileName() == null ? null
                        : e.getProfileName() + (e.getVersionNo() == null ? "" : " v" + e.getVersionNo()));
                set(row, c++, e.getMode());
                set(row, c++, e.getDecisionTimestamp());
                set(row, c++, e.getCreatedOn());
                set(row, c++, e.getFailedRulesJson());
                set(row, c++, e.getPassedRulesJson());
                set(row, c++, e.getNotApplicableRulesJson());
                set(row, c++, e.getDeferredRulesJson());
                set(row, c++, e.getFailureReasonsJson());
                set(row, c++, e.getMissingFieldsJson());
                set(row, c++, e.getReasonCodes());
                set(row, c++, e.getActorId());
                set(row, c++, e.getActorName());
                set(row, c++, e.getActorId());
                set(row, c++, e.getActorName());
            }

            workbook.write(out);
            return out.toByteArray();
        } catch (final IOException e) {
            throw new IllegalStateException("Failed to export Credit Decision Log to Excel", e);
        }
    }

    private static void set(final Row row, final int col, final Object value) {
        if (value == null) {
            return;
        }
        final String text = String.valueOf(value);
        // Guard against Excel formula injection and Excel's 32,767 char cell limit
        final String safe = (!text.isEmpty() && (text.charAt(0) == '=' || text.charAt(0) == '+' || text.charAt(0) == '-'
                || text.charAt(0) == '@')) ? "'" + text : text;
        // a cell cannot hold more than Excel's limit; a cut cell says so instead of looking complete
        row.createCell(col).setCellValue(safe.length() > MAX_CELL_CHARS
                ? safe.substring(0, MAX_CELL_CHARS - CUT_MARKER.length()) + CUT_MARKER : safe);

    }
}
