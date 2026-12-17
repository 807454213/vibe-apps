"""Bounded, restart-safe daily bill acquisition; no automatic creation of payments or refunds."""
from datetime import datetime, timedelta
import secrets

try:
    from .service import ServiceError
    from .trade_bills import CST, TradeBills, date_window, day_bounds, parse_date
except ImportError:
    from service import ServiceError
    from trade_bills import CST, TradeBills, date_window, day_bounds, parse_date

SCHEMA = """
CREATE TABLE IF NOT EXISTS trade_bill_jobs(
 bill_date TEXT PRIMARY KEY,state TEXT NOT NULL,bill_id TEXT,attempts INTEGER NOT NULL,
 next_check INTEGER NOT NULL,last_error TEXT,updated INTEGER NOT NULL,lease TEXT);
"""


def local_activity(store, bill_date):
    start, end = day_bounds(bill_date)
    with store.connect() as db:
        payments = db.execute("SELECT count(*) FROM payment_orders WHERE paid_at>=? AND paid_at<?", (start, end)).fetchone()[0]
        refunds = db.execute("SELECT count(*) FROM provider_refunds WHERE initiated_at>=? AND initiated_at<?", (start, end)).fetchone()[0]
    return payments + refunds


def daily(billing, since, *, limit=3, verify_limit=10):
    if type(limit) is not int or not 1 <= limit <= 10 or type(verify_limit) is not int or not 1 <= verify_limit <= 30:
        raise ServiceError("INVALID_BILL_LIMIT", 400)
    start = parse_date(since)
    earliest, today = date_window(billing.store.clock())
    if start > today:
        raise ServiceError("INVALID_BILL_DATE", 400)
    bills = TradeBills(billing)
    with billing.store.connect() as db:
        db.executescript(SCHEMA)
        if start < earliest:
            covered = db.execute("SELECT count(*) FROM trade_bill_jobs WHERE bill_date>=? AND bill_date<? AND state IN ('MATCHED','NO_STATEMENT')", (start.isoformat(), earliest.isoformat())).fetchone()[0]
            if covered != (earliest - start).days:
                raise ServiceError("BILL_HISTORY_EXPIRED", 409)
            start = earliest
    local = datetime.fromtimestamp(billing.store.clock(), CST)
    available_through = today - timedelta(days=1 if (local.hour, local.minute) >= (10, 30) else 2)
    day, due, now = start, [], int(billing.store.clock())
    while day <= available_through:
        value = day.isoformat()
        with billing.store.transaction() as db:
            row = db.execute("SELECT * FROM trade_bill_jobs WHERE bill_date=?", (value,)).fetchone()
            latest = db.execute("SELECT id FROM trade_bills WHERE bill_date=? AND superseded=0 AND mchid=? AND appid=?", (value, billing.gateway.config.mchid, billing.gateway.config.appid)).fetchone()
            if row and latest and row["bill_id"] != latest[0] and (row["state"] != "RUNNING" or row["next_check"] <= now):
                db.execute("UPDATE trade_bill_jobs SET bill_id=?,state='ISSUES',next_check=0,last_error=NULL WHERE bill_date=?", (latest[0], value))
                row = db.execute("SELECT * FROM trade_bill_jobs WHERE bill_date=?", (value,)).fetchone()
        # Recheck completed days locally so late verified ledger facts are not hidden.
        if row and row["state"] == "MATCHED":
            report = bills.recheck(row["bill_id"])
            if report["matched"]:
                day += timedelta(days=1); continue
        elif row and row["state"] == "NO_STATEMENT" and not local_activity(billing.store, value):
            day += timedelta(days=1); continue
        if not row or row["next_check"] <= now:
            due.append((row["next_check"] if row else 0, value))
        day += timedelta(days=1)
    result = {"days_checked": 0, "matched": 0, "no_statement": 0, "days_with_issues": 0, "failures": []}
    for _, value in sorted(due)[:limit]:
        lease = secrets.token_hex(16)
        with billing.store.transaction() as db:
            row = db.execute("SELECT * FROM trade_bill_jobs WHERE bill_date=?", (value,)).fetchone()
            if row and row["next_check"] > now:
                continue
            attempts = min(9999, row["attempts"] + 1) if row else 1
            db.execute("INSERT INTO trade_bill_jobs VALUES(?,'RUNNING',NULL,?,?,NULL,?,?) ON CONFLICT(bill_date) DO UPDATE SET state='RUNNING',attempts=excluded.attempts,next_check=excluded.next_check,updated=excluded.updated,lease=excluded.lease", (value, attempts, now + 900, now, lease))
            latest = db.execute("SELECT id FROM trade_bills WHERE bill_date=? AND superseded=0 AND mchid=? AND appid=?", (value, billing.gateway.config.mchid, billing.gateway.config.appid)).fetchone()
        bill_id, failure = (latest[0] if latest else row["bill_id"] if row else None), None
        try:
            report = bills.recheck(bill_id) if bill_id else bills.fetch(value)
            bill_id = report["bill_id"]
            if not report["matched"]:
                report = bills.verify(bill_id, verify_limit)
            state = "MATCHED" if report["matched"] else "ISSUES"
            result["matched" if report["matched"] else "days_with_issues"] += 1
            result["failures"].extend(report.get("failures", []))
        except ServiceError as exc:
            if exc.code == "BILL_NO_STATEMENT" and not local_activity(billing.store, value):
                state = "NO_STATEMENT"
                result["no_statement"] += 1
            else:
                state, failure = "ERROR", "BILL_MISSING_WITH_LOCAL_RECORDS" if exc.code == "BILL_NO_STATEMENT" else exc.code
                result["failures"].append({"bill_date": value, "code": failure})
        checked = int(billing.store.clock())
        delay = min(1800, 60 * 2 ** min(attempts - 1, 5))
        with billing.store.transaction() as db:
            db.execute("UPDATE trade_bill_jobs SET state=?,bill_id=?,next_check=?,last_error=?,updated=?,lease=NULL WHERE bill_date=? AND lease=?", (state, bill_id, checked + delay, failure, checked, value, lease))
        result["days_checked"] += 1
    with billing.store.connect() as db:
        result["unresolved_days"] = db.execute("SELECT count(*) FROM trade_bill_jobs WHERE state IN ('ISSUES','ERROR','RUNNING')").fetchone()[0]
    result["pending_days"] = max(0, len(due) - result["days_checked"])
    return result
