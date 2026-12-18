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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * CGLT-797: the data correction for zero-amount interest waivers touches financial records, so its guards are pinned
 * here. It was also applied by Liquibase to a copy of production data and checked against a recalculation.
 */
class ZeroAmountInterestWaiverChangelogTest {

    private static final Path CHANGELOG = Path
            .of("src/main/resources/db/changelog/tenant/custom-changelog/CGLT-797_clear_zero_amount_interest_waivers.xml");

    private static Element changeSet;
    private static String forward;
    private static String rollback;

    @BeforeAll
    static void load() throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        final Document document = factory.newDocumentBuilder().parse(Files.newInputStream(CHANGELOG));
        changeSet = (Element) document.getElementsByTagName("changeSet").item(0);
        final Element rollbackElement = (Element) changeSet.getElementsByTagName("rollback").item(0);
        rollback = normalise(rollbackElement.getTextContent());
        forward = normalise(changeSet.getElementsByTagName("sql").item(0).getTextContent());
    }

    @Test
    @DisplayName("runs once, on MySQL/MariaDB only")
    void runsOnceOnMysql() {
        assertEquals("CGLT-797-1", changeSet.getAttribute("id"));
        assertEquals("mysql,mariadb", changeSet.getAttribute("dbms"));
        assertFalse(Boolean.parseBoolean(changeSet.getAttribute("runOnChange")), "a data correction must not re-run on edit");
    }

    @Test
    @DisplayName("selects only live zero-amount interest waivers that carry interest and never reached the GL or the schedule")
    void selectsOnlyNeverAppliedZeroAmountWaivers() {
        final String select = between(forward, "insert ignore into m_cglt797_zero_waiver_correction", "update m_loan_transaction");
        assertTrue(select.contains("t.transaction_type_enum = 4"), "interest waivers only");
        assertTrue(select.contains("t.is_reversed = 0"), "live transactions only");
        assertTrue(select.contains("t.amount = 0"), "zero-amount waivers only");
        assertTrue(select.contains("t.interest_portion_derived > 0"), "only records that carry interest");
        assertTrue(select.contains("not exists (select 1 from acc_gl_journal_entry je where je.loan_transaction_id = t.id)"),
                "a waiver that posted to the GL must keep its interest so its reversal can undo it");
        assertTrue(select.contains("not exists (select 1 from m_loan_transaction_repayment_schedule_mapping m"),
                "a waiver that reached the schedule must keep its interest");
    }

    @Test
    @DisplayName("backs up before it changes anything, and changes only the interest portion")
    void backsUpThenClearsOnlyTheInterestPortion() {
        assertTrue(forward.indexOf("insert ignore into m_cglt797_zero_waiver_correction") < forward.indexOf("update m_loan_transaction"),
                "the backup must be written before the update");
        final String update = forward.substring(forward.indexOf("update m_loan_transaction"));
        assertTrue(update.contains("join m_cglt797_zero_waiver_correction c on c.loan_transaction_id = t.id"),
                "the update must be limited to the backed-up rows");
        assertTrue(update.contains("set t.interest_portion_derived = null"));
        assertTrue(update.contains("t.amount = 0"));
        assertTrue(update.contains("t.interest_portion_derived = c.interest_portion_before"),
                "a row changed since the backup must be left alone");
        final String setClause = between(update, " set ", " where ");
        assertEquals("set t.interest_portion_derived = null, t.last_modified_on_utc = utc_timestamp()", setClause.trim(),
                "only the interest portion (and its audit timestamp) may change; the never-applied amount stays on the record");
    }

    @Test
    @DisplayName("rollback restores the original interest from the backup")
    void rollbackRestoresFromTheBackup() {
        assertTrue(rollback.contains("set t.interest_portion_derived = c.interest_portion_before"));
        assertTrue(rollback.contains("t.interest_portion_derived is null"), "rollback must not overwrite a later change");
        assertTrue(rollback.indexOf("update m_loan_transaction") < rollback.indexOf("drop table m_cglt797_zero_waiver_correction"),
                "restore before dropping the backup");
    }

    private static String between(final String text, final String start, final String end) {
        final int from = text.indexOf(start);
        assertTrue(from >= 0, "missing: " + start);
        final int to = text.indexOf(end, from);
        return text.substring(from, to < 0 ? text.length() : to);
    }

    private static String normalise(final String sql) {
        return sql.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT).trim();
    }
}
