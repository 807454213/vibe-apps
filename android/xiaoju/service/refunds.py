"""Full-order refunds: public requests, local operator review, verified provider settlement."""
from __future__ import annotations

import secrets

try:
    from .service import ServiceError
except ImportError:
    from service import ServiceError

SCHEMA = """
CREATE TABLE IF NOT EXISTS refund_requests(
 id TEXT PRIMARY KEY, order_id TEXT NOT NULL REFERENCES payment_orders(id),
 amount_cents INTEGER NOT NULL, reason TEXT NOT NULL, state TEXT NOT NULL,
 created INTEGER NOT NULL, updated INTEGER NOT NULL, decision TEXT,
 held_credits INTEGER NOT NULL DEFAULT 0, provider_id TEXT UNIQUE, success_at INTEGER);
CREATE UNIQUE INDEX IF NOT EXISTS refund_active_order ON refund_requests(order_id) WHERE state NOT IN ('REJECTED','CLOSED');
CREATE TABLE IF NOT EXISTS refund_events(id TEXT PRIMARY KEY,refund_id TEXT NOT NULL REFERENCES refund_requests(id),created INTEGER NOT NULL);
"""


class Refunds:
    def __init__(self, billing):
        self.billing, self.store, self.gateway = billing, billing.store, billing.gateway
        with self.store.connect() as db:
            db.executescript(SCHEMA)
        try:
            from .settlements import RefundLedger
        except ImportError:
            from settlements import RefundLedger
        self.ledger = RefundLedger(self)

    @staticmethod
    def public(row):
        return {key: row[key] for key in ("id", "order_id", "amount_cents", "reason", "state", "created", "updated", "decision", "success_at")}

    def get(self, refund_id: str):
        with self.store.connect() as db:
            row = db.execute("SELECT * FROM refund_requests WHERE id=?", (refund_id,)).fetchone()
        if not row:
            raise ServiceError("REFUND_NOT_FOUND", 404)
        return dict(row)

    def for_order(self, order_id: str):
        with self.store.connect() as db:
            return [self.public(row) for row in db.execute("SELECT * FROM refund_requests WHERE order_id=? ORDER BY created,id", (order_id,))]

    def request(self, order_id: str, account: str, data: dict):
        if set(data) != {"reason"} or data["reason"] not in ("not_needed", "quality", "technical", "other"):
            raise ServiceError("INVALID_REFUND")
        self.store.rate("refund-request:" + account, 600, 8)
        now = int(self.store.clock())
        with self.store.transaction() as db:
            order = db.execute("SELECT * FROM payment_orders WHERE id=? AND account=?", (order_id, account)).fetchone()
            if not order:
                raise ServiceError("ORDER_NOT_FOUND", 404)
            if self.ledger.total(db, order_id) > 0 or db.execute("SELECT 1 FROM refund_reviews WHERE order_id=? AND state='OPEN'", (order_id,)).fetchone():
                raise ServiceError("REFUND_SUPPORT_REQUIRED", 409)
            prior = db.execute("SELECT * FROM refund_requests WHERE order_id=? AND state NOT IN ('REJECTED','CLOSED')", (order_id,)).fetchone()
            if prior:
                return self.public(prior)
            if order["state"] != "PAID":
                raise ServiceError("REFUND_STATE", 409)
            refund_id = secrets.token_hex(16)
            db.execute("INSERT INTO refund_requests(id,order_id,amount_cents,reason,state,created,updated) VALUES(?,?,?,?,'REQUESTED',?,?)",
                       (refund_id, order_id, order["amount_cents"], data["reason"], now, now))
        return self.public(self.get(refund_id))

    def reject(self, refund_id: str, decision: str):
        if decision not in ("support_required", "policy_review", "duplicate", "other"):
            raise ServiceError("INVALID_REFUND")
        with self.store.transaction() as db:
            row = db.execute("SELECT state FROM refund_requests WHERE id=?", (refund_id,)).fetchone()
            if not row:
                raise ServiceError("REFUND_NOT_FOUND", 404)
            if row[0] != "REQUESTED":
                raise ServiceError("REFUND_STATE", 409)
            db.execute("UPDATE refund_requests SET state='REJECTED',decision=?,updated=? WHERE id=?", (decision, int(self.store.clock()), refund_id))
        return self.public(self.get(refund_id))

    def cancel(self, order_id: str, account: str):
        self.billing.order(order_id, account)
        with self.store.transaction() as db:
            refund = db.execute("SELECT id,state FROM refund_requests WHERE order_id=? AND state NOT IN ('REJECTED','CLOSED')", (order_id,)).fetchone()
            if not refund or refund[1] != "REQUESTED":
                raise ServiceError("REFUND_STATE", 409)
            db.execute("UPDATE refund_requests SET state='REJECTED',decision='withdrawn',updated=? WHERE id=?", (int(self.store.clock()), refund[0]))
        return self.public(self.get(refund[0]))

    @staticmethod
    def rebuild_terms(db, account: str | None):
        if not account:
            return
        # Stable fulfillment sequence preserves renewal order even when several payments share a second.
        orders = db.execute("SELECT o.*,g.remaining FROM payment_orders o JOIN grants g ON g.id=o.grant_id WHERE o.account=? AND o.state='PAID' ORDER BY o.entitlement_seq", (account,)).fetchall()
        cursor = 0
        for order in orders:
            manual = db.execute("SELECT max(expires) FROM grants g WHERE account=? AND kind='member' AND created<=? AND NOT EXISTS(SELECT 1 FROM payment_orders o WHERE o.grant_id=g.id)", (account, order["fulfilled_at"])).fetchone()[0]
            days = order["entitlement_days"] if order["entitlement_days"] is not None else order["days"]
            if days == 0:
                db.execute("UPDATE grants SET expires=0 WHERE id=?", (order["grant_id"],))
                continue
            cursor = max(cursor, order["fulfilled_at"], manual or 0) + days * 86400
            db.execute("UPDATE grants SET expires=? WHERE id=?", (cursor, order["grant_id"]))

    def approve(self, refund_id: str):
        refund = self.get(refund_id)
        if refund["state"] != "REQUESTED":
            return self.resume(refund_id)
        order = self.billing.order(refund["order_id"])
        info = self.ledger.info(order["id"])
        if info["refunded_cents"] or info["refund_review_required"]:
            raise ServiceError("REFUND_SUPPORT_REQUIRED", 409)
        if order["state"] != "PAID" or not order["paid_at"] or int(self.store.clock()) - order["paid_at"] > 365 * 86400:
            raise ServiceError("REFUND_SUPPORT_REQUIRED", 409)
        # Official flow requires querying the paid transaction before submitting a refund.
        transaction = self.gateway.query(order["id"])
        self.billing.fulfill(transaction, "refund-check:" + order["id"])
        now = int(self.store.clock())
        with self.store.transaction() as db:
            current = db.execute("SELECT state FROM refund_requests WHERE id=?", (refund_id,)).fetchone()
            if current[0] != "REQUESTED":
                raise ServiceError("REFUND_STATE", 409)
            if db.execute("SELECT 1 FROM requests WHERE grant_id=? AND state='pending'", (order["grant_id"],)).fetchone():
                raise ServiceError("BUSY", 409)
            active = db.execute("SELECT state FROM payment_orders WHERE id=?", (order["id"],)).fetchone()
            if active[0] != "PAID":
                raise ServiceError("REFUND_STATE", 409)
            if self.ledger.total(db, order["id"]) or db.execute("SELECT 1 FROM refund_reviews WHERE order_id=? AND state='OPEN'", (order["id"],)).fetchone():
                raise ServiceError("REFUND_SUPPORT_REQUIRED", 409)
            grant = db.execute("SELECT remaining,expires FROM grants WHERE id=?", (order["grant_id"],)).fetchone()
            db.execute("UPDATE refund_requests SET state='APPROVED',held_credits=?,held_expires=?,decision='approved',updated=? WHERE id=?", (grant[0] if grant else 0, grant[1] if grant else 0, now, refund_id))
            db.execute("UPDATE grants SET remaining=0,expires=0 WHERE id=?", (order["grant_id"],))
            db.execute("UPDATE payment_orders SET state='REFUNDING',refund_hold_id=? WHERE id=?", (refund_id, order["id"]))
            self.rebuild_terms(db, order["account"])
        # An unknown timeout keeps the same refund ID and held entitlement, never creates a second refund.
        result = self.gateway.refund(self.get(refund_id), order)
        if result.get("out_refund_no") != refund_id:
            raise ServiceError("PAYMENT_IDENTITY", 400)
        self.settle(result, "submit:" + refund_id)
        return self.public(self.get(refund_id))

    def resume(self, refund_id: str):
        refund = self.get(refund_id)
        if refund["state"] in ("SUCCESS", "CLOSED", "REJECTED", "REQUESTED"):
            return self.public(refund)
        try:
            result = self.gateway.refund_query(refund_id)
        except ServiceError as exc:
            if exc.code != "REFUND_NOT_FOUND" or refund["state"] != "APPROVED":
                raise
            result = self.gateway.refund(refund, self.billing.order(refund["order_id"]))
        if result.get("out_refund_no") != refund_id:
            raise ServiceError("PAYMENT_IDENTITY", 400)
        self.settle(result, "query:" + refund_id + ":" + result.get("status", "unknown"))
        return self.public(self.get(refund_id))

    def settle(self, result: dict, event_id: str, *, notification=False):
        return self.ledger.record(result, event_id, notification=notification)

    def notification(self, headers: dict, raw: bytes):
        event_id, event_type, result = self.gateway.decrypt_resource(headers, raw, "refund", ("REFUND.SUCCESS", "REFUND.ABNORMAL", "REFUND.CLOSED"))
        if event_type != "REFUND." + str(result.get("refund_status")):
            raise ServiceError("INVALID_REFUND")
        self.settle(result, event_id, notification=True)
