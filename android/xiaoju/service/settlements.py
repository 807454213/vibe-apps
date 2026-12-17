"""Verified provider refund ledger, including refunds created outside this app."""
from __future__ import annotations

import hashlib
import re
from datetime import datetime

try:
    from .service import ServiceError
except ImportError:
    from service import ServiceError

REFUND_NO = r"[A-Za-z0-9_*|@-]{1,64}"
SCHEMA = """
CREATE TABLE IF NOT EXISTS provider_refunds(
 refund_no TEXT PRIMARY KEY, order_id TEXT NOT NULL REFERENCES payment_orders(id),
 provider_id TEXT NOT NULL UNIQUE,amount_cents INTEGER NOT NULL,state TEXT NOT NULL,
 success_at INTEGER,updated INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS refund_observations(event_hash TEXT PRIMARY KEY,refund_no TEXT NOT NULL,created INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS refund_reviews(
 order_id TEXT PRIMARY KEY REFERENCES payment_orders(id),kind TEXT NOT NULL,
 refunded_cents INTEGER NOT NULL,state TEXT NOT NULL,created INTEGER NOT NULL,updated INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS refund_adjustments(
 id INTEGER PRIMARY KEY,order_id TEXT NOT NULL REFERENCES payment_orders(id),refunded_cents INTEGER NOT NULL,
 from_remaining INTEGER NOT NULL,to_remaining INTEGER NOT NULL,from_days INTEGER NOT NULL,to_days INTEGER NOT NULL,
 decision TEXT NOT NULL,created INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS refund_alerts(
 refund_no TEXT PRIMARY KEY,provider_id TEXT NOT NULL,order_hash TEXT NOT NULL,code TEXT NOT NULL,
 state TEXT NOT NULL,created INTEGER NOT NULL,updated INTEGER NOT NULL);
"""


class RefundLedger:
    def __init__(self, refunds):
        self.refunds, self.store, self.gateway = refunds, refunds.store, refunds.gateway
        with self.store.connect() as db:
            db.executescript(SCHEMA)
        with self.store.transaction() as db:
            columns = {row[1] for row in db.execute("PRAGMA table_info(payment_orders)")}
            if "entitlement_days" not in columns:
                db.execute("ALTER TABLE payment_orders ADD COLUMN entitlement_days INTEGER")
                db.execute("UPDATE payment_orders SET entitlement_days=days")
            if "refund_hold_id" not in columns:
                db.execute("ALTER TABLE payment_orders ADD COLUMN refund_hold_id TEXT")
                db.execute("UPDATE payment_orders SET refund_hold_id=(SELECT id FROM refund_requests r WHERE r.order_id=payment_orders.id AND r.state IN ('APPROVED','PROCESSING','ABNORMAL') LIMIT 1) WHERE state='REFUNDING'")
            columns = {row[1] for row in db.execute("PRAGMA table_info(refund_requests)")}
            if "held_expires" not in columns:
                db.execute("ALTER TABLE refund_requests ADD COLUMN held_expires INTEGER NOT NULL DEFAULT 0")
            # Older candidates already have verified, completed app refunds; migrate their minimum ledger facts.
            db.execute("INSERT OR IGNORE INTO provider_refunds(refund_no,order_id,provider_id,amount_cents,state,success_at,updated) SELECT r.id,r.order_id,r.provider_id,r.amount_cents,r.state,r.success_at,r.updated FROM refund_requests r WHERE r.provider_id IS NOT NULL AND r.state IN ('SUCCESS','CLOSED','PROCESSING','ABNORMAL')")
            columns = {row[1] for row in db.execute("PRAGMA table_info(provider_refunds)")}
            if "initiated_at" not in columns:
                db.execute("ALTER TABLE provider_refunds ADD COLUMN initiated_at INTEGER")

    @staticmethod
    def total(db, order_id):
        return db.execute("SELECT coalesce(sum(amount_cents),0) FROM provider_refunds WHERE order_id=? AND state='SUCCESS'", (order_id,)).fetchone()[0]

    def record(self, result, event_id, *, notification=False):
        refund_no, provider = result.get("out_refund_no"), result.get("refund_id")
        state = result.get("refund_status") if notification else result.get("status")
        order_id, transaction = result.get("out_trade_no"), result.get("transaction_id")
        amount = result.get("amount")
        if not isinstance(refund_no, str) or not re.fullmatch(REFUND_NO, refund_no) or not isinstance(provider, str) or not re.fullmatch(r"[A-Za-z0-9]{16,64}", provider):
            raise ServiceError("INVALID_REFUND")
        if state not in ("PROCESSING", "ABNORMAL", "SUCCESS", "CLOSED") or not isinstance(order_id, str) or not 1 <= len(order_id) <= 64:
            raise ServiceError("INVALID_REFUND")
        if not isinstance(transaction, str) or not re.fullmatch(r"[A-Za-z0-9]{16,64}", transaction):
            raise ServiceError("PAYMENT_IDENTITY", 400)
        if (notification and result.get("mchid") != self.gateway.config.mchid) or ("mchid" in result and result["mchid"] != self.gateway.config.mchid):
            raise ServiceError("PAYMENT_IDENTITY", 400)
        if not isinstance(amount, dict) or any(type(amount.get(key)) is not int for key in ("total", "refund", "payer_total", "payer_refund")):
            raise ServiceError("PAYMENT_AMOUNT", 400)
        if amount.get("currency", "CNY" if notification else None) != "CNY" or not 0 < amount["refund"] <= amount["total"] or not 0 <= amount["payer_refund"] <= min(amount["refund"], amount["payer_total"]) or not 0 <= amount["payer_total"] <= amount["total"]:
            raise ServiceError("PAYMENT_AMOUNT", 400)
        now, success_at, initiated_at = int(self.store.clock()), None, None
        if "create_time" in result:
            try:
                value = datetime.fromisoformat(result["create_time"].replace("Z", "+00:00"))
                if value.utcoffset() is None:
                    raise ValueError()
                initiated_at = int(value.timestamp())
                if initiated_at > now + 300:
                    raise ValueError()
            except (KeyError, AttributeError, TypeError, ValueError) as exc:
                raise ServiceError("INVALID_REFUND") from exc
        if state == "SUCCESS":
            try:
                value = datetime.fromisoformat(result["success_time"].replace("Z", "+00:00"))
                if value.utcoffset() is None:
                    raise ValueError()
                success_at = int(value.timestamp())
            except (KeyError, TypeError, ValueError) as exc:
                raise ServiceError("INVALID_REFUND") from exc
            if success_at > now + 300:
                raise ServiceError("INVALID_REFUND")
        event_hash = hashlib.sha256(event_id.encode()).hexdigest()
        with self.store.transaction() as db:
            observed = db.execute("SELECT refund_no FROM refund_observations WHERE event_hash=?", (event_hash,)).fetchone()
            if observed and observed[0] != refund_no:
                raise ServiceError("PAYMENT_REPLAY", 409)
            order = db.execute("SELECT * FROM payment_orders WHERE id=?", (order_id,)).fetchone()
            own = db.execute("SELECT * FROM refund_requests WHERE id=?", (refund_no,)).fetchone()
            if own and own["order_id"] != order_id:
                raise ServiceError("PAYMENT_IDENTITY", 400)
            alert = db.execute("SELECT provider_id,order_hash FROM refund_alerts WHERE refund_no=?", (refund_no,)).fetchone()
            if alert and (alert[0] != provider or alert[1] != hashlib.sha256(order_id.encode()).hexdigest()):
                raise ServiceError("PAYMENT_REPLAY", 409)
            if db.execute("SELECT 1 FROM refund_alerts WHERE provider_id=? AND refund_no<>?", (provider, refund_no)).fetchone() or db.execute("SELECT 1 FROM provider_refunds WHERE provider_id=? AND refund_no<>?", (provider, refund_no)).fetchone():
                raise ServiceError("PAYMENT_REPLAY", 409)
            if order and amount["total"] != order["amount_cents"]:
                raise ServiceError("PAYMENT_AMOUNT", 400)
            if order and order["transaction_id"] and transaction != order["transaction_id"]:
                raise ServiceError("PAYMENT_IDENTITY", 400)
            if order and success_at is not None and success_at < (order["paid_at"] or order["created"]) - 300:
                raise ServiceError("INVALID_REFUND")
            if order and initiated_at is not None and (initiated_at < (order["paid_at"] or order["created"]) - 300 or (success_at is not None and initiated_at > success_at)):
                raise ServiceError("INVALID_REFUND")
            if not order:
                db.execute("INSERT INTO refund_alerts VALUES(?,?,?,'UNKNOWN_ORDER','OPEN',?,?) ON CONFLICT(refund_no) DO UPDATE SET updated=excluded.updated", (refund_no, provider, hashlib.sha256(order_id.encode()).hexdigest(), now, now))
                db.execute("INSERT OR IGNORE INTO refund_observations VALUES(?,?,?)", (event_hash, refund_no, now))
                return {"known_order": False, "refund_no": refund_no}
            previous = db.execute("SELECT * FROM provider_refunds WHERE refund_no=?", (refund_no,)).fetchone()
            other = db.execute("SELECT refund_no FROM provider_refunds WHERE provider_id=?", (provider,)).fetchone()
            if other and other[0] != refund_no:
                raise ServiceError("PAYMENT_REPLAY", 409)
            if previous:
                if initiated_at is not None and previous["initiated_at"] is not None and initiated_at != previous["initiated_at"]:
                    raise ServiceError("PAYMENT_IDENTITY", 400)
                if previous["order_id"] != order_id or previous["provider_id"] != provider or previous["amount_cents"] != amount["refund"]:
                    raise ServiceError("PAYMENT_REPLAY", 409)
                if previous["state"] in ("SUCCESS", "CLOSED"):
                    if state in ("SUCCESS", "CLOSED") and previous["state"] != state:
                        raise ServiceError("REFUND_STATE", 409)
                    state, success_at = previous["state"], previous["success_at"]
                elif previous["state"] == "ABNORMAL" and state == "PROCESSING":
                    state = "ABNORMAL"
            db.execute("INSERT INTO provider_refunds(refund_no,order_id,provider_id,amount_cents,state,success_at,updated,initiated_at) VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(refund_no) DO UPDATE SET state=excluded.state,success_at=excluded.success_at,updated=excluded.updated,initiated_at=coalesce(provider_refunds.initiated_at,excluded.initiated_at)", (refund_no, order_id, provider, amount["refund"], state, success_at, now, initiated_at))
            db.execute("INSERT OR IGNORE INTO refund_observations VALUES(?,?,?)", (event_hash, refund_no, now))
            db.execute("UPDATE refund_alerts SET state='RESOLVED',updated=? WHERE refund_no=?", (now, refund_no))
            total = self.total(db, order_id)
            self.sync_request(db, own, order, refund_no, provider, amount["refund"], state, success_at, total, now)
            if total >= order["amount_cents"]:
                if total > order["amount_cents"]:
                    raise ServiceError("PAYMENT_AMOUNT", 400)
                db.execute("UPDATE payment_orders SET state='REFUNDED',refund_hold_id=NULL,transaction_id=coalesce(transaction_id,?) WHERE id=?", (transaction, order_id))
                db.execute("UPDATE grants SET remaining=0,expires=0 WHERE id=?", (order["grant_id"],))
                db.execute("UPDATE refund_requests SET state='REJECTED',decision='external_refund',updated=? WHERE order_id=? AND state='REQUESTED' AND id<>?", (now, order_id, refund_no))
                db.execute("UPDATE refund_reviews SET state='RESOLVED',updated=? WHERE order_id=?", (now, order_id))
                self.refunds.rebuild_terms(db, order["account"])
            else:
                external_pending = db.execute("SELECT 1 FROM provider_refunds p WHERE p.order_id=? AND p.state IN ('PROCESSING','ABNORMAL') AND NOT EXISTS(SELECT 1 FROM refund_requests r WHERE r.id=p.refund_no AND r.state IN ('APPROVED','PROCESSING','ABNORMAL') AND r.decision<>'amount_review')", (order_id,)).fetchone()
                if total > 0 or external_pending:
                    kind = "PARTIAL" if total else "EXTERNAL_PENDING"
                    db.execute("INSERT INTO refund_reviews VALUES(?,?,?,'OPEN',?,?) ON CONFLICT(order_id) DO UPDATE SET kind=excluded.kind,refunded_cents=excluded.refunded_cents,state=CASE WHEN refund_reviews.refunded_cents<>excluded.refunded_cents OR excluded.kind='EXTERNAL_PENDING' THEN 'OPEN' ELSE refund_reviews.state END,updated=excluded.updated", (order_id, kind, total, now, now))
                else:
                    db.execute("UPDATE refund_reviews SET state='RESOLVED',updated=? WHERE order_id=? AND kind='EXTERNAL_PENDING'", (now, order_id))
            return {"known_order": True, "order_id": order_id, "refund_no": refund_no, "refund_cents": amount["refund"], "total_refunded": total}

    def sync_request(self, db, own, order, refund_no, provider, amount, state, success_at, total, now):
        """Update app requests in the same transaction as the canonical provider receipt."""
        if not own or own["state"] == "REJECTED":
            return
        if own["amount_cents"] != amount:
            db.execute("UPDATE refund_requests SET state='ABNORMAL',decision='amount_review',updated=? WHERE id=? AND state NOT IN ('SUCCESS','CLOSED')", (now, refund_no))
            return
        if own["state"] == "REQUESTED" and state in ("PROCESSING", "ABNORMAL"):
            grant = db.execute("SELECT remaining,expires FROM grants WHERE id=?", (order["grant_id"],)).fetchone()
            db.execute("UPDATE refund_requests SET held_credits=?,held_expires=? WHERE id=?", (grant[0] if grant else 0, grant[1] if grant else 0, refund_no))
            db.execute("UPDATE grants SET remaining=0,expires=0 WHERE id=?", (order["grant_id"],))
            db.execute("UPDATE payment_orders SET state='REFUNDING',refund_hold_id=? WHERE id=? AND state='PAID'", (refund_no, order["id"]))
            self.refunds.rebuild_terms(db, order["account"])
        db.execute("UPDATE refund_requests SET state=?,provider_id=?,success_at=?,updated=? WHERE id=?", (state, provider, success_at, now, refund_no))
        if state == "CLOSED" and own["state"] in ("APPROVED", "PROCESSING", "ABNORMAL"):
            if total < order["amount_cents"]:
                db.execute("UPDATE payment_orders SET state='PAID' WHERE id=?", (order["id"],))
            if total == 0:
                db.execute("UPDATE grants SET remaining=? WHERE id=?", (own["held_credits"], order["grant_id"]))
                db.execute("UPDATE payment_orders SET refund_hold_id=NULL WHERE id=?", (order["id"],))
                self.refunds.rebuild_terms(db, order["account"])

    def info(self, order_id):
        with self.store.connect() as db:
            row = db.execute("SELECT state FROM refund_reviews WHERE order_id=?", (order_id,)).fetchone()
            order = db.execute("SELECT entitlement_days,grant_id FROM payment_orders WHERE id=?", (order_id,)).fetchone()
            grant = db.execute("SELECT remaining FROM grants WHERE id=?", (order["grant_id"],)).fetchone() if order else None
            return {"refund_review_required": bool(row and row[0] == "OPEN"), "refunded_cents": self.total(db, order_id),
                    "entitlement_days": order["entitlement_days"] if order else 0, "order_remaining": grant[0] if grant else 0}

    def review(self, order_id, *, expected_remaining, confirmed_refunded, remaining, days):
        values = (expected_remaining, confirmed_refunded, remaining, days)
        if any(type(value) is not int or value < 0 for value in values):
            raise ServiceError("INVALID_REFUND")
        now = int(self.store.clock())
        with self.store.transaction() as db:
            case = db.execute("SELECT * FROM refund_reviews WHERE order_id=?", (order_id,)).fetchone()
            order = db.execute("SELECT * FROM payment_orders WHERE id=?", (order_id,)).fetchone()
            if not case or not order or case["state"] != "OPEN" or case["kind"] != "PARTIAL" or not 0 < self.total(db, order_id) == confirmed_refunded < order["amount_cents"]:
                raise ServiceError("REFUND_STATE", 409)
            grant = db.execute("SELECT * FROM grants WHERE id=?", (order["grant_id"],)).fetchone()
            if not grant or grant["remaining"] != expected_remaining:
                raise ServiceError("ENTITLEMENT_CHANGED", 409)
            if db.execute("SELECT 1 FROM requests WHERE grant_id=? AND state='pending'", (order["grant_id"],)).fetchone():
                raise ServiceError("BUSY", 409)
            if db.execute("SELECT 1 FROM provider_refunds WHERE order_id=? AND state IN ('PROCESSING','ABNORMAL')", (order_id,)).fetchone():
                raise ServiceError("REFUND_PENDING", 409)
            requests = db.execute("SELECT r.*,p.state AS provider_state FROM refund_requests r LEFT JOIN provider_refunds p ON p.refund_no=r.id WHERE r.order_id=?", (order_id,)).fetchall()
            if any(row["state"] in ("APPROVED", "PROCESSING", "ABNORMAL") and row["provider_state"] not in ("SUCCESS", "CLOSED") for row in requests):
                raise ServiceError("REFUND_PENDING", 409)
            allowed = grant["remaining"] if grant["expires"] > 0 else next((row["held_credits"] for row in requests if row["id"] == order["refund_hold_id"]), 0)
            if remaining > min(allowed, order["credits"]) or days > (order["entitlement_days"] if order["entitlement_days"] is not None else order["days"]):
                raise ServiceError("INVALID_REFUND")
            if days == 0 and remaining:
                raise ServiceError("INVALID_REFUND")
            previous_days = order["entitlement_days"] if order["entitlement_days"] is not None else order["days"]
            db.execute("INSERT INTO refund_adjustments(order_id,refunded_cents,from_remaining,to_remaining,from_days,to_days,decision,created) VALUES(?,?,?,?,?,?,'customer_agreed',?)", (order_id, confirmed_refunded, grant["remaining"], remaining, previous_days, days, now))
            db.execute("UPDATE grants SET remaining=? WHERE id=?", (remaining, order["grant_id"]))
            db.execute("UPDATE payment_orders SET state='PAID',entitlement_days=?,refund_hold_id=NULL WHERE id=?", (days, order_id))
            db.execute("UPDATE refund_requests SET state='REJECTED',decision='partial_reviewed',updated=? WHERE order_id=? AND state IN ('REQUESTED','APPROVED','PROCESSING','ABNORMAL')", (now, order_id))
            db.execute("UPDATE refund_reviews SET state='RESOLVED',updated=? WHERE order_id=?", (now, order_id))
            self.refunds.rebuild_terms(db, order["account"])
        return self.info(order_id)

    def import_refund(self, refund_no, order_id):
        self.refunds.billing.order(order_id)
        result = self.gateway.refund_query(refund_no)
        if result.get("out_trade_no") != order_id or result.get("out_refund_no") != refund_no:
            raise ServiceError("PAYMENT_IDENTITY", 400)
        self.refunds.settle(result, "import:" + refund_no + ":" + result.get("status", "unknown"))
        return self.info(order_id)
