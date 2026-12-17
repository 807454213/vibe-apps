"""Verified ALL trade bills: exact cents, minimal facts, read-only comparisons, query-based repair."""
from __future__ import annotations

import calendar
import csv
import hashlib
import hmac
import io
import json
import re
import secrets
import time
import urllib.error
import urllib.request
from datetime import date, datetime, timedelta, timezone
from urllib.parse import parse_qsl, urlsplit

try:
    from .service import ServiceError, encoded
except ImportError:
    from service import ServiceError, encoded

CST = timezone(timedelta(hours=8))
MAX_BYTES = 16 * 1024 * 1024
MAX_ROWS = 25000
MONEY_FIELDS = ("应结订单金额", "退款金额", "充值券退款金额", "手续费", "订单金额", "申请退款金额")
SUMMARY_FIELDS = ("应结订单总金额", "退款总金额", "充值券退款总金额", "手续费总金额", "订单总金额", "申请退款总金额")
REQUIRED = set(MONEY_FIELDS) | {"交易时间", "公众账号ID", "商户号", "特约商户号", "微信订单号", "商户订单号", "交易类型", "交易状态", "货币种类", "微信退款单号", "商户退款单号", "退款状态"}
SCHEMA = """
CREATE TABLE IF NOT EXISTS trade_bills(
 id TEXT PRIMARY KEY,bill_date TEXT NOT NULL,digest TEXT NOT NULL,provider_sha1 TEXT NOT NULL,
 mchid TEXT NOT NULL,appid TEXT NOT NULL,total_rows INTEGER NOT NULL,foreign_rows INTEGER NOT NULL,
 summary_json TEXT NOT NULL,items_json TEXT NOT NULL,created INTEGER NOT NULL,
 superseded INTEGER NOT NULL DEFAULT 0,last_check TEXT,UNIQUE(bill_date,digest,mchid,appid));
CREATE TABLE IF NOT EXISTS trade_bill_checks(
 id TEXT PRIMARY KEY,bill_id TEXT NOT NULL REFERENCES trade_bills(id),report_hash TEXT NOT NULL,
 checked_at INTEGER NOT NULL,repeats INTEGER NOT NULL,issue_count INTEGER NOT NULL,report_json TEXT NOT NULL,
 UNIQUE(bill_id,report_hash));
CREATE TABLE IF NOT EXISTS trade_bill_queries(
 bill_id TEXT NOT NULL REFERENCES trade_bills(id),object_key TEXT NOT NULL,attempts INTEGER NOT NULL,
 next_check INTEGER NOT NULL,last_error TEXT,PRIMARY KEY(bill_id,object_key));
"""


def parse_date(value):
    try:
        if not isinstance(value, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", value):
            raise ValueError()
        return date.fromisoformat(value)
    except ValueError as exc:
        raise ServiceError("INVALID_BILL_DATE", 400) from exc


def date_window(now):
    today = datetime.fromtimestamp(now, CST).date()
    month = today.year * 12 + today.month - 1 - 3
    year, month = divmod(month, 12)
    month += 1
    earliest = date(year, month, min(today.day, calendar.monthrange(year, month)[1]))
    return earliest, today


def day_bounds(value):
    start = datetime.combine(parse_date(value), datetime.min.time(), CST)
    return int(start.timestamp()), int((start + timedelta(days=1)).timestamp())


def cents(value, *, signed=False):
    if not isinstance(value, str) or not re.fullmatch(r"-?(?:0|[1-9][0-9]{0,9})\.[0-9]{2}", value):
        raise ServiceError("BILL_FORMAT", 502)
    negative = value.startswith("-")
    whole, fraction = value.lstrip("-").split(".")
    result = (int(whole) * 100 + int(fraction)) * (-1 if negative else 1)
    if result < 0 and not signed:
        raise ServiceError("BILL_FORMAT", 502)
    return result


def parse_bill(raw: bytes, bill_date: str, mchid: str):
    """Parse only the documented modern ALL schema; discard ignored personal/product fields."""
    if not 0 < len(raw) <= MAX_BYTES:
        raise ServiceError("BILL_FORMAT", 502)
    try:
        reader = csv.reader(io.StringIO(raw.decode("utf-8-sig"), newline=""), strict=True)
        headers = next(reader)
        if len(headers) != len(set(headers)) or not REQUIRED <= set(headers) or len(headers) > 100:
            raise ServiceError("BILL_FORMAT_UNSUPPORTED", 502)
        items, totals, seen, footer = [], [0] * 6, set(), None
        for line in reader:
            if not line:
                continue
            if line[0] == "总交易单数":
                footer = line
                break
            if len(line) != len(headers) or len(items) >= MAX_ROWS:
                raise ValueError()
            row = {key: value.removeprefix("`") for key, value in zip(headers, line)}
            if row["商户号"] != mchid or row["货币种类"] != "CNY":
                raise ServiceError("BILL_IDENTITY", 502)
            moment = datetime.strptime(row["交易时间"], "%Y-%m-%d %H:%M:%S").replace(tzinfo=CST)
            if moment.date().isoformat() != bill_date:
                raise ServiceError("BILL_DATE_MISMATCH", 502)
            kind, order_ref, transaction = row["交易状态"], row["商户订单号"], row["微信订单号"]
            if kind not in ("SUCCESS", "REFUND", "REVOKED") or not re.fullmatch(r"[A-Za-z0-9_*|@-]{1,64}", order_ref) or not re.fullmatch(r"[A-Za-z0-9]{16,64}", transaction):
                raise ValueError()
            money = [cents(row[key], signed=key == "手续费") for key in MONEY_FIELDS]
            settled, refund_settled, coupon_refund, fee, gross, refund = money
            refund_no, provider_refund, snapshot = row["商户退款单号"], row["微信退款单号"], row["退款状态"]
            if kind == "SUCCESS":
                if gross <= 0 or settled > gross or refund_settled or coupon_refund or refund or fee < 0 or refund_no != "0" or provider_refund != "0" or snapshot:
                    raise ValueError()
                refund_no, provider_refund, key = None, None, ("payment", order_ref)
            else:
                if gross or settled or not 0 <= coupon_refund <= refund_settled <= refund or refund <= 0 or fee > 0 or snapshot not in ("SUCCESS", "PROCESSING", "FAIL", "CHANGE"):
                    raise ValueError()
                if not re.fullmatch(r"[A-Za-z0-9_*|@-]{1,64}", refund_no) or not re.fullmatch(r"[A-Za-z0-9]{16,64}", provider_refund):
                    raise ValueError()
                key = ("refund", refund_no)
            provider_key = ("transaction", transaction) if kind == "SUCCESS" else ("provider_refund", provider_refund)
            if key in seen or provider_key in seen:
                raise ServiceError("BILL_DUPLICATE", 502)
            seen.update((key, provider_key))
            totals = [left + right for left, right in zip(totals, money)]
            items.append({"kind": kind, "order_ref": order_ref, "transaction_id": transaction, "refund_no": refund_no,
                          "provider_refund_id": provider_refund, "occurred_at": int(moment.timestamp()), "gross_cents": gross,
                          "refund_cents": refund, "settled_cents": settled, "refund_settled_cents": refund_settled,
                          "coupon_refund_cents": coupon_refund, "fee_cents": fee, "snapshot_status": snapshot,
                          "appid": row["公众账号ID"], "trade_type": row["交易类型"], "sub_mchid": row["特约商户号"]})
        if not footer or len(footer) != len(set(footer)) or not {"总交易单数", *SUMMARY_FIELDS} <= set(footer):
            raise ValueError()
        values = next(reader)
        if len(values) != len(footer):
            raise ValueError()
        summary = {key: value.removeprefix("`") for key, value in zip(footer, values)}
        if not summary["总交易单数"].isdigit() or int(summary["总交易单数"]) != len(items):
            raise ValueError()
        for index, key in enumerate(SUMMARY_FIELDS):
            if cents(summary[key], signed=key == "手续费总金额") != totals[index]:
                raise ServiceError("BILL_TOTALS", 502)
        if any(any(cell for cell in row) for row in reader):
            raise ValueError()
        return items, {"rows": len(items), **dict(zip(SUMMARY_FIELDS, totals))}
    except ServiceError:
        raise
    except (UnicodeError, ValueError, StopIteration, csv.Error, KeyError) as exc:
        raise ServiceError("BILL_FORMAT", 502) from exc


def download_bill(gateway, metadata):
    """The metadata is from a signature-verified API response; download responses have no signature."""
    try:
        url, digest = metadata["download_url"], metadata["hash_value"]
        if metadata["hash_type"] != "SHA1" or not isinstance(digest, str) or not re.fullmatch(r"[a-fA-F0-9]{40}", digest):
            raise ValueError()
        if not isinstance(url, str) or len(url) > 2048 or not url.isascii() or any(c.isspace() or ord(c) < 32 for c in url):
            raise ValueError()
        parsed = urlsplit(url)
        if parsed.scheme != "https" or parsed.netloc not in ("api.mch.weixin.qq.com", "api.mch.weixin.qq.com:443") or parsed.fragment or parsed.path not in ("/v3/billdownload/file", "/v3/bill/downloadurl"):
            raise ValueError()
        query = parse_qsl(parsed.query, keep_blank_values=True, strict_parsing=True)
        if len(query) != 1 or query[0][0] != "token" or not query[0][1]:
            raise ValueError()
        path = parsed.path + "?" + parsed.query
    except (KeyError, TypeError, ValueError) as exc:
        raise ServiceError("BILL_DOWNLOAD_METADATA", 502) from exc
    request = urllib.request.Request(url, headers={"Authorization": gateway.authorization("GET", path), "Accept": "application/octet-stream", "Accept-Encoding": "identity"}, method="GET")
    try:
        deadline, raw = time.monotonic() + 30, bytearray()
        with gateway.opener.open(request, timeout=8) as response:
            if getattr(response, "status", 200) != 200:
                raise ValueError()
            while True:
                if time.monotonic() > deadline:
                    raise ServiceError("BILL_DOWNLOAD_TIMEOUT", 503)
                chunk = response.read1(65536)
                if not chunk:
                    break
                raw.extend(chunk)
                if len(raw) > MAX_BYTES:
                    raise ServiceError("BILL_TOO_LARGE", 502)
        if not hmac.compare_digest(hashlib.sha1(raw).hexdigest(), digest.lower()):
            raise ServiceError("BILL_HASH", 502)
        return bytes(raw)
    except ServiceError:
        raise
    except Exception as exc:
        # Do not expose the temporary bearer URL/token or a raw HTTP error body.
        if isinstance(exc, urllib.error.HTTPError):
            exc.close()
        raise ServiceError("BILL_DOWNLOAD", 503) from exc


class TradeBills:
    def __init__(self, billing):
        self.billing, self.store, self.gateway = billing, billing.store, billing.gateway
        with self.store.connect() as db:
            db.executescript(SCHEMA)

    def fetch(self, bill_date):
        requested = parse_date(bill_date)
        earliest, today = date_window(self.store.clock())
        if not earliest <= requested < today:
            raise ServiceError("INVALID_BILL_DATE", 400)
        metadata = self.gateway.request("GET", "/v3/bill/tradebill?bill_date=" + bill_date + "&bill_type=ALL")
        raw = download_bill(self.gateway, metadata)
        items, summary = parse_bill(raw, bill_date, self.gateway.config.mchid)
        digest, now = hashlib.sha256(raw).hexdigest(), int(self.store.clock())
        with self.store.transaction() as db:
            own, foreign = [], 0
            for item in items:
                local = db.execute("SELECT 1 FROM payment_orders WHERE id=?", (item["order_ref"],)).fetchone()
                if item["appid"] != self.gateway.config.appid and not local:
                    foreign += 1
                    continue
                item["identity_ok"] = item["appid"] == self.gateway.config.appid and item["trade_type"] == "APP" and item["sub_mchid"] == "0" and item["kind"] != "REVOKED"
                item["order_hash"] = hashlib.sha256(item["order_ref"].encode()).hexdigest()
                if not re.fullmatch(r"[a-f0-9]{32}", item["order_ref"]):
                    item["order_ref"] = None
                for key in ("appid", "trade_type", "sub_mchid"):
                    item.pop(key)
                own.append(item)
            previous = db.execute("SELECT id FROM trade_bills WHERE bill_date=? AND digest=? AND mchid=? AND appid=?", (bill_date, digest, self.gateway.config.mchid, self.gateway.config.appid)).fetchone()
            bill_id = previous[0] if previous else secrets.token_hex(16)
            if not previous:
                db.execute("INSERT INTO trade_bills(id,bill_date,digest,provider_sha1,mchid,appid,total_rows,foreign_rows,summary_json,items_json,created) VALUES(?,?,?,?,?,?,?,?,?,?,?)", (bill_id, bill_date, digest, metadata["hash_value"].lower(), self.gateway.config.mchid, self.gateway.config.appid, len(items), foreign, encoded(summary).decode(), encoded(own).decode(), now))
            db.execute("UPDATE trade_bills SET superseded=CASE WHEN id=? THEN 0 ELSE 1 END WHERE bill_date=? AND mchid=? AND appid=?", (bill_id, bill_date, self.gateway.config.mchid, self.gateway.config.appid))
        return self.recheck(bill_id)

    def recheck(self, bill_id):
        with self.store.transaction() as db:
            bill = db.execute("SELECT * FROM trade_bills WHERE id=?", (bill_id,)).fetchone()
            if not bill:
                raise ServiceError("BILL_NOT_FOUND", 404)
            if bill["mchid"] != self.gateway.config.mchid or bill["appid"] != self.gateway.config.appid:
                raise ServiceError("BILL_IDENTITY", 409)
            issues, payments, refunds = [], set(), set()
            start, end = day_bounds(bill["bill_date"])
            def issue(code, item=None, expected=None, actual=None, order_id=None):
                item = item or {}
                issues.append({"code": code, "order_id": order_id or item.get("order_ref"), "order_hash": item.get("order_hash"), "refund_no": item.get("refund_no"), "expected_cents": expected, "actual_cents": actual})
            for item in json.loads(bill["items_json"]):
                order = db.execute("SELECT * FROM payment_orders WHERE id=?", (item["order_ref"],)).fetchone()
                if not item["identity_ok"]:
                    issue("IDENTITY_MISMATCH", item); continue
                if not order:
                    issue("UNKNOWN_ORDER", item); continue
                if order["transaction_id"] is not None and order["transaction_id"] != item["transaction_id"]:
                    issue("TRANSACTION_MISMATCH", item); continue
                if item["kind"] == "SUCCESS":
                    payments.add(order["id"])
                    if order["amount_cents"] != item["gross_cents"]:
                        issue("PAYMENT_AMOUNT", item, order["amount_cents"], item["gross_cents"])
                    if order["state"] not in ("PAID", "REFUNDING", "REFUNDED") or order["paid_at"] is None:
                        issue("UNCONFIRMED_PAYMENT", item)
                    elif not start <= order["paid_at"] < end:
                        issue("PAYMENT_DATE", item)
                else:
                    refunds.add(item["refund_no"])
                    refund = db.execute("SELECT * FROM provider_refunds WHERE refund_no=?", (item["refund_no"],)).fetchone()
                    if item["refund_cents"] > order["amount_cents"]:
                        issue("REFUND_AMOUNT", item, order["amount_cents"], item["refund_cents"])
                    if not refund:
                        issue("UNCONFIRMED_REFUND", item)
                    elif refund["order_id"] != order["id"] or refund["provider_id"] != item["provider_refund_id"]:
                        issue("REFUND_IDENTITY", item)
                    elif refund["amount_cents"] != item["refund_cents"]:
                        issue("REFUND_AMOUNT", item, refund["amount_cents"], item["refund_cents"])
                    elif refund["initiated_at"] is None or refund["state"] != "SUCCESS" and item["snapshot_status"] == "SUCCESS":
                        issue("REFUND_NEEDS_QUERY", item)
                    elif not start <= refund["initiated_at"] < end:
                        issue("REFUND_DATE", item)
            for order in db.execute("SELECT id,amount_cents FROM payment_orders WHERE paid_at>=? AND paid_at<? AND state IN ('PAID','REFUNDING','REFUNDED')", (start, end)):
                if order["id"] not in payments:
                    issue("LOCAL_PAYMENT_MISSING", expected=order["amount_cents"], order_id=order["id"])
            for refund in db.execute("SELECT refund_no,order_id,amount_cents FROM provider_refunds WHERE initiated_at>=? AND initiated_at<?", (start, end)):
                if refund["refund_no"] not in refunds:
                    issue("LOCAL_REFUND_MISSING", {"order_ref": refund["order_id"], "refund_no": refund["refund_no"]}, expected=refund["amount_cents"])
            report = {"bill_id": bill_id, "bill_date": bill["bill_date"], "total_rows": bill["total_rows"], "foreign_rows": bill["foreign_rows"], "own_rows": len(json.loads(bill["items_json"])), "issue_count": len(issues), "matched": not issues, "issues": issues}
            raw = encoded(report); report_hash = hashlib.sha256(raw).hexdigest()
            prior = db.execute("SELECT id FROM trade_bill_checks WHERE bill_id=? AND report_hash=?", (bill_id, report_hash)).fetchone()
            check_id, now = prior[0] if prior else secrets.token_hex(16), int(self.store.clock())
            if prior:
                db.execute("UPDATE trade_bill_checks SET checked_at=?,repeats=repeats+1 WHERE id=?", (now, check_id))
            else:
                db.execute("INSERT INTO trade_bill_checks VALUES(?,?,?,?,1,?,?)", (check_id, bill_id, report_hash, now, len(issues), raw.decode()))
            db.execute("UPDATE trade_bills SET last_check=? WHERE id=?", (check_id, bill_id))
        return report

    def verify(self, bill_id, limit=30):
        if type(limit) is not int or not 1 <= limit <= 100:
            raise ServiceError("INVALID_BILL_LIMIT", 400)
        report, failures, queried, seen = self.recheck(bill_id), [], 0, set()
        now = int(self.store.clock())
        with self.store.connect() as db:
            checks = {row["object_key"]: dict(row) for row in db.execute("SELECT * FROM trade_bill_queries WHERE bill_id=?", (bill_id,))}
        def key_for(item):
            return ("refund:" + item["refund_no"]) if item["refund_no"] else ("order:" + str(item["order_id"]))
        report["issues"].sort(key=lambda item: checks.get(key_for(item), {}).get("next_check", 0))
        for item in report["issues"]:
            if item["code"] not in ("UNCONFIRMED_PAYMENT", "UNCONFIRMED_REFUND", "REFUND_NEEDS_QUERY"):
                continue
            order_id, refund_no = item["order_id"], item["refund_no"]
            key = (order_id, refund_no)
            object_key = key_for(item)
            if key in seen or queried >= limit or checks.get(object_key, {}).get("next_check", 0) > now:
                continue
            seen.add(key); queried += 1
            failure = None
            try:
                if refund_no:
                    self.billing.refunds.ledger.import_refund(refund_no, order_id)
                else:
                    result = self.gateway.query(order_id)
                    if result.get("out_trade_no") != order_id:
                        raise ServiceError("PAYMENT_IDENTITY", 400)
                    self.billing.fulfill(result, "bill-query:" + bill_id + ":" + order_id)
            except ServiceError as exc:
                failure = exc.code
                failures.append({"order_id": order_id, "refund_no": refund_no, "code": exc.code})
            with self.store.transaction() as db:
                prior = db.execute("SELECT attempts FROM trade_bill_queries WHERE bill_id=? AND object_key=?", (bill_id, object_key)).fetchone()
                attempts = min(9999, prior[0] + 1) if prior else 1
                delay = min(1800, 60 * 2 ** min(attempts - 1, 5))
                db.execute("INSERT INTO trade_bill_queries VALUES(?,?,?,?,?) ON CONFLICT(bill_id,object_key) DO UPDATE SET attempts=excluded.attempts,next_check=excluded.next_check,last_error=excluded.last_error", (bill_id, object_key, attempts, int(self.store.clock()) + delay, failure))
        return {**self.recheck(bill_id), "queries": queried, "failures": failures}
