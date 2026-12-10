# CGLT-774 — Overnight scheduler runbook

Concise ops guide for CBS Fineract overnight jobs after the CGLT-774 hardening work.

## Recommended overnight order

Financial jobs that feed each other should finish before dependents:

1. **Update Loan Arrears Ageing** (builds `m_loan_arrears_aging`)
2. **Update Non Performing Assets** (reads arrears ageing)
3. Accrual / penalty / residual closure jobs
4. **Classify Loans** / tranche milestone refresh
5. Odoo journal + client sync
6. CRB / Kiva integrations (staggered; see below)
7. Comms (SMS / WhatsApp / email / reminders)

Provisioning (**Generate Loan Loss Provisioning**) runs on the **1st of the month at 01:00**, not daily.

## Stagger map (P3-06 / P3-03)

| Job | Cron (after CGLT-774) |
| --- | --- |
| Update SMS Outbound with Campaign Message | `0 0 5 1/1 * ? *` |
| Send Messages to SMS Gateway | `0 10 5 1/1 * ? *` |
| Get Delivery Reports from SMS Gateway | `0 20 5 1/1 * ? *` |
| Process Loan Repayment Reminder | `0 0 22 1/1 * ? *` |
| Post Loan Repayment Reminder | `0 10 22 1/1 * ? *` |
| Process Loan Overdue Reminder | `0 20 22 1/1 * ? *` |
| Post Loan Overdue Reminder | `0 30 22 1/1 * ? *` |
| Post Rwanda Consumer Credit To TransUnion (CRB) | `0 0 22 1/1 * ? *` |
| Post Rwanda Corporate Credit To TransUnion (CRB) | `0 30 22 1/1 * ? *` |
| Generate Loan Loss Provisioning | `0 0 1 1 * ? *` (1st of month) |

## nodeId checks

- Each `job.node_id` must match the node that should execute it, or be `0` (any / shared).
- Runtime property: `fineract.node-id` (see `FineractProperties.getNodeId()`).
- Manual run or recovery on the wrong node raises `JobNodeIdMismatchingException`.
- Quick SQL:

```sql
SELECT id, name, node_id, currently_running, is_active, cron_expression
FROM job
ORDER BY node_id, name;
```

Confirm the app node's configured id before enabling the scheduler after a failover.

## Stuck currently_running lock — SOP

1. Confirm the JVM that owned the lock is gone (or the job truly hung past the TTL watchdog).
2. Check history: `SELECT * FROM job_run_history WHERE job_id = ? ORDER BY id DESC LIMIT 5;`
3. Prefer letting the **stuck TTL watchdog** / boot heal clear abandoned locks (`SchedulerServiceConstants` TTL).
4. If still stuck and you verified no live worker:

```sql
UPDATE job SET currently_running = 0 WHERE id = ? AND currently_running = 1;
```

5. Re-run the job from Admin → Scheduler (same nodeId). Do **not** clear locks while another node is executing the job.

## Dirty / misfire recovery

- `JobRecoveryService` is the single entry for dirty + misfire catch-up (EXECUTE_DIRTY_JOBS and `startScheduler`).
- Jobs with `is_mismatched_job` / `is_misfired` for this `node_id` (or `0`) are recovered with a rate limit to avoid stampeding Quartz.
- Fail-closed veto: if scheduler lock acquisition keeps failing, the trigger is vetoed and a `VETOED` history row is written — investigate DB lock contention / connection pool before forcing runs.
- After a crash mid TransUnion page, resume uses `job_page_cursor.last_id` for that job name; reset with `DELETE FROM job_page_cursor WHERE job_name = ?` only if you intentionally want a full replay.

## Related tables / flags

| Artifact | Purpose |
| --- | --- |
| `job` / `job_run_history` | Schedule + run observability (`node_id`, `duration_ms`, triggered-by) |
| `job_page_cursor` | TransUnion (and similar) keyset resume |
| `m_kiva_loan_awaiting_approval.staging_run_id` | Run-scoped Kiva repayment staging |
| `whatsapp_support_ticket.sla_notified_at` | Stop SLA re-notify spam |
| `fineract.email.campaign.execute-enabled` | Explicit gate replacing local-IP skip for Execute Email |
