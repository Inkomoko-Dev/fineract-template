--
-- Licensed to the Apache Software Foundation (ASF) under one
-- or more contributor license agreements. See the NOTICE file
-- distributed with this work for additional information
-- regarding copyright ownership. The ASF licenses this file
-- to you under the Apache License, Version 2.0 (the
-- "License"); you may not use this file except in compliance
-- with the License. You may obtain a copy of the License at
--
-- http://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing,
-- software distributed under the License is distributed on an
-- "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
-- KIND, either express or implied. See the License for the
-- specific language governing permissions and limitations
-- under the License.
--

CREATE TABLE stretchy_report (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, report_name VARCHAR(100) NOT NULL UNIQUE, report_type VARCHAR(20), report_subtype VARCHAR(20),
    report_category VARCHAR(45), report_sql LONGTEXT, description TEXT, core_report TINYINT, use_report TINYINT, self_service_user_report TINYINT,
    report_count_sql LONGTEXT
);
CREATE TABLE stretchy_parameter (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, parameter_name VARCHAR(45) NOT NULL UNIQUE, parameter_variable VARCHAR(45), parameter_label VARCHAR(45),
    parameter_displayType VARCHAR(45), parameter_FormatType VARCHAR(10), parameter_default VARCHAR(45), selectAll VARCHAR(1), parameter_sql TEXT
);
CREATE TABLE stretchy_report_parameter (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, report_id BIGINT NOT NULL, parameter_id BIGINT NOT NULL, report_parameter_name VARCHAR(45)
);
CREATE TABLE m_permission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, `grouping` VARCHAR(45), code VARCHAR(100) NOT NULL UNIQUE, entity_name VARCHAR(100),
    action_name VARCHAR(100), can_maker_checker TINYINT
);
CREATE TABLE m_role (id BIGINT PRIMARY KEY, name VARCHAR(100) NOT NULL UNIQUE);
CREATE TABLE m_role_permission (role_id BIGINT NOT NULL, permission_id BIGINT NOT NULL, PRIMARY KEY (role_id, permission_id));
CREATE TABLE sms_campaign (id BIGINT PRIMARY KEY, report_id BIGINT);
CREATE TABLE whatsapp_campaign (id BIGINT PRIMARY KEY, report_id BIGINT);

CREATE TABLE m_office (id BIGINT PRIMARY KEY, hierarchy VARCHAR(100), name VARCHAR(100));
CREATE TABLE m_client (id BIGINT PRIMARY KEY, office_id BIGINT, display_name VARCHAR(100));
CREATE TABLE m_group (id BIGINT PRIMARY KEY, office_id BIGINT, display_name VARCHAR(100));
CREATE TABLE m_product_loan (id BIGINT PRIMARY KEY, name VARCHAR(100), accounting_type SMALLINT);
CREATE TABLE acc_gl_account (id BIGINT PRIMARY KEY, name VARCHAR(100), gl_code VARCHAR(45));
CREATE TABLE acc_product_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, gl_account_id BIGINT, product_id BIGINT, product_type SMALLINT, charge_id BIGINT, financial_account_type SMALLINT
);
CREATE TABLE m_loan (
    id BIGINT PRIMARY KEY, account_no VARCHAR(20), client_id BIGINT, group_id BIGINT, office_id BIGINT, product_id BIGINT, currency_code VARCHAR(3),
    disbursedon_date DATE, closedon_date DATE, loan_status_id SMALLINT, total_overpaid_derived DECIMAL(19, 6)
);
CREATE TABLE m_payment_type (id BIGINT PRIMARY KEY, value VARCHAR(100));
CREATE TABLE m_payment_detail (id BIGINT PRIMARY KEY, payment_type_id BIGINT, receipt_number VARCHAR(50));
CREATE TABLE m_loan_transaction (
    id BIGINT PRIMARY KEY, loan_id BIGINT, transaction_type_enum SMALLINT, transaction_date DATE, amount DECIMAL(19, 6), is_reversed TINYINT,
    principal_portion_derived DECIMAL(19, 6), interest_portion_derived DECIMAL(19, 6), fee_charges_portion_derived DECIMAL(19, 6),
    penalty_charges_portion_derived DECIMAL(19, 6), payment_detail_id BIGINT, original_transaction_id BIGINT
);
CREATE TABLE m_loan_charge (
    id BIGINT PRIMARY KEY, loan_id BIGINT, is_penalty TINYINT, is_active TINYINT, due_for_collection_as_of_date DATE, amount DECIMAL(19, 6)
);
CREATE TABLE m_loan_charge_paid_by (id BIGINT PRIMARY KEY, loan_transaction_id BIGINT, loan_charge_id BIGINT, amount DECIMAL(19, 6));
CREATE TABLE acc_gl_journal_entry (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, account_id BIGINT, office_id BIGINT, currency_code VARCHAR(3), transaction_id VARCHAR(50),
    loan_transaction_id BIGINT, reversed TINYINT, entry_date DATE, type_enum SMALLINT, amount DECIMAL(19, 6)
);

INSERT INTO stretchy_parameter (parameter_name, parameter_variable, parameter_label, parameter_displayType, parameter_FormatType, parameter_default)
VALUES ('asOnDate', 'asOn', 'As On', 'date', 'date', 'today'), ('startDateSelect', 'startDate', 'Start Date', 'date', 'date', 'today'),
    ('endDateSelect', 'endDate', 'End Date', 'date', 'date', 'today'), ('OfficeIdSelectOne', 'officeId', 'Office', 'select', 'number', '0'),
    ('currencyIdSelectAll', 'currencyId', 'Currency', 'select', 'number', '0'),
    ('loanProductIdSelectAll', 'loanProductId', 'Product', 'select', 'number', '0');

INSERT INTO m_role VALUES (1, 'Super user'), (12, 'Finance Role'), (30, 'CBS-Admin'), (40, 'Branch Viewer'), (41, 'Exceptions Reviewer'),
    (42, 'Loan Officer');

INSERT INTO m_office VALUES (1, '.', 'Head Office'), (2, '.2.', 'Kenya'), (3, '.3.', 'Rwanda');
INSERT INTO m_client VALUES (1, 2, 'Alpha Traders'), (2, 3, 'Beta Cooperative'), (3, 2, 'Gamma Stores'), (4, 2, 'Delta Kiosk');
INSERT INTO m_product_loan VALUES (1, 'Accrual KES', 3), (2, 'Accrual RWF', 3), (3, 'Cash KES', 2);
INSERT INTO acc_gl_account VALUES (1, 'Cash', '1000-01'), (2, 'Interest and Penalty Receivable KE', '1161-01'),
    (3, 'Interest Receivable RW', '1161-02'), (4, 'Penalty Receivable RW', '1162-02'), (5, 'Interest Income', '4070-01'),
    (6, 'Fee and Penalty Income', '4120-01'), (7, 'Loans Written Off', '5100-01'), (8, 'Loan Portfolio', '1300-01'), (9, 'Goodwill', '5200-01');
INSERT INTO acc_product_mapping (gl_account_id, product_id, product_type, charge_id, financial_account_type) VALUES
    (1, 1, 1, NULL, 1), (8, 1, 1, NULL, 2), (5, 1, 1, NULL, 3), (6, 1, 1, NULL, 4), (6, 1, 1, NULL, 5), (7, 1, 1, NULL, 6),
    (2, 1, 1, NULL, 7), (2, 1, 1, NULL, 8), (2, 1, 1, NULL, 9), (9, 1, 1, NULL, 13),
    (1, 2, 1, NULL, 1), (8, 2, 1, NULL, 2), (5, 2, 1, NULL, 3), (6, 2, 1, NULL, 4), (6, 2, 1, NULL, 5), (7, 2, 1, NULL, 6),
    (3, 2, 1, NULL, 7), (3, 2, 1, NULL, 8), (4, 2, 1, NULL, 9), (9, 2, 1, NULL, 13),
    (1, 3, 1, NULL, 1), (8, 3, 1, NULL, 2), (5, 3, 1, NULL, 3), (6, 3, 1, NULL, 4), (6, 3, 1, NULL, 5), (7, 3, 1, NULL, 6);

INSERT INTO m_loan VALUES (11, '000000011', 1, NULL, 2, 1, 'KES', '2024-12-01', NULL, 300, 0),
    (12, '000000012', 2, NULL, 3, 2, 'RWF', '2024-12-01', NULL, 300, 0), (13, '000000013', 3, NULL, 2, 1, 'KES', '2025-01-10', NULL, 300, 0),
    (14, '000000014', 4, NULL, 2, 3, 'KES', '2025-01-05', NULL, 300, 0);
INSERT INTO m_payment_type VALUES (1, 'M-Pesa'), (2, 'Bank Transfer');
INSERT INTO m_payment_detail VALUES (103, 1, 'MP-103'), (104, 1, 'MP-104'), (122, 2, 'BT-122'), (123, 2, 'BT-123'), (141, 2, 'BT-141'),
    (142, 1, 'MP-142');
INSERT INTO m_loan_charge VALUES (1101, 11, 1, 1, '2025-01-31', 33.333), (1201, 12, 1, 1, '2025-01-31', 40);

INSERT INTO m_loan_transaction VALUES
    (101, 11, 10, '2024-12-31', 100, 0, NULL, 100, NULL, NULL, NULL, NULL),
    (102, 11, 10, '2025-01-31', 133.337, 0, NULL, 100.004, NULL, 33.333, NULL, NULL),
    (103, 11, 2, '2025-02-05', 500, 0, 366.667, 100, 0, 33.333, 103, NULL),
    (104, 11, 2, '2025-02-10', 50, 1, 0, 50, 0, 0, 104, NULL),
    (105, 11, 10, '2025-02-28', 120.004, 0, NULL, 120.004, NULL, NULL, NULL, NULL),
    (106, 11, 4, '2025-03-05', 20, 0, NULL, 20, NULL, NULL, NULL, NULL),
    (107, 11, 6, '2025-03-10', 333.333, 1, 133.333, 200, 0, 0, NULL, NULL),
    (108, 11, 33, '2025-03-12', 333.333, 0, 133.333, 200, 0, 0, NULL, 107),
    (121, 12, 10, '2025-01-31', 340, 0, NULL, 300, NULL, 40, NULL, NULL),
    (122, 12, 21, '2025-02-15', 250, 0, 200, 50, 0, 0, 122, NULL),
    (123, 12, 22, '2025-02-20', 140, 0, 100, 30, 0, 10, 123, NULL),
    (124, 12, 23, '2025-03-01', 20, 0, 0, 20, 0, 0, NULL, NULL),
    (131, 13, 9, '2025-02-01', 166.44, 0, NULL, NULL, NULL, 166.44, NULL, NULL),
    (141, 14, 2, '2025-02-12', 245, 0, 200, 40, 0, 5, 141, NULL),
    (142, 14, 2, '2025-03-15', 25, 1, 0, 25, 0, 0, 142, NULL);

INSERT INTO acc_gl_journal_entry (account_id, office_id, currency_code, transaction_id, loan_transaction_id, reversed, entry_date, type_enum, amount)
VALUES
    (2, 2, 'KES', 'L101', 101, 0, '2024-12-31', 2, 100), (5, 2, 'KES', 'L101', 101, 0, '2024-12-31', 1, 100),
    (2, 2, 'KES', 'L102', 102, 0, '2025-01-31', 2, 100), (2, 2, 'KES', 'L102', 102, 0, '2025-01-31', 2, 33.33),
    (5, 2, 'KES', 'L102', 102, 0, '2025-01-31', 1, 100), (6, 2, 'KES', 'L102', 102, 0, '2025-01-31', 1, 33.33),
    (1, 2, 'KES', 'L103', 103, 0, '2025-02-05', 2, 500), (8, 2, 'KES', 'L103', 103, 0, '2025-02-05', 1, 366.67),
    (2, 2, 'KES', 'L103', 103, 0, '2025-02-05', 1, 100), (2, 2, 'KES', 'L103', 103, 0, '2025-02-05', 1, 33.33),
    (1, 2, 'KES', 'L104', 104, 1, '2025-02-10', 2, 50), (2, 2, 'KES', 'L104', 104, 1, '2025-02-10', 1, 50),
    (1, 2, 'KES', 'R104', 104, 1, '2025-02-10', 1, 50), (2, 2, 'KES', 'R104', 104, 1, '2025-02-10', 2, 50),
    (2, 2, 'KES', 'L105', 105, 0, '2025-02-28', 2, 120), (5, 2, 'KES', 'L105', 105, 0, '2025-02-28', 1, 120),
    (5, 2, 'KES', 'L106', 106, 0, '2025-03-05', 2, 20), (2, 2, 'KES', 'L106', 106, 0, '2025-03-05', 1, 20),
    (7, 2, 'KES', 'L107', 107, 0, '2025-03-10', 2, 333.33), (8, 2, 'KES', 'L107', 107, 0, '2025-03-10', 1, 133.33),
    (2, 2, 'KES', 'L107', 107, 0, '2025-03-10', 1, 200),
    (8, 2, 'KES', 'L108', 108, 0, '2025-03-12', 2, 133.33), (2, 2, 'KES', 'L108', 108, 0, '2025-03-12', 2, 200),
    (7, 2, 'KES', 'L108', 108, 0, '2025-03-12', 1, 333.33),
    (3, 3, 'RWF', 'L121', 121, 0, '2025-01-31', 2, 300), (4, 3, 'RWF', 'L121', 121, 0, '2025-01-31', 2, 40),
    (5, 3, 'RWF', 'L121', 121, 0, '2025-01-31', 1, 300), (6, 3, 'RWF', 'L121', 121, 0, '2025-01-31', 1, 40),
    (1, 3, 'RWF', 'L122', 122, 0, '2025-02-15', 2, 250), (8, 3, 'RWF', 'L122', 122, 0, '2025-02-15', 1, 200),
    (3, 3, 'RWF', 'L122', 122, 0, '2025-02-15', 1, 50),
    (1, 3, 'RWF', 'L123', 123, 0, '2025-02-20', 2, 140), (8, 3, 'RWF', 'L123', 123, 0, '2025-02-20', 1, 100),
    (3, 3, 'RWF', 'L123', 123, 0, '2025-02-20', 1, 30), (4, 3, 'RWF', 'L123', 123, 0, '2025-02-20', 1, 10),
    (9, 3, 'RWF', 'L124', 124, 0, '2025-03-01', 2, 20), (3, 3, 'RWF', 'L124', 124, 0, '2025-03-01', 1, 20),
    (6, 2, 'KES', 'L131', 131, 0, '2025-02-01', 2, 166.44), (2, 2, 'KES', 'L131', 131, 0, '2025-02-01', 1, 166.44),
    (1, 2, 'KES', 'L141', 141, 0, '2025-02-12', 2, 245), (8, 2, 'KES', 'L141', 141, 0, '2025-02-12', 1, 200),
    (5, 2, 'KES', 'L141', 141, 0, '2025-02-12', 1, 40), (6, 2, 'KES', 'L141', 141, 0, '2025-02-12', 1, 5),
    (1, 2, 'KES', 'L142', 142, 1, '2025-03-15', 2, 25), (5, 2, 'KES', 'L142', 142, 1, '2025-03-15', 1, 25),
    (1, 2, 'KES', 'R142', 142, 1, '2025-03-15', 1, 25), (5, 2, 'KES', 'R142', 142, 1, '2025-03-15', 2, 25);
