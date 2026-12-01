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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.util.List;
import org.apache.fineract.portfolio.creditdecision.data.CreditDecisionData.LogEntryData;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * Verifies the 16-parameter scoring engine response contract and Excel export (CGLT-883 / CGLT-884).
 */
class CreditDecisionEngineReplyContractTest {

    @Test
    void parsesAll16ParametersAndPreservesTimezoneOffset() {
        final String json = "{"
                + "\"decisionId\":\"dec_1001\","
                + "\"requestId\":\"req_1001\","
                + "\"loanId\":42,"
                + "\"decisionScenario\":\"REPEAT_LOAN\","
                + "\"trancheNumber\":2,"
                + "\"decision\":\"GO\","
                + "\"recommendedAction\":\"proceed\","
                + "\"failedRules\":[],"
                + "\"passedRules\":[{\"rule\":\"MIN_AGE\",\"evidence\":\"34 years\"}],"
                + "\"notApplicableRules\":[{\"rule\":\"GUARANTOR_CHECK\",\"reason\":\"Not required\"}],"
                + "\"deferredRules\":[],"
                + "\"failureReasons\":[],"
                + "\"missingFields\":[],"
                + "\"policyVersion\":\"policy-v2.4\","
                + "\"decisionTimestamp\":\"2026-11-30T10:15:30+03:00\","
                + "\"assessmentStatus\":\"COMPLETED\""
                + "}";

        final CreditDecisionEngineReply reply = CreditDecisionEngineReply.parse(json);

        assertTrue(reply.usable());
        assertEquals("dec_1001", reply.getDecisionId());
        assertEquals("req_1001", reply.getRequestId());
        assertEquals(42L, reply.getLoanId());
        assertEquals("REPEAT_LOAN", reply.getDecisionScenario());
        assertEquals(2, reply.getTrancheNumber());
        assertEquals("AUTO_APPROVE", reply.getDecision());
        assertEquals("proceed", reply.getRecommendedAction());
        assertEquals("2026-11-30", CreditDecisionEngineReply.decisionDateOf(reply.getDecisionTimestamp()));
        assertEquals("[]", reply.getFailedRulesJson());
        assertTrue(reply.getPassedRulesJson().contains("MIN_AGE"));
        assertTrue(reply.getNotApplicableRulesJson().contains("GUARANTOR_CHECK"));
        assertEquals("[]", reply.getDeferredRulesJson());
        assertEquals("[]", reply.getFailureReasonsJson());
        assertEquals("[]", reply.getMissingFieldsJson());
        assertEquals("policy-v2.4", reply.getPolicyVersion());
        assertEquals("2026-11-30T10:15:30+03:00", reply.getDecisionTimestamp());
        assertEquals("COMPLETED", reply.getAssessmentStatus());
    }

    @Test
    void incompleteResponseIsBlockedFromWorkflowHandoffWhilePreservingDetails() {
        final String json = "{"
                + "\"decisionId\":\"dec_1002\","
                + "\"requestId\":\"req_1002\","
                + "\"loanId\":99,"
                + "\"decisionScenario\":\"NEW_LOAN\","
                + "\"decision\":\"REVIEW\","
                + "\"recommendedAction\":\"COLLECT_MISSING_DATA\","
                + "\"missingFields\":[\"national_id\",\"crb_score\"],"
                + "\"failureReasons\":[\"Missing mandatory bureau fields\"],"
                + "\"policyVersion\":\"policy-v2.4\","
                + "\"decisionTimestamp\":\"2026-11-30T10:20:00Z\","
                + "\"assessmentStatus\":\"INCOMPLETE\""
                + "}";

        final CreditDecisionEngineReply reply = CreditDecisionEngineReply.parse(json);

        assertFalse(reply.usable());
        assertEquals("INCOMPLETE", reply.getAssessmentStatus());
        assertEquals("dec_1002", reply.getDecisionId());
        assertTrue(reply.getMissingFieldsJson().contains("national_id"));
        assertTrue(reply.getFailureReasonsJson().contains("Missing mandatory bureau fields"));
        assertNull(reply.getFailedRulesJson(), "Absent array must remain null to distinguish missing vs empty []");
    }

    @Test
    void aReplyWithoutAnAssessmentStatusIsNotTakenAsCompleted() {
        final String json = "{\"decisionId\":\"dec_1003\",\"requestId\":\"req_1003\",\"decision\":\"GO\","
                + "\"recommendedAction\":\"proceed\",\"decisionTimestamp\":\"2026-11-30T10:20:00Z\"}";

        final CreditDecisionEngineReply reply = CreditDecisionEngineReply.parse(json);

        assertFalse(reply.usable(), "a reply that does not say it completed must not be acted on");
        assertEquals(CreditDecisionEngineReply.STATUS_FAILED, reply.getAssessmentStatus());
        assertTrue(reply.getProblem().contains("assessmentStatus"));
    }

    @Test
    void decisionDateIsReadInTheEnginesOwnOffset() {
        assertEquals("2026-11-30", CreditDecisionEngineReply.decisionDateOf("2026-11-30T23:30:00-05:00"));
        assertEquals("2026-12-01", CreditDecisionEngineReply.decisionDateOf("2026-12-01T00:30:00+03:00"));
        assertEquals("2026-11-30", CreditDecisionEngineReply.decisionDateOf("2026-11-30T10:20:00"));
        assertNull(CreditDecisionEngineReply.decisionDateOf("30/11/2026"), "an unreadable timestamp gives no date");
        assertNull(CreditDecisionEngineReply.decisionDateOf(null));
    }

    @Test
    void exportsValidExcelWorkbookAndNeutralizesFormulas() throws Exception {
        final LogEntryData row = new LogEntryData();
        row.setId(7L);
        row.setDecisionId("dec_7");
        row.setRequestId("req_7");
        row.setLoanId(55L);
        row.setApplicationRef("=HYPERLINK(\"http://evil\")");
        row.setDecisionScenario("NEW_LOAN");
        row.setTrancheNumber(1);
        row.setDecision("AUTO_APPROVE");
        row.setRecommendedAction("AUTO_APPROVE_LOAN");
        row.setAssessmentStatus("COMPLETED");
        row.setWorkflowState("HANDED_OFF");
        row.setPolicyVersion("policy-v2.4");
        row.setDecisionTimestamp("2026-11-30T10:15:30+03:00");
        row.setPassedRulesJson("[{\"rule\":\"MIN_AGE\"}]");

        final byte[] bytes = new CreditDecisionLogExcelExporter().export(List.of(row));
        assertNotNull(bytes);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertEquals("Credit Decision Log", wb.getSheetAt(0).getSheetName());
            assertEquals("dec_7", wb.getSheetAt(0).getRow(1).getCell(1).getStringCellValue());
            assertTrue(wb.getSheetAt(0).getRow(1).getCell(4).getStringCellValue().startsWith("'="));
        }
    }
}
