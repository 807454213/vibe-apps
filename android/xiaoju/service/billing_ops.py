"""Local-only financial operations. No public admin API and no automatic refund approval."""
from __future__ import annotations

import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3

try:
    from .payments import Billing, Product, PurchaseTerms, WechatConfig, WechatGateway
    from .service import Config, ServiceError, Store
except ImportError:
    from payments import Billing, Product, PurchaseTerms, WechatConfig, WechatGateway
    from service import Config, ServiceError, Store


def readonly(database: Path):
    if not database.is_file():
        raise ValueError("Database does not exist")
    db = sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True)
    db.row_factory = sqlite3.Row
    return db


def summary(database: Path):
    result = {"orders": {}, "refunds": {}}
    with closing(readonly(database)) as db:
        for name, table in (("orders", "payment_orders"), ("refunds", "refund_requests"), ("refund_reviews", "refund_reviews"), ("refund_alerts", "refund_alerts")):
            if db.execute("SELECT 1 FROM sqlite_master WHERE name=?", (table,)).fetchone():
                # Table names are constants from this tuple, never CLI or HTTP input.
                result[name] = {row[0]: row[1] for row in db.execute("SELECT state,count(*) FROM " + table + " GROUP BY state")}
        result["unresolved_check_errors"] = 0
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='billing_checks'").fetchone():
            external = " OR (c.kind='external_refund' AND EXISTS(SELECT 1 FROM provider_refunds p WHERE p.refund_no=c.id AND p.state IN ('PROCESSING','ABNORMAL')))" if db.execute("SELECT 1 FROM sqlite_master WHERE name='provider_refunds'").fetchone() else ""
            result["unresolved_check_errors"] = db.execute("SELECT count(*) FROM billing_checks c WHERE c.attempts>=3 AND c.last_error IS NOT NULL AND ((c.kind='order' AND EXISTS(SELECT 1 FROM payment_orders o WHERE o.id=c.id AND o.state IN ('CREATED','PENDING'))) OR (c.kind='refund' AND EXISTS(SELECT 1 FROM refund_requests r WHERE r.id=c.id AND r.state IN ('APPROVED','PROCESSING','ABNORMAL')))" + external + ")").fetchone()[0]
        result["bill_issues"], result["bill_job_errors"], result["bill_pending_checks"] = 0, 0, 0
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='trade_bills'").fetchone():
            result["bill_issues"] = db.execute("SELECT coalesce(sum(c.issue_count),0) FROM trade_bills b JOIN trade_bill_checks c ON c.id=b.last_check WHERE b.superseded=0").fetchone()[0]
            result["bill_pending_checks"] = db.execute("SELECT count(*) FROM trade_bills WHERE superseded=0 AND last_check IS NULL").fetchone()[0]
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='trade_bill_jobs'").fetchone():
            result["bill_job_errors"] = db.execute("SELECT count(*) FROM trade_bill_jobs WHERE state='ERROR' AND (attempts>=3 OR last_error='BILL_MISSING_WITH_LOCAL_RECORDS')").fetchone()[0]
    result["needs_operator_attention"] = sum(result["refunds"].get(state, 0) for state in ("REQUESTED", "ABNORMAL"))
    result["needs_operator_attention"] += result["unresolved_check_errors"]
    result["needs_operator_attention"] += result.get("refund_reviews", {}).get("OPEN", 0) + result.get("refund_alerts", {}).get("OPEN", 0)
    result["needs_operator_attention"] += result["bill_issues"] + result["bill_job_errors"] + result["bill_pending_checks"]
    return result


def preview(database: Path, refund_id: str):
    with closing(readonly(database)) as db:
        row = db.execute("SELECT r.id,r.order_id,r.state,r.amount_cents,r.reason,r.created,r.decision,o.state AS order_state,o.paid_at,o.days,o.credits,g.remaining AS remaining_credits FROM refund_requests r JOIN payment_orders o ON o.id=r.order_id LEFT JOIN grants g ON g.id=o.grant_id WHERE r.id=?", (refund_id,)).fetchone()
    if not row:
        raise ServiceError("REFUND_NOT_FOUND", 404)
    return dict(row)


def review_preview(database: Path, order_id: str):
    with closing(readonly(database)) as db:
        row = db.execute("SELECT o.id AS order_id,o.state,o.amount_cents,o.entitlement_days,g.remaining AS remaining_credits FROM payment_orders o LEFT JOIN grants g ON g.id=o.grant_id WHERE o.id=?", (order_id,)).fetchone()
        if not row:
            raise ServiceError("ORDER_NOT_FOUND", 404)
        result = dict(row)
        result["refunded_cents"] = db.execute("SELECT coalesce(sum(amount_cents),0) FROM provider_refunds WHERE order_id=? AND state='SUCCESS'", (order_id,)).fetchone()[0]
        case = db.execute("SELECT kind,state FROM refund_reviews WHERE order_id=?", (order_id,)).fetchone()
        result["review"] = dict(case) if case else None
    return result


def refund_inbox(database: Path):
    result = {"reviews": [], "alerts": []}
    with closing(readonly(database)) as db:
        for name, table, columns in (("reviews", "refund_reviews", "order_id,kind,refunded_cents,created,updated"), ("alerts", "refund_alerts", "refund_no,provider_id,code,created,updated")):
            if db.execute("SELECT 1 FROM sqlite_master WHERE name=?", (table,)).fetchone():
                rows = db.execute("SELECT " + columns + " FROM " + table + " WHERE state='OPEN' ORDER BY created LIMIT 101").fetchall()
                result[name] = [dict(row) for row in rows[:100]]
                result[name + "_truncated"] = len(rows) > 100
    return result


def bill_preview(database: Path, bill_id=None, offset=0, limit=100):
    if type(offset) is not int or not 0 <= offset <= 1000000 or type(limit) is not int or not 1 <= limit <= 200:
        raise ServiceError("INVALID_BILL_LIMIT", 400)
    with closing(readonly(database)) as db:
        if not db.execute("SELECT 1 FROM sqlite_master WHERE name='trade_bills'").fetchone():
            if bill_id:
                raise ServiceError("BILL_NOT_FOUND", 404)
            return {"bills": [], "jobs": []}
        if bill_id:
            row = db.execute("SELECT b.id,b.bill_date,b.digest,b.provider_sha1,b.created,b.superseded,c.checked_at,c.report_json FROM trade_bills b LEFT JOIN trade_bill_checks c ON c.id=b.last_check WHERE b.id=?", (bill_id,)).fetchone()
            if not row:
                raise ServiceError("BILL_NOT_FOUND", 404)
            result = dict(row)
            raw = result.pop("report_json")
            if raw is None:
                result["report"], result["pending_check"] = None, True
                return result
            report = json.loads(raw)
            report["next_offset"] = offset + limit if len(report["issues"]) > offset + limit else None
            report["issues"] = report["issues"][offset:offset + limit]
            result["report"] = report
            return result
        rows = db.execute("SELECT b.id,b.bill_date,b.total_rows,b.foreign_rows,c.issue_count,c.checked_at FROM trade_bills b LEFT JOIN trade_bill_checks c ON c.id=b.last_check WHERE b.superseded=0 ORDER BY b.bill_date DESC,b.created DESC,b.id LIMIT ? OFFSET ?", (limit + 1, offset)).fetchall()
        result = {"bills": [dict(row) for row in rows[:limit]], "next_bills_offset": offset + limit if len(rows) > limit else None, "jobs": []}
        if db.execute("SELECT 1 FROM sqlite_master WHERE name='trade_bill_jobs'").fetchone():
            rows = db.execute("SELECT bill_date,state,attempts,next_check,last_error FROM trade_bill_jobs ORDER BY bill_date DESC LIMIT ? OFFSET ?", (limit + 1, offset)).fetchall()
            result["jobs"] = [dict(row) for row in rows[:limit]]
            result["next_jobs_offset"] = offset + limit if len(rows) > limit else None
        return result


def bounded_report(result):
    if "issues" in result:
        result["issues_truncated"] = len(result["issues"]) > 100
        result["issues"] = result["issues"][:100]
    return result


def reconcile(billing: Billing, limit=30):
    if type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid batch size")
    counts = {"orders_checked": 0, "refunds_checked": 0, "external_refunds_checked": 0, "failures": []}
    now = int(billing.store.clock())
    with billing.store.connect() as db:
        db.execute("CREATE TABLE IF NOT EXISTS billing_checks(kind TEXT NOT NULL,id TEXT NOT NULL,attempts INTEGER NOT NULL,checked_at INTEGER NOT NULL,next_check INTEGER NOT NULL,last_error TEXT,PRIMARY KEY(kind,id))")
        orders = [row[0] for row in db.execute("SELECT o.id FROM payment_orders o LEFT JOIN billing_checks c ON c.kind='order' AND c.id=o.id WHERE o.state IN ('CREATED','PENDING') AND coalesce(c.next_check,0)<=? ORDER BY coalesce(c.next_check,0),o.created LIMIT ?", (now, limit))]
        refunds = [row[0] for row in db.execute("SELECT r.id FROM refund_requests r LEFT JOIN billing_checks c ON c.kind='refund' AND c.id=r.id WHERE r.state IN ('APPROVED','PROCESSING','ABNORMAL') AND coalesce(c.next_check,0)<=? ORDER BY coalesce(c.next_check,0),r.updated LIMIT ?", (now, limit))]
        external = [(row[0], row[1]) for row in db.execute("SELECT p.refund_no,p.order_id FROM provider_refunds p LEFT JOIN billing_checks c ON c.kind='external_refund' AND c.id=p.refund_no WHERE p.state IN ('PROCESSING','ABNORMAL') AND NOT EXISTS(SELECT 1 FROM refund_requests r WHERE r.id=p.refund_no AND r.state IN ('APPROVED','PROCESSING','ABNORMAL')) AND coalesce(c.next_check,0)<=? ORDER BY coalesce(c.next_check,0),p.updated LIMIT ?", (now, limit))]
    for order_id in orders:
        failure = None
        try:
            billing.reconcile(order_id, None)
            order = billing.order(order_id)
            if order["state"] in ("CREATED", "PENDING") and order["expires"] <= int(billing.store.clock()):
                billing.gateway.close(order_id)
                with billing.store.connect() as db:
                    db.execute("UPDATE payment_orders SET state='CLOSED' WHERE id=? AND state IN ('CREATED','PENDING')", (order_id,))
            counts["orders_checked"] += 1
        except ServiceError as exc:
            failure = exc.code
            counts["failures"].append({"kind": "order", "id": order_id, "code": exc.code})
        record_check(billing, "order", order_id, failure)
    for refund_id in refunds:
        failure = None
        try:
            billing.refunds.resume(refund_id)
            counts["refunds_checked"] += 1
        except ServiceError as exc:
            failure = exc.code
            counts["failures"].append({"kind": "refund", "id": refund_id, "code": exc.code})
        record_check(billing, "refund", refund_id, failure)
    for refund_no, order_id in external:
        failure = None
        try:
            billing.refunds.ledger.import_refund(refund_no, order_id)
            counts["external_refunds_checked"] += 1
        except ServiceError as exc:
            failure = exc.code
            counts["failures"].append({"kind": "external_refund", "id": refund_no, "code": exc.code})
        record_check(billing, "external_refund", refund_no, failure)
    counts.update(summary(billing.store.config.db))
    return counts


def record_check(billing: Billing, kind: str, item_id: str, error: str | None):
    now = int(billing.store.clock())
    with billing.store.transaction() as db:
        previous = db.execute("SELECT attempts FROM billing_checks WHERE kind=? AND id=?", (kind, item_id)).fetchone()
        attempts = min(9999, previous[0] + 1) if previous else 1
        delay = min(1800, 60 * 2 ** min(attempts - 1, 5))
        db.execute("INSERT INTO billing_checks VALUES(?,?,?,?,?,?) ON CONFLICT(kind,id) DO UPDATE SET attempts=excluded.attempts,checked_at=excluded.checked_at,next_check=excluded.next_check,last_error=excluded.last_error", (kind, item_id, attempts, now, now + delay, error))


def load_billing(database: Path):
    if not database.is_file():
        raise ValueError("Database does not exist")
    if os.environ.get("REPLY_PUBLIC_LAUNCH_APPROVED") != "1" or os.environ.get("REPLY_PAYMENTS_ENABLED") != "1":
        raise ServiceError("PAYMENTS_DISABLED", 503)
    # Only payment credentials are loaded; maintenance never calls or loads a model key.
    config = WechatConfig.environment(os.environ.get("REPLY_PUBLIC_URL", ""))
    return Billing(Store(Config(database)), WechatGateway(config), Product.environment(), PurchaseTerms.environment())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--database", type=Path, default=Path(os.environ.get("REPLY_DB_PATH", "/var/lib/xiaoju/service.sqlite3")))
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("status")
    list_bills = commands.add_parser("bill-list")
    list_bills.add_argument("--offset", type=int, default=0)
    list_bills.add_argument("--limit", type=int, default=30)
    show_bill = commands.add_parser("bill-show")
    show_bill.add_argument("bill_id")
    show_bill.add_argument("--offset", type=int, default=0)
    show_bill.add_argument("--limit", type=int, default=100)
    for name in ("bill-fetch", "bill-recheck", "bill-verify"):
        action = commands.add_parser(name)
        action.add_argument("bill_date" if name == "bill-fetch" else "bill_id")
        action.add_argument("--execute", action="store_true")
        if name == "bill-verify":
            action.add_argument("--limit", type=int, default=30)
    action = commands.add_parser("bill-daily")
    action.add_argument("--since", default=os.environ.get("REPLY_BILL_START_DATE", ""))
    action.add_argument("--limit", type=int, default=3)
    action.add_argument("--execute", action="store_true")
    commands.add_parser("refund-inbox")
    review_show = commands.add_parser("refund-review-show")
    review_show.add_argument("order_id")
    show = commands.add_parser("refund-show")
    show.add_argument("refund_id")
    job = commands.add_parser("reconcile")
    job.add_argument("--limit", type=int, default=30)
    job.add_argument("--execute", action="store_true")
    for name in ("refund-approve", "refund-reject"):
        action = commands.add_parser(name)
        action.add_argument("refund_id")
        action.add_argument("--confirm-order", required=True)
        action.add_argument("--execute", action="store_true")
        if name == "refund-reject":
            action.add_argument("--decision", required=True, choices=("support_required", "policy_review", "duplicate", "other"))
    action = commands.add_parser("refund-import")
    action.add_argument("refund_no")
    action.add_argument("--confirm-order", required=True)
    action.add_argument("--execute", action="store_true")
    action = commands.add_parser("refund-review")
    action.add_argument("order_id")
    action.add_argument("--confirm-order", required=True)
    for flag in ("confirmed-refunded", "expected-remaining", "remaining", "days"):
        action.add_argument("--" + flag, type=int, required=True)
    action.add_argument("--customer-agreed", action="store_true")
    action.add_argument("--execute", action="store_true")
    args = parser.parse_args()
    try:
        if args.command == "status":
            result = summary(args.database)
        elif args.command in ("bill-list", "bill-show"):
            result = bill_preview(args.database, args.bill_id if args.command == "bill-show" else None, args.offset, args.limit)
        elif args.command == "refund-inbox":
            result = refund_inbox(args.database)
        elif args.command == "refund-review-show":
            result = review_preview(args.database, args.order_id)
        elif args.command == "refund-show":
            result = preview(args.database, args.refund_id)
        else:
            if not args.execute:
                raise ServiceError("EXECUTION_NOT_CONFIRMED", 409)
            if args.command in ("refund-approve", "refund-reject"):
                current = preview(args.database, args.refund_id)
                if current["order_id"] != args.confirm_order:
                    raise ServiceError("ORDER_CONFIRMATION_MISMATCH", 409)
            if args.command == "refund-import":
                review_preview(args.database, args.confirm_order)
            if args.command == "refund-review":
                if args.order_id != args.confirm_order:
                    raise ServiceError("ORDER_CONFIRMATION_MISMATCH", 409)
                if not args.customer_agreed:
                    raise ServiceError("CUSTOMER_AGREEMENT_REQUIRED", 409)
                review_preview(args.database, args.order_id)
            billing = load_billing(args.database)
            if args.command.startswith("bill-"):
                try:
                    from .trade_bills import TradeBills
                    from .bill_jobs import daily
                except ImportError:
                    from trade_bills import TradeBills
                    from bill_jobs import daily
                if args.command == "bill-daily":
                    result = daily(billing, args.since, limit=args.limit)
                else:
                    bills = TradeBills(billing)
                    result = bounded_report(bills.fetch(args.bill_date) if args.command == "bill-fetch" else bills.verify(args.bill_id, args.limit) if args.command == "bill-verify" else bills.recheck(args.bill_id))
            elif args.command == "reconcile":
                result = reconcile(billing, args.limit)
            elif args.command == "refund-approve":
                result = billing.refunds.approve(args.refund_id)
            elif args.command == "refund-import":
                result = billing.refunds.ledger.import_refund(args.refund_no, args.confirm_order)
            elif args.command == "refund-review":
                result = billing.refunds.ledger.review(args.order_id, expected_remaining=args.expected_remaining, confirmed_refunded=args.confirmed_refunded, remaining=args.remaining, days=args.days)
            else:
                result = billing.refunds.reject(args.refund_id, args.decision)
        print(json.dumps(result, ensure_ascii=False))
        if result.get("failures") or result.get("needs_operator_attention") or result.get("issue_count") or result.get("unresolved_days") or result.get("pending_days"):
            raise SystemExit(2)
    except ServiceError as exc:
        print(json.dumps({"error": {"code": exc.code}}))
        raise SystemExit(1)
    except (ValueError, KeyError, OSError, sqlite3.Error):
        print(json.dumps({"error": {"code": "BILLING_CONFIGURATION_OR_DATABASE"}}))
        raise SystemExit(1)


if __name__ == "__main__":
    main()
