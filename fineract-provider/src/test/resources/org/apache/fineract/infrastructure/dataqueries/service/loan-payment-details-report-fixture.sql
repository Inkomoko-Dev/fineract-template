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

CREATE TABLE stretchy_report (id BIGINT PRIMARY KEY, report_name VARCHAR(100), report_sql LONGTEXT);
CREATE TABLE stretchy_parameter (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, parameter_name VARCHAR(100), parameter_variable VARCHAR(100),
    parameter_label VARCHAR(100), parameter_displayType VARCHAR(30), parameter_FormatType VARCHAR(30), parameter_default VARCHAR(50)
);
CREATE TABLE stretchy_report_parameter (report_id BIGINT, parameter_id BIGINT, report_parameter_name VARCHAR(100));
CREATE TABLE m_payment_hub_disbursement_poll (id BIGINT PRIMARY KEY);

CREATE TABLE m_client (id BIGINT PRIMARY KEY, display_name VARCHAR(50));
CREATE TABLE m_group (id BIGINT PRIMARY KEY, display_name VARCHAR(50));
CREATE TABLE m_product_loan (id BIGINT PRIMARY KEY, name VARCHAR(50));
CREATE TABLE m_office (id BIGINT PRIMARY KEY, name VARCHAR(50), hierarchy VARCHAR(50));
CREATE TABLE m_loan (
    id BIGINT PRIMARY KEY, account_no VARCHAR(50), client_id BIGINT, group_id BIGINT, product_id BIGINT, currency_code VARCHAR(3)
);
CREATE TABLE v_loan_entity_office (loan_id BIGINT, office_id BIGINT, valid_from DATE, valid_to DATE);
CREATE TABLE m_payment_type (id BIGINT PRIMARY KEY, value VARCHAR(50));
CREATE TABLE m_payment_detail (
    id BIGINT PRIMARY KEY, payment_type_id BIGINT, receipt_number VARCHAR(50), routing_code VARCHAR(50), mfi_code VARCHAR(50)
);
CREATE TABLE m_loan_transaction (
    id BIGINT PRIMARY KEY, loan_id BIGINT, payment_detail_id BIGINT, transaction_type_enum INT, transaction_date DATE, amount DECIMAL(19,6),
    principal_portion_derived DECIMAL(19,6), interest_portion_derived DECIMAL(19,6), fee_charges_portion_derived DECIMAL(19,6),
    penalty_charges_portion_derived DECIMAL(19,6), overpayment_portion_derived DECIMAL(19,6), unrecognized_income_portion DECIMAL(19,6),
    is_reversed BOOLEAN
);
CREATE TABLE acc_gl_journal_entry (loan_transaction_id BIGINT, created_date DATETIME, createdby_id BIGINT);
CREATE TABLE m_appuser (id BIGINT PRIMARY KEY, username VARCHAR(50));
CREATE TABLE m_client_address (client_id BIGINT, address_id BIGINT);
CREATE TABLE m_address (
    id BIGINT PRIMARY KEY, physical_address_sector VARCHAR(50), physical_address_district VARCHAR(50),
    physical_address_cell VARCHAR(50), state_province_id BIGINT
);
CREATE TABLE m_code_value (id BIGINT PRIMARY KEY, code_value VARCHAR(50));
CREATE TABLE m_loan_topup (loan_id BIGINT, closure_loan_id BIGINT, account_transfer_details_id BIGINT);
CREATE TABLE m_account_transfer_transaction (account_transfer_details_id BIGINT, from_loan_transaction_id BIGINT, to_loan_transaction_id BIGINT);

INSERT INTO stretchy_report VALUES (1, 'Loan Payment Details Report', 'SELECT 1'), (2, 'Portfolio Management', 'SELECT 1');
INSERT INTO stretchy_parameter (parameter_name) VALUES ('paymentTypeId');
INSERT INTO stretchy_report_parameter VALUES (1, 1, 'paymentTypeId');
INSERT INTO m_client VALUES (1, 'Example Client');
INSERT INTO m_group VALUES (1, 'Example Group');
INSERT INTO m_product_loan VALUES (1, 'Example Product');
INSERT INTO m_office VALUES (1, 'Head Office', '.'), (2, 'Branch', '.1.'), (3, 'Other Branch', '.2.'), (4, 'Branch Extension', '.1.4.');
INSERT INTO m_loan VALUES
    (1, 'OLD-TYPED', 1, NULL, 1, 'KES'), (2, 'NEW-TYPED', 1, NULL, 1, 'KES'),
    (3, 'OLD-UNTYPED', 1, NULL, 1, 'KES'), (4, 'NEW-UNTYPED', 1, NULL, 1, 'KES'),
    (5, 'OTHER-OFFICE', 1, NULL, 1, 'KES'), (6, 'GROUP-USD', NULL, 1, 1, 'USD');
INSERT INTO v_loan_entity_office VALUES
    (1, 3, '2020-01-01', '2024-01-01'), (1, 2, '2024-01-01', '9999-12-31'),
    (2, 2, '2024-01-01', '9999-12-31'), (3, 2, '2024-01-01', '9999-12-31'),
    (4, 2, '2024-01-01', '9999-12-31'), (5, 3, '2024-01-01', '9999-12-31'), (6, 4, '2024-01-01', '9999-12-31');
INSERT INTO m_payment_type VALUES (1, 'Cash'), (2, ''), (3, 'Top-up payment');
INSERT INTO m_payment_detail VALUES
    (1, 1, 'cash-reference', 'HUB-1', 'MFI-A'), (2, NULL, 'historical-reference', NULL, 'mfi-a'),
    (3, 2, 'blank-type-reference', NULL, NULL), (4, 3, 'NEW-TYPED', NULL, NULL);

INSERT INTO m_loan_transaction VALUES
    (101, 1, 1,    2, '2025-01-01', 100.125, 90.125, 5, 2, 1, 1, 1, FALSE),
    (102, 1, NULL, 2, '2025-01-02', 200.250, 190.25, 10, NULL, NULL, NULL, NULL, FALSE),
    (103, 1, 2,    8, '2025-01-03', 300.500, 280.5, 20, NULL, NULL, NULL, NULL, TRUE),
    (104, 1, 3,   28, '2025-01-04', 400.750, 370.75, 30, NULL, NULL, NULL, NULL, FALSE),
    (105, 1, 4,    2, '2025-01-05', 500.875, 500.875, NULL, NULL, NULL, NULL, NULL, FALSE),
    (106, 3, NULL, 2, '2025-01-06', 600.125, 590.125, 10, NULL, NULL, NULL, NULL, FALSE),
    (107, 5, NULL, 2, '2025-01-07', 700.250, 700.25, NULL, NULL, NULL, NULL, NULL, FALSE),
    (108, 6, NULL, 2, '2025-01-07', 800.500, 800.5, NULL, NULL, NULL, NULL, NULL, FALSE),
    (201, 2, 4,    1, '2025-01-05', 500.875, 500.875, NULL, NULL, NULL, NULL, NULL, FALSE),
    (202, 4, NULL, 1, '2025-01-06', 600.125, 600.125, NULL, NULL, NULL, NULL, NULL, FALSE),
    (203, 1, 1,    2, '2024-12-31', 900.250, 900.25, NULL, NULL, NULL, NULL, NULL, FALSE),
    (204, 1, 1,    2, '2025-02-01', 950.500, 950.5, NULL, NULL, NULL, NULL, NULL, FALSE);
INSERT INTO m_loan_topup VALUES (2, 1, 1), (4, 3, 2);
INSERT INTO m_account_transfer_transaction VALUES (1, 201, 105), (2, 202, 106);
INSERT INTO m_appuser VALUES (1, 'poster'), (2, 'reverser');
INSERT INTO acc_gl_journal_entry VALUES
    (103, '2025-01-03 10:00:00', 1), (103, '2025-01-03 10:00:00', 1), (103, '2025-01-10 10:00:00', 2),
    (106, '2025-01-06 10:00:00', 1), (106, '2025-01-06 10:00:00', 1);
