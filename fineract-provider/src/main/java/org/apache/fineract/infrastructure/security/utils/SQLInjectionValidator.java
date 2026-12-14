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
package org.apache.fineract.infrastructure.security.utils;

import java.util.StringTokenizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;

public final class SQLInjectionValidator {

    private SQLInjectionValidator() {

    }

    private static final String[] DDL_COMMANDS = { "create", "drop", "alter", "truncate", "comment", "sleep" };

    private static final String[] DML_COMMANDS = { "select", "insert", "update", "delete", "merge", "upsert", "call" };

    private static final String[] COMMENTS = { "--", "({", "/*", "#" };

    private static final String SQL_PATTERN = "[a-zA-Z_=,'!><.?\"`% ()0-9*\n\r\\-]*";

    private static final String REPORT_PARAMETER_PATTERN = "[a-zA-Z0-9_\\-.]*";

    private static final String REPORT_LISTING_PARAMETER = "${reportListing}";

    private static final String QUOTED_REPORT_NAMES_PATTERN = "'[^'\\\\]*'(,'[^'\\\\]*')*";

    public static void validateReportParameter(final String parameterKey, final String parameterValue) {
        if ("${paymentMfiCode}".equals(parameterKey)) {
            if (parameterValue != null && !parameterValue.matches("[A-Za-z0-9 _/-]{0,50}")) {
                throw new SQLInjectionException();
            }
            return;
        }
        validateSQLInput(parameterValue);
        if (StringUtils.isBlank(parameterValue)) {
            return;
        }
        final String allowedPattern = REPORT_LISTING_PARAMETER.equals(parameterKey) ? QUOTED_REPORT_NAMES_PATTERN
                : REPORT_PARAMETER_PATTERN;
        if (!Pattern.matches(allowedPattern, parameterValue)) {
            throw new SQLInjectionException();
        }
    }

    public static void validateSQLInput(final String sqlSearch) {
        if (StringUtils.isBlank(sqlSearch)) {
            return;
        }
        String lowerCaseSQL = sqlSearch.toLowerCase();
        for (String ddl : DDL_COMMANDS) {
            if (containsCommand(lowerCaseSQL, ddl)) {
                throw new SQLInjectionException();
            }
        }

        for (String dml : DML_COMMANDS) {
            if (containsCommand(lowerCaseSQL, dml)) {
                throw new SQLInjectionException();
            }
        }

        for (String comments : COMMENTS) {
            if (lowerCaseSQL.contains(comments)) {
                throw new SQLInjectionException();
            }
        }

        // Removing the space before and after '=' operator
        // String s = " \" OR 1 = 1"; For the cases like this
        boolean injectionFound = false;
        String inputSqlString = lowerCaseSQL;
        while (inputSqlString.indexOf(" =") > 0) { // Don't remove space before
                                                   // = operator
            inputSqlString = inputSqlString.replaceAll(" =", "=");
        }

        while (inputSqlString.indexOf("= ") > 0) { // Don't remove space after =
                                                   // operator
            inputSqlString = inputSqlString.replaceAll("= ", "=");
        }

        StringTokenizer tokenizer = new StringTokenizer(inputSqlString, " ");
        while (tokenizer.hasMoreTokens()) {
            String token = tokenizer.nextToken().trim();
            if (token.equals("'")) {
                if (tokenizer.hasMoreElements()) {
                    String nextToken = tokenizer.nextToken().trim();
                    if (!nextToken.equals("'")) {
                        injectionFound = true;
                        break;
                    }
                } else {
                    injectionFound = true;
                    break;
                }
            }
            if (token.equals("\"")) {
                if (tokenizer.hasMoreElements()) {
                    String nextToken = tokenizer.nextToken().trim();
                    if (!nextToken.equals("\"")) {
                        injectionFound = true;
                        break;
                    }
                } else {
                    injectionFound = true;
                    break;
                }
            } else if (token.indexOf('=') > 0) {
                StringTokenizer operatorToken = new StringTokenizer(token, "=");
                String operand = operatorToken.nextToken().trim();
                if (!operatorToken.hasMoreTokens()) {
                    injectionFound = true;
                    break;
                }
                String value = operatorToken.nextToken().trim();
                if (operand.equals(value)) {
                    injectionFound = true;
                    break;
                }
            }
        }
        if (injectionFound) {
            throw new SQLInjectionException();
        }

        Pattern pattern = Pattern.compile(SQL_PATTERN);
        Matcher matcher = pattern.matcher(sqlSearch);
        if (!matcher.matches()) {
            throw new SQLInjectionException();
        }
    }

    public static void validateAdhocQuery(final String sqlSearch) {
        if (StringUtils.isBlank(sqlSearch)) {
            return;
        }
        String lowerCaseSQL = sqlSearch.toLowerCase().trim();
        for (String ddl : DDL_COMMANDS) {
            if (lowerCaseSQL.startsWith(ddl)) {
                throw new SQLInjectionException();
            }
        }

        for (String comments : COMMENTS) {
            if (lowerCaseSQL.contains(comments)) {
                throw new SQLInjectionException();
            }
        }

        // Removing the space before and after '=' operator
        // String s = " \" OR 1 = 1"; For the cases like this
        boolean injectionFound = false;
        String inputSqlString = lowerCaseSQL;
        while (inputSqlString.indexOf(" =") > 0) { // Don't remove space before
                                                   // = operator
            inputSqlString = inputSqlString.replaceAll(" =", "=");
        }

        while (inputSqlString.indexOf("= ") > 0) { // Don't remove space after =
                                                   // operator
            inputSqlString = inputSqlString.replaceAll("= ", "=");
        }

        StringTokenizer tokenizer = new StringTokenizer(inputSqlString, " ");
        while (tokenizer.hasMoreTokens()) {
            String token = tokenizer.nextToken().trim();
            if (token.equals("'")) {
                if (tokenizer.hasMoreElements()) {
                    String nextToken = tokenizer.nextToken().trim();
                    if (!nextToken.equals("'")) {
                        injectionFound = true;
                        break;
                    }
                } else {
                    injectionFound = true;
                    break;
                }
            }
            if (token.equals("\"")) {
                if (tokenizer.hasMoreElements()) {
                    String nextToken = tokenizer.nextToken().trim();
                    if (!nextToken.equals("\"")) {
                        injectionFound = true;
                        break;
                    }
                } else {
                    injectionFound = true;
                    break;
                }
            } else if (token.indexOf('=') > 0) {
                StringTokenizer operatorToken = new StringTokenizer(token, "=");
                String operand = operatorToken.nextToken().trim();
                if (!operatorToken.hasMoreTokens()) {
                    injectionFound = true;
                    break;
                }
                String value = operatorToken.nextToken().trim();
                if (operand.equals(value)) {
                    injectionFound = true;
                    break;
                }
            }
        }
        if (injectionFound) {
            throw new SQLInjectionException();
        }

        Pattern pattern = Pattern.compile(SQL_PATTERN);
        Matcher matcher = pattern.matcher(sqlSearch);
        if (!matcher.matches()) {
            throw new SQLInjectionException();
        }
    }

    /**
     * Returns true if {@code command} appears as a whole word in {@code sql} (case-insensitive input already lowercased).
     * <p>
     * Uses word-boundary matching so that legitimate values containing command substrings (e.g. "callback" contains
     * "call", "selected" contains "select", "updates" contains "update") are not falsely rejected as SQL injection.
     */
    private static boolean containsCommand(final String sql, final String command) {
        final Pattern commandPattern = Pattern.compile("\\b" + Pattern.quote(command) + "\\b");
        return commandPattern.matcher(sql).find();
    }
}
