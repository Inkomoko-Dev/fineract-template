#!/usr/bin/env python3
"""Run CGLT-672 from an approved CSV. Defaults to read-only preflight.

Required CSV columns: account_no,loan_id,accrual_date,retained_id,duplicate_id,reversal_date.
Dates are ISO yyyy-MM-dd. Use one row per duplicate and preserve account zeros.
Set CBS_API_BASE (through /api/v1), CBS_TENANT, CBS_USERNAME and CBS_PASSWORD.
Use --execute --limit 1 for the single approved QA reversal. Hold all bulk
execution until QA verifies that Odoo posted that reversal on the approved
date and offset the original journal on each GL account.

CBS returns a JSON object with an integer resourceId matching the duplicate
transaction ID. commandId is optional. The response alone does not establish
success. The runner also verifies the CBS journal, CBS's Odoo acknowledgement,
and the remaining active accruals.

Save the JSON lines emitted by the runner. It stops on a timeout, unexpected
response, or failed verification without resending the POST. CBS may already
have committed the last reversal, and earlier verified rows remain applied.
For a row marked submitting without cbs_verified, reconcile the loan, the
original and reversal journals in CBS, and the actual Odoo posting. Get any
unresolved posting reviewed before resuming. Rerun read-only preflight with
an updated approved CSV containing only the duplicates still active. Keep
the same retained accrual IDs and approved dates for those remaining rows.
"""

import argparse
import base64
from collections import Counter, defaultdict
import csv
from dataclasses import dataclass
from datetime import date
from decimal import Decimal
import json
import os
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


class StopRun(Exception):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


@dataclass(frozen=True)
class Correction:
    account_no: str
    loan_id: int
    accrual_date: date
    retained_id: int
    duplicate_id: int
    reversal_date: date

    @property
    def transaction_path(self):
        return f"/loans/{self.loan_id}/transactions/{self.duplicate_id}"


def parse_date(value):
    if isinstance(value, list):
        return date(*value)
    result = date.fromisoformat(value)
    if value != result.isoformat():
        raise ValueError("expected yyyy-MM-dd")
    return result


def read_manifest(path):
    groups = defaultdict(list)
    seen = set()
    with open(path, newline="", encoding="utf-8-sig") as file:
        rows = csv.DictReader(file)
        if not set(Correction.__annotations__).issubset(rows.fieldnames or []):
            raise StopRun("CSV must include all six columns listed in --help")
        for line, row in enumerate(rows, 2):
            try:
                correction = Correction(row["account_no"].strip(), int(row["loan_id"]), parse_date(row["accrual_date"]),
                                        int(row["retained_id"]), int(row["duplicate_id"]), parse_date(row["reversal_date"]))
            except (ValueError, TypeError, AttributeError) as error:
                raise StopRun(f"Invalid CSV row {line}: {error}") from error
            if (not correction.account_no or min(correction.loan_id, correction.retained_id, correction.duplicate_id) < 1
                    or correction.retained_id == correction.duplicate_id or correction.duplicate_id in seen
                    or correction.reversal_date < correction.accrual_date):
                raise StopRun(f"Conflicting IDs or reversal date in CSV row {line}")
            group = groups[correction.loan_id, correction.accrual_date]
            if group and (group[0].retained_id, group[0].account_no) != (correction.retained_id, correction.account_no):
                raise StopRun(f"Conflicting retained accrual or account in CSV row {line}")
            seen.add(correction.duplicate_id)
            group.append(correction)
    if not groups:
        raise StopRun("The approved CSV has no rows")
    if any(group[0].retained_id in seen for group in groups.values()):
        raise StopRun("A retained accrual is also listed for reversal")
    return list(groups.values())


class Cbs:
    def __init__(self):
        self.base = os.environ["CBS_API_BASE"].rstrip("/")
        url = urlsplit(self.base)
        if url.scheme != "https" or not url.hostname or url.username or url.query or url.fragment:
            raise StopRun("CBS_API_BASE must be the HTTPS API base without embedded credentials")
        self.tenant = os.environ["CBS_TENANT"]
        user = os.environ["CBS_USERNAME"]
        password = os.environ["CBS_PASSWORD"]
        if not all((self.tenant, user, password)):
            raise StopRun("CBS_TENANT, CBS_USERNAME and CBS_PASSWORD must be set")
        token = base64.b64encode(f"{user}:{password}".encode()).decode()
        self.headers = {"Authorization": f"Basic {token}", "Fineract-Platform-TenantId": self.tenant,
                        "Accept": "application/json", "Content-Type": "application/json"}
        self.opener = build_opener(NoRedirect())

    def request(self, path, payload=None):
        body = None if payload is None else json.dumps(payload).encode()
        try:
            with self.opener.open(Request(self.base + path, data=body, headers=self.headers), timeout=30) as response:
                return json.load(response, parse_float=Decimal)
        except HTTPError as error:
            raise StopRun(f"HTTP {error.code} at {path}") from error
        except (URLError, TimeoutError, ValueError) as error:
            raise StopRun(f"Request or response failed at {path}") from error

    def journals(self, transaction_id, posted=False):
        params = {"transactionId": f"L{transaction_id}", "limit": 200}
        if posted:
            params["isPostedToOdoo"] = "true"
        entries = []
        while True:
            page = self.request("/journalentries?" + urlencode({**params, "offset": len(entries)}))
            items = page["pageItems"]
            entries.extend(items)
            if len(entries) >= page["totalFilteredRecords"]:
                return {entry["id"]: entry for entry in entries}
            if not items:
                raise StopRun(f"Incomplete journal list for transaction {transaction_id}")


def check_group(api, group, expected_ids):
    row = group[0]
    loan = api.request(f"/loans/{row.loan_id}?associations=transactions")
    if loan["accountNo"] != row.account_no:
        raise StopRun(f"Account does not match loan {row.loan_id}")
    accrual_ids = {item["id"] for item in loan["transactions"] if item["type"]["id"] == 10
                   and parse_date(item["date"]) == row.accrual_date and item["reversed"] is False
                   and item.get("reversalTransaction") is not True}
    if accrual_ids != expected_ids:
        raise StopRun(f"Loan {row.loan_id} on {row.accrual_date}: active accrual IDs are {sorted(accrual_ids)}, "
                      f"expected {sorted(expected_ids)}")


def posting_lines(entries, reverse=False):
    return Counter((entry["officeId"], entry["glAccountId"], entry["currency"]["code"],
                    3 - entry["entryType"]["id"] if reverse else entry["entryType"]["id"], Decimal(entry["amount"]))
                   for entry in entries)


def check_original(api, row):
    original = api.journals(row.duplicate_id)
    if not original or any(entry["reversed"] is not False for entry in original.values()):
        raise StopRun(f"Missing or already reversed original journals for {row.duplicate_id}")
    if not original.keys() <= api.journals(row.duplicate_id, posted=True).keys():
        raise StopRun(f"CBS has not acknowledged Odoo posting for all originals of {row.duplicate_id}")
    return original


def report(status, row, **fields):
    print(json.dumps({"status": status, "account_no": row.account_no, "loan_id": row.loan_id,
                      "duplicate_id": row.duplicate_id, "retained_id": row.retained_id,
                      "accrual_date": str(row.accrual_date), "reversal_date": str(row.reversal_date), **fields}), flush=True)


def apply_correction(api, row, original, wait_seconds):
    report("submitting", row, original_journal_ids=sorted(original))
    try:
        result = api.request(row.transaction_path + "?command=reverseaccrual", {
            "transactionDate": row.reversal_date.isoformat(), "locale": "en", "dateFormat": "yyyy-MM-dd",
            "note": "CGLT-672: reverse approved duplicate interest accrual"})
        if not isinstance(result, dict):
            raise StopRun("CBS reversal response was not a JSON object")
        resource_id = result.get("resourceId")
        if type(resource_id) is not int or resource_id != row.duplicate_id:
            raise StopRun("CBS reversal response did not confirm the expected integer resourceId")
        entries = api.journals(row.duplicate_id)
        reversal = {key: entry for key, entry in entries.items() if key not in original}
        if any(entries.get(key, {}).get("reversed") is not True for key in original):
            raise StopRun("CBS did not mark all original journal lines reversed")
        if posting_lines(reversal.values()) != posting_lines(original.values(), reverse=True):
            raise StopRun("CBS reversal does not offset the original GL lines")
        if any(parse_date(entry["transactionDate"]) != row.reversal_date for entry in reversal.values()):
            raise StopRun("CBS reversal journal date differs from the approved date")
        deadline = time.monotonic() + wait_seconds
        while not reversal.keys() <= api.journals(row.duplicate_id, posted=True).keys():
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise StopRun("CBS has not acknowledged Odoo posting for all reversal lines")
            time.sleep(min(5, remaining))
        return result.get("commandId"), sorted(reversal)
    except (StopRun, KeyError, ValueError, TypeError) as error:
        report("review_required", row, reason=str(error))
        raise StopRun("Check the loan, CBS journals and Odoo before resubmitting") from error


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("manifest", help="Finance-approved CSV")
    parser.add_argument("--execute", action="store_true", help="Submit reversals after read-only preflight")
    parser.add_argument("--limit", type=int, help="Maximum reversals to submit after preflight")
    parser.add_argument("--odoo-wait", type=int, default=120, help="Seconds to wait for CBS Odoo acknowledgement")
    args = parser.parse_args()
    if (args.limit is not None and args.limit < 1) or args.odoo_wait < 0:
        parser.error("--limit must be positive and --odoo-wait must be nonnegative")

    try:
        groups = read_manifest(args.manifest)
        api = Cbs()
        originals = {}
        for group in groups:
            check_group(api, group, {group[0].retained_id, *(row.duplicate_id for row in group)})
            for row in group:
                originals[row.duplicate_id] = check_original(api, row)
                report("preflight_passed", row, original_journal_ids=sorted(originals[row.duplicate_id]))
        if not args.execute:
            return 0

        submitted = 0
        for group in groups:
            expected = {group[0].retained_id, *(row.duplicate_id for row in group)}
            for row in group:
                if args.limit is not None and submitted == args.limit:
                    return 0
                check_group(api, group, expected)
                original = check_original(api, row)
                if original != originals[row.duplicate_id]:
                    raise StopRun(f"Original journals changed after preflight for {row.duplicate_id}")
                command_id, reversal_ids = apply_correction(api, row, original, args.odoo_wait)
                expected.remove(row.duplicate_id)
                try:
                    check_group(api, group, expected)
                except (StopRun, KeyError, ValueError, TypeError) as error:
                    report("review_required", row, command_id=command_id, reversal_journal_ids=reversal_ids, reason=str(error))
                    raise StopRun("Check the loan, CBS journals and Odoo before resubmitting") from error
                report("cbs_verified", row, command_id=command_id, reversal_journal_ids=reversal_ids)
                submitted += 1
        return 0
    except (StopRun, KeyError, ValueError, TypeError, OSError) as error:
        print(f"Stopped: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
