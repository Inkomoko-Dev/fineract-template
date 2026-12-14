# CGLT-881 Specification — Credit Bureau (`Data sent -> Credit bureau`) Missing Fields

- **Jira Ticket:** [CGLT-881](https://inkomoko-ke.atlassian.net/browse/CGLT-881) (Parent Epic: [CGLT-845](https://inkomoko-ke.atlassian.net/browse/CGLT-845))
- **Scope:** Add the missing CRB, external-debt, referee, and psychometric assessment fields to the **Credit bureau** group of the Credit Decision data catalogue (`CreditDecisionCatalogue`) and wire CBS-backed resolvers in `CreditDecisionLoanFacts` without inventing unconfirmed derived formulas or fabricating missing source values.
- **Out of Scope:** New CRB provider integrations, new credit-decision thresholds, new psychometric scoring models, or invented formulas for derived fields (`externalOutstandingUSD`, `totalMonthlyDebtRepayment`, `debtServiceRatio`).

---

## 1. Catalogue Field Mapping (`Credit bureau` group)

### 1.1 Existing Fields (Unchanged)

| Key | API Parameter (`defaultField`) | Label | CBS Source | Default Missing Policy |
|---|---|---|---|---|
| `bscore` | `bureauScore` | Bureau score | `m_transunion_crb_score_output.positive_score` | `block` |
| `blist` | `bureauListed` | Listed as defaulter | `m_transunion_crb_summary.npa_accounts_all_sectors > 0` | `block` |
| `bactive` | `bureauActiveLoans` | Active loans at other lenders | `m_transunion_crb_summary.open_accounts_all_sectors` | `null` |
| `bdate` | `bureauReportDate` | Report date | `m_transunion_crb_header.report_date` | `null` |
| `benq` | `bureauEnquiryReference` | Enquiry reference | `m_transunion_crb_header.request_no` | `null` |
| `bfraud` | `bureauFraudAlert` | Fraud alert | `m_transunion_crb_summary.fc_all_sectors > 0` | `null` |
| `bbank` | `bureauBankruptcy` | Bankruptcy | Not held yet (returns `null`) | `omit` |

*(Note: Active Inkomoko loan count already exists under `Loan history` as `activeInt` → `activeLoans` from `m_loan` where `loan_status_id = 300`.)*

### 1.2 New Fields Added by CGLT-881

| # | Key | API Parameter (`defaultField`) | Label | CBS Source / Resolution | Default Missing Policy |
|---|---|---|---|---|---|
| 1 | `bmaxLate` | `maxHistoricalLatePayoffDays` | Max historical late payoff days | `MAX(worst_arrear)` from `m_transunion_crb_account` for the latest fresh `header_id` (falls back to `arrear_days` if `worst_arrear` is null). Explicit `0` is preserved when account rows exist; `null` when no fresh CRB report or no account rows exist. | `null` |
| 2 | `bextOut` | `externalOutstandingAmount` | External outstanding amount | `SUM(balance_amount)` from `m_transunion_crb_account` for the latest fresh `header_id` where `is_my_account` is false/null (external lenders). Explicit `0` is preserved when external account rows exist; `null` when no fresh CRB report or no external account rows exist. | `null` |
| 3 | `bextOutUsd` | `externalOutstandingUSD` | External outstanding amount (USD) | **Pending confirmation** — derived FX conversion formula, rate source, and rounding are not yet confirmed by Credit Risk. Returns `null`. | `omit` |
| 4 | `bextMth` | `existingExternalMonthlyRepayment` | Existing external monthly repayments | `SUM(scheduled_payment_amount)` from `m_transunion_crb_account` for the latest fresh `header_id` where `is_my_account` is false/null (external lenders). Explicit `0` is preserved when external account rows exist; `null` when no fresh CRB report or no external account rows exist. | `null` |
| 5 | `btotDebt` | `totalMonthlyDebtRepayment` | Total monthly debt repayment | **Pending confirmation** — derived formula (external + internal/proposed monthly repayment) is not yet confirmed by Credit Risk. Returns `null`. | `omit` |
| 6 | `bdsr` | `debtServiceRatio` | Debt service ratio | **Pending confirmation** — derived formula (denominator/income basis, rounding, invalid-input handling) is not yet confirmed by Credit Risk. Returns `null`. | `omit` |
| 7 | `refName` | `refereeName` | Referee name | **Not held in CBS yet** — separate from applicant identity. Returns `null`. | `omit` |
| 8 | `refIdNo` | `refereeIdNumber` | Referee ID number | **Not held in CBS yet** — separate from applicant identity. Returns `null`. | `omit` |
| 9 | `refType` | `refereeType` | Referee type | **Not held in CBS yet**. Returns `null`. | `omit` |
| 10 | `refConf` | `refereeConfirmationOutcome` | Referee confirmation outcome | **Not held in CBS yet**. Returns `null`. | `omit` |
| 11 | `psychScore` | `psychometricAssessmentScore` | Psychometric assessment score | **Not held in CBS yet**. Returns `null`. | `omit` |

---

## 2. Missing-Data & Staleness Rules

1. **No silent defaults:** Missing or unavailable source information MUST return `null` (never silently `0`, `false`, `"NO"`, or `"VERIFIED"`). The profile's configured missing-data policy (`block`, `null`, `omit`) governs how `null` is handled when building the decision request.
2. **Explicit zero preserved:** When a fresh CRB report has `m_transunion_crb_account` rows whose `worst_arrear`, `balance_amount`, or `scheduled_payment_amount` evaluate to `0`, `CreditDecisionLoanFacts` returns `0` (not `null`).
3. **Stale bureau reports:** `bmaxLate`, `bextOut`, and `bextMth` are added to `CreditDecisionLoanService.BUREAU_KEYS` so that if a bureau report is older than `fineract.creditdecision.bureau-max-age-days`, the values return `null` and the stale-bureau warning is surfaced.
4. **UI rendering:** Community App (`catalogue.html` / `profile.html`) renders the `Credit bureau` group dynamically from `GET /creditdecision/catalogue`, so all 18 items appear automatically without hardcoded UI lists.

---

## 3. Verification & Test Matrix

| Test Case | Expected Outcome |
|---|---|
| Catalogue contains all 11 new keys under `Credit bureau` with expected `defaultField` names | All 18 items present under `Credit bureau`; `CreditDecisionCatalogue.isKnown(key)` is true for each |
| Fresh CRB report with external accounts (`worst_arrear`, `balance_amount`, `scheduled_payment_amount`) | `bmaxLate` = max late days, `bextOut` = sum of external balances (excluding `is_my_account = 'true'`), `bextMth` = sum of external scheduled payments |
| Fresh CRB report with external accounts having explicit `0` values | `bmaxLate` = `0`, `bextOut` = `0`, `bextMth` = `0` (explicit zero preserved) |
| No CRB report or stale CRB report (> 30 days) | `bmaxLate`, `bextOut`, `bextMth` all return `null` |
| Unconfirmed derived & unmapped fields (`bextOutUsd`, `btotDebt`, `bdsr`, `refName`, `refIdNo`, `refType`, `refConf`, `psychScore`) | Always return `null` (never silently `0`, `false`, or verified) |
