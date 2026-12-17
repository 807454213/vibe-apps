"""WeChat Pay API v3 APP orders. No simulated success or client-side membership grant."""
from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import secrets
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit, quote

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

try:
    from .service import NoRedirect, ServiceError, Store, encoded
except ImportError:
    from service import NoRedirect, ServiceError, Store, encoded


@dataclass(frozen=True)
class Product:
    amount_cents: int
    credits: int = 300
    days: int = 30
    id: str = "monthly"
    title: str = "小句30天会员"

    def __post_init__(self):
        if type(self.amount_cents) is not int or not 1 <= self.amount_cents <= 100000 or not 1 <= self.credits <= 100000 or self.days != 30:
            raise ValueError("Invalid membership product; price must be confirmed by the operator")

    def public(self):
        return {"id": self.id, "title": self.title, "amount_cents": self.amount_cents, "currency": "CNY",
                "credits": self.credits, "duration_days": self.days, "auto_renew": False}

    @classmethod
    def environment(cls):
        # No default sales price: the measured costs and actual merchant category must be checked first.
        return cls(int(os.environ["REPLY_MONTHLY_PRICE_CENTS"]), int(os.environ.get("REPLY_MONTHLY_CREDITS", "300")))


@dataclass(frozen=True)
class PurchaseTerms:
    version: str
    merchant: str
    terms_url: str
    privacy_url: str
    support_email: str

    def __post_init__(self):
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,40}", self.version) or not 1 <= len(self.merchant.strip()) <= 80 or any(ord(c) < 32 for c in self.merchant):
            raise ValueError("A real merchant and published terms version are required")
        for value in (self.terms_url, self.privacy_url):
            url = urlsplit(value)
            if url.scheme != "https" or not url.hostname or url.username or url.password or url.query or url.fragment or len(value) > 500:
                raise ValueError("Published legal pages must use HTTPS")
        if not re.fullmatch(r"[^\s@]+@[^\s@]+\.[^\s@]+", self.support_email):
            raise ValueError("A working support address is required")

    def public(self):
        return {"version": self.version, "merchant": self.merchant, "terms_url": self.terms_url,
                "privacy_url": self.privacy_url, "support_email": self.support_email}

    @classmethod
    def environment(cls):
        return cls(*(os.environ.get(key, "") for key in ("REPLY_TERMS_VERSION", "REPLY_MERCHANT_NAME", "REPLY_TERMS_URL", "REPLY_PRIVACY_URL", "REPLY_SUPPORT_EMAIL")))


@dataclass(frozen=True)
class WechatConfig:
    appid: str
    mchid: str
    merchant_serial: str
    platform_key_id: str
    private_key: bytes = field(repr=False)
    platform_key: bytes = field(repr=False)
    api_v3_key: bytes = field(repr=False)
    notify_url: str = ""

    def __post_init__(self):
        if not re.fullmatch(r"wx[a-fA-F0-9]{16}", self.appid) or not re.fullmatch(r"[0-9]{6,20}", self.mchid):
            raise ValueError("Invalid merchant AppID or merchant ID")
        if not re.fullmatch(r"[a-zA-Z0-9_]{10,128}", self.platform_key_id) or not re.fullmatch(r"[A-Fa-f0-9]{8,80}", self.merchant_serial):
            raise ValueError("Invalid payment key identifiers")
        private = serialization.load_pem_private_key(self.private_key, password=None)
        public = serialization.load_pem_public_key(self.platform_key)
        if not isinstance(private, rsa.RSAPrivateKey) or private.key_size < 2048 or not isinstance(public, rsa.RSAPublicKey) or public.key_size < 2048 or len(self.api_v3_key) != 32:
            raise ValueError("Payment keys must be RSA-2048+ and a 32-byte APIv3 key")
        if not self.notify_url.startswith("https://") or "?" in self.notify_url or "#" in self.notify_url:
            raise ValueError("Invalid payment notification URL")

    @classmethod
    def environment(cls, public_url: str):
        def read(name):
            value = os.environ.get(name, "")
            if not value:
                raise ValueError(f"Missing {name}")
            return Path(value).read_bytes()
        return cls(os.environ["WECHAT_APP_ID"], os.environ["WECHAT_MCH_ID"], os.environ["WECHAT_MERCHANT_SERIAL"],
                   os.environ["WECHAT_PLATFORM_KEY_ID"], read("WECHAT_MERCHANT_KEY_FILE"), read("WECHAT_PLATFORM_KEY_FILE"),
                   read("WECHAT_API_V3_KEY_FILE").strip(), public_url.rstrip("/") + "/v1/payments/wechat/notify")


class WechatGateway:
    def __init__(self, config: WechatConfig, clock=time.time):
        self.config, self.clock = config, clock
        self.private = serialization.load_pem_private_key(config.private_key, password=None)
        self.public = serialization.load_pem_public_key(config.platform_key)
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def sign(self, message: bytes) -> str:
        return base64.b64encode(self.private.sign(message, padding.PKCS1v15(), hashes.SHA256())).decode("ascii")

    def verify(self, headers: dict, body: bytes):
        headers = {k.lower(): v for k, v in headers.items()}
        try:
            timestamp, nonce = headers["wechatpay-timestamp"], headers["wechatpay-nonce"]
            if not timestamp.isascii() or not timestamp.isdigit() or abs(int(self.clock()) - int(timestamp)) > 300 or not 8 <= len(nonce) <= 128:
                raise ValueError()
            if headers["wechatpay-serial"] != self.config.platform_key_id:
                raise ValueError()
            signature = base64.b64decode(headers["wechatpay-signature"], validate=True)
            message = timestamp.encode() + b"\n" + nonce.encode() + b"\n" + body + b"\n"
            self.public.verify(signature, message, padding.PKCS1v15(), hashes.SHA256())
        except Exception as exc:
            raise ServiceError("PAYMENT_SIGNATURE", 401) from exc

    def authorization(self, method: str, path: str, body: bytes = b"") -> str:
        timestamp, nonce = str(int(self.clock())), secrets.token_hex(16)
        message = (method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n").encode() + body + b"\n"
        return ('WECHATPAY2-SHA256-RSA2048 mchid="' + self.config.mchid + '",nonce_str="' + nonce +
                         '",signature="' + self.sign(message) + '",timestamp="' + timestamp + '",serial_no="' + self.config.merchant_serial + '"')

    def request(self, method: str, path: str, data: dict | None = None) -> dict:
        body = encoded(data) if data is not None else b""
        request = urllib.request.Request("https://api.mch.weixin.qq.com" + path, body if data is not None else None,
            {"Authorization": self.authorization(method, path, body), "Accept": "application/json", "Content-Type": "application/json",
             "Wechatpay-Serial": self.config.platform_key_id, "User-Agent": "Xiaoju-Payments/1"}, method=method)
        try:
            with self.opener.open(request, timeout=8) as response:
                result = response.read(65537)
                if len(result) > 65536:
                    raise ValueError()
                self.verify(dict(response.headers), result)
                if not result:
                    return {}
                parsed = json.loads(result)
                if not isinstance(parsed, dict):
                    raise ValueError()
                return parsed
        except ServiceError:
            raise
        except urllib.error.HTTPError as exc:
            try:
                error_body = exc.read(65537)
                if len(error_body) > 65536:
                    raise ServiceError("PAYMENT_PROVIDER", 503)
                self.verify(dict(exc.headers), error_body)
                failure = json.loads(error_body)
                code = failure.get("code") if isinstance(failure, dict) else None
                if path.startswith("/v3/bill/tradebill?") and exc.code == 400:
                    if code == "NO_STATEMENT_EXIST":
                        raise ServiceError("BILL_NO_STATEMENT", 404) from exc
                    if code == "STATEMENT_CREATING":
                        raise ServiceError("BILL_NOT_READY", 503) from exc
                if exc.code == 404 and code in ("ORDER_NOT_EXIST", "ORDERNOTEXIST"):
                    raise ServiceError("PAYMENT_ORDER_MISSING", 404) from exc
                if exc.code == 404 and code == "RESOURCE_NOT_EXISTS":
                    raise ServiceError("REFUND_NOT_FOUND", 404) from exc
                raise ServiceError("PAYMENT_PROVIDER", 503) from exc
            except (ValueError, UnicodeError) as invalid:
                raise ServiceError("PAYMENT_PROVIDER", 503) from invalid
            finally:
                exc.close()
        except Exception as exc:
            raise ServiceError("PAYMENT_PROVIDER", 503) from exc

    def prepay(self, order: dict):
        expires = datetime.fromtimestamp(order["expires"], timezone.utc).isoformat()
        result = self.request("POST", "/v3/pay/transactions/app", {"appid": self.config.appid, "mchid": self.config.mchid,
            "description": order["title"], "out_trade_no": order["id"], "notify_url": self.config.notify_url,
            "time_expire": expires, "amount": {"total": order["amount_cents"], "currency": "CNY"}})
        prepay = result.get("prepay_id")
        if not isinstance(prepay, str) or not re.fullmatch(r"[A-Za-z0-9_-]{8,128}", prepay):
            raise ServiceError("PAYMENT_PROVIDER", 503)
        return prepay

    def app_parameters(self, prepay: str):
        nonce, timestamp = secrets.token_hex(16), str(int(self.clock()))
        signature = self.sign((self.config.appid + "\n" + timestamp + "\n" + nonce + "\n" + prepay + "\n").encode())
        return {"appid": self.config.appid, "partnerid": self.config.mchid, "prepayid": prepay,
                "package": "Sign=WXPay", "noncestr": nonce, "timestamp": timestamp, "sign": signature}

    def query(self, order_id: str):
        if not re.fullmatch(r"[a-f0-9]{32}", order_id):
            raise ServiceError("INVALID_ORDER")
        return self.request("GET", "/v3/pay/transactions/out-trade-no/" + order_id + "?mchid=" + self.config.mchid)

    def close(self, order_id: str):
        self.request("POST", "/v3/pay/transactions/out-trade-no/" + order_id + "/close", {"mchid": self.config.mchid})

    def refund(self, refund: dict, order: dict):
        return self.request("POST", "/v3/refund/domestic/refunds", {
            "transaction_id": order["transaction_id"], "out_refund_no": refund["id"], "reason": "小句会员全额退款",
            "notify_url": self.config.notify_url.rsplit("/", 1)[0] + "/refund-notify",
            "amount": {"refund": order["amount_cents"], "total": order["amount_cents"], "currency": "CNY"}})

    def refund_query(self, refund_id: str):
        if not isinstance(refund_id, str) or not re.fullmatch(r"[A-Za-z0-9_*|@-]{1,64}", refund_id):
            raise ServiceError("REFUND_NOT_FOUND", 404)
        return self.request("GET", "/v3/refund/domestic/refunds/" + quote(refund_id, safe=""))

    def decrypt_resource(self, headers: dict, body: bytes, original_type: str, event_types: tuple[str, ...]):
        self.verify(headers, body)
        try:
            payload = json.loads(body)
            resource = payload["resource"]
            if payload["event_type"] not in event_types or resource["algorithm"] != "AEAD_AES_256_GCM" or resource["original_type"] != original_type:
                raise ValueError()
            notification_id = payload["id"]
            if not isinstance(notification_id, str) or not 1 <= len(notification_id) <= 128:
                raise ValueError()
            plain = AESGCM(self.config.api_v3_key).decrypt(resource["nonce"].encode(), base64.b64decode(resource["ciphertext"], validate=True), resource.get("associated_data", "").encode())
            transaction = json.loads(plain)
            if not isinstance(transaction, dict):
                raise ValueError()
            return notification_id, payload["event_type"], transaction
        except Exception as exc:
            raise ServiceError("PAYMENT_PAYLOAD", 400) from exc

    def decrypt_notification(self, headers: dict, body: bytes):
        notification, _, transaction = self.decrypt_resource(headers, body, "transaction", ("TRANSACTION.SUCCESS",))
        return notification, transaction


PAYMENT_SCHEMA = """
CREATE TABLE IF NOT EXISTS payment_orders(
 id TEXT PRIMARY KEY, account TEXT REFERENCES accounts(id) ON DELETE SET NULL,
 request_id TEXT NOT NULL, product TEXT NOT NULL, title TEXT NOT NULL,
 amount_cents INTEGER NOT NULL, credits INTEGER NOT NULL, days INTEGER NOT NULL,
 created INTEGER NOT NULL, expires INTEGER NOT NULL, state TEXT NOT NULL,
 prepay_id TEXT, transaction_id TEXT UNIQUE, grant_id TEXT REFERENCES grants(id) ON DELETE SET NULL,
 paid_at INTEGER, UNIQUE(account,request_id));
CREATE TABLE IF NOT EXISTS payment_events(id TEXT PRIMARY KEY,order_id TEXT NOT NULL REFERENCES payment_orders(id),created INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS payment_orders_account ON payment_orders(account,created);
"""


class Billing:
    def __init__(self, store: Store, gateway: WechatGateway, product: Product, terms: PurchaseTerms | None = None):
        self.store, self.gateway, self.product = store, gateway, product
        self.terms = terms
        self.sales_open = True
        with store.connect() as db:
            db.executescript(PAYMENT_SCHEMA)
        with store.transaction() as db:
            columns = {row[1] for row in db.execute("PRAGMA table_info(payment_orders)")}
            if "terms_version" not in columns:
                db.execute("ALTER TABLE payment_orders ADD COLUMN terms_version TEXT")
            if "entitlement_seq" not in columns:
                db.execute("ALTER TABLE payment_orders ADD COLUMN entitlement_seq INTEGER")
                db.execute("ALTER TABLE payment_orders ADD COLUMN fulfilled_at INTEGER")
                old = db.execute("SELECT o.id,g.created FROM payment_orders o JOIN grants g ON g.id=o.grant_id WHERE o.state='PAID' ORDER BY g.created,g.expires,o.id").fetchall()
                for sequence, row in enumerate(old, 1):
                    db.execute("UPDATE payment_orders SET entitlement_seq=?,fulfilled_at=? WHERE id=?", (sequence, row[1], row[0]))
        try:
            from .refunds import Refunds
        except ImportError:
            from refunds import Refunds
        self.refunds = Refunds(self)

    def order(self, order_id: str, account: str | None = None):
        with self.store.connect() as db:
            row = db.execute("SELECT * FROM payment_orders WHERE id=?", (order_id,)).fetchone()
        if not row or (account is not None and row["account"] != account):
            raise ServiceError("ORDER_NOT_FOUND", 404)
        return dict(row)

    @staticmethod
    def public(order: dict):
        return {key: order[key] for key in ("id", "product", "title", "amount_cents", "credits", "days", "created", "expires", "state", "paid_at", "terms_version")}

    def create(self, account: str, data: dict):
        if not self.sales_open:
            raise ServiceError("PAYMENTS_DISABLED", 503)
        expected = {"product", "request_id", "terms_version"} if self.terms else {"product", "request_id"}
        if set(data) != expected or data["product"] != self.product.id or not isinstance(data["request_id"], str) or not re.fullmatch(r"[A-Za-z0-9-]{16,80}", data["request_id"]):
            raise ServiceError("INVALID_ORDER")
        self.store.rate("orders:" + account, 600, 8)
        now = int(self.store.clock())
        created = False
        with self.store.transaction() as db:
            owner = db.execute("SELECT username FROM accounts WHERE id=?", (account,)).fetchone()
            if not owner or not owner[0]:
                raise ServiceError("REGISTER_BEFORE_PURCHASE", 403)
            previous = db.execute("SELECT id,terms_version FROM payment_orders WHERE account=? AND request_id=?", (account, data["request_id"])).fetchone()
            if previous:
                if previous[1] != data.get("terms_version"):
                    raise ServiceError("IDEMPOTENCY_CONFLICT", 409)
                order_id = previous[0]
            else:
                if self.terms and data["terms_version"] != self.terms.version:
                    raise ServiceError("TERMS_CHANGED", 409)
                pending = db.execute("SELECT 1 FROM payment_orders WHERE account=? AND state IN ('CREATED','PENDING')", (account,)).fetchone()
                if pending:
                    raise ServiceError("PAYMENT_PENDING", 409)
                order_id = secrets.token_hex(16)
                db.execute("INSERT INTO payment_orders(id,account,request_id,product,title,amount_cents,credits,days,created,expires,state) VALUES(?,?,?,?,?,?,?,?,?,?,'CREATED')",
                    (order_id, account, data["request_id"], self.product.id, self.product.title, self.product.amount_cents, self.product.credits, self.product.days, now, now + 900))
                db.execute("UPDATE payment_orders SET terms_version=?,entitlement_days=days WHERE id=?", (data.get("terms_version"), order_id))
                created = True
        order = self.order(order_id, account)
        if created:
            # Unknown timeout remains CREATED and is reconciled by query, never reported as paid.
            prepay = self.gateway.prepay(order)
            with self.store.connect() as db:
                db.execute("UPDATE payment_orders SET prepay_id=?,state='PENDING' WHERE id=? AND state='CREATED'", (prepay, order_id))
            order = self.order(order_id, account)
        result = {"order": self.public(order)}
        if order["state"] == "PENDING" and order["prepay_id"] and order["expires"] > now:
            result["wechat_app"] = self.gateway.app_parameters(order["prepay_id"])
        return result

    def fulfill(self, transaction: dict, event_id: str):
        cfg = self.gateway.config
        if transaction.get("appid") != cfg.appid or transaction.get("mchid") != cfg.mchid or transaction.get("trade_type") != "APP" or transaction.get("trade_state") != "SUCCESS":
            raise ServiceError("PAYMENT_IDENTITY", 400)
        amount = transaction.get("amount")
        order_id, transaction_id = transaction.get("out_trade_no"), transaction.get("transaction_id")
        if not isinstance(amount, dict) or type(amount.get("total")) is not int or amount.get("currency") != "CNY" or not isinstance(transaction_id, str) or not re.fullmatch(r"[A-Za-z0-9]{16,64}", transaction_id):
            raise ServiceError("PAYMENT_AMOUNT", 400)
        if not isinstance(order_id, str) or not re.fullmatch(r"[a-f0-9]{32}", order_id):
            raise ServiceError("INVALID_ORDER")
        try:
            when = datetime.fromisoformat(transaction["success_time"].replace("Z", "+00:00"))
            if when.utcoffset() is None:
                raise ValueError()
            paid_at = int(when.timestamp())
        except (KeyError, ValueError, TypeError) as exc:
            raise ServiceError("PAYMENT_PAYLOAD", 400) from exc
        now = int(self.store.clock())
        if paid_at > now + 300:
            raise ServiceError("PAYMENT_PAYLOAD", 400)
        with self.store.transaction() as db:
            row = db.execute("SELECT * FROM payment_orders WHERE id=?", (order_id,)).fetchone()
            if not row:
                raise ServiceError("ORDER_NOT_FOUND", 404)
            order = dict(row)
            if amount["total"] != order["amount_cents"] or paid_at < order["created"] - 300:
                raise ServiceError("PAYMENT_AMOUNT", 400)
            previous_event = db.execute("SELECT order_id FROM payment_events WHERE id=?", (event_id,)).fetchone()
            if previous_event and previous_event[0] != order_id:
                raise ServiceError("PAYMENT_REPLAY", 409)
            if order["state"] in ("PAID", "REFUNDING", "REFUNDED"):
                if order["transaction_id"] != transaction_id:
                    raise ServiceError("PAYMENT_REPLAY", 409)
                # A verified refund can arrive before the first successful-payment notification.
                db.execute("UPDATE payment_orders SET paid_at=coalesce(paid_at,?) WHERE id=?", (paid_at, order_id))
                return
            if not order["account"]:
                raise ServiceError("ORDER_NOT_FOUND", 404)
            if order["state"] not in ("CREATED", "PENDING"):
                raise ServiceError("PAYMENT_STATE", 409)
            other = db.execute("SELECT id FROM payment_orders WHERE transaction_id=?", (transaction_id,)).fetchone()
            if other:
                raise ServiceError("PAYMENT_REPLAY", 409)
            until = db.execute("SELECT max(expires) FROM grants WHERE account=? AND kind='member' AND expires>?", (order["account"], now)).fetchone()[0]
            expires = max(now, until or now) + order["days"] * 86400
            grant = secrets.token_hex(16)
            db.execute("INSERT INTO grants VALUES(?,?,?,?,?,?,?)", (grant, order["account"], "member", order["credits"], order["credits"], expires, now))
            sequence = db.execute("SELECT coalesce(max(entitlement_seq),0)+1 FROM payment_orders").fetchone()[0]
            db.execute("UPDATE payment_orders SET state='PAID',transaction_id=?,grant_id=?,paid_at=?,entitlement_seq=?,fulfilled_at=? WHERE id=?", (transaction_id, grant, paid_at, sequence, now, order_id))
            db.execute("INSERT OR IGNORE INTO payment_events VALUES(?,?,?)", (event_id, order_id, now))

    def notification(self, headers: dict, raw: bytes):
        notification, transaction = self.gateway.decrypt_notification(headers, raw)
        self.fulfill(transaction, notification)

    def reconcile(self, order_id: str, account: str | None):
        order = self.order(order_id, account)
        if order["state"] not in ("CREATED", "PENDING"):
            return {"order": self.public(order)}
        try:
            result = self.gateway.query(order_id)
        except ServiceError as exc:
            if exc.code != "PAYMENT_ORDER_MISSING" or order["state"] != "CREATED":
                raise
            with self.store.connect() as db:
                db.execute("UPDATE payment_orders SET state='CLOSED' WHERE id=? AND state='CREATED'", (order_id,))
            return {"order": self.public(self.order(order_id, account))}
        if result.get("out_trade_no") != order_id or result.get("mchid") != self.gateway.config.mchid or result.get("appid") != self.gateway.config.appid:
            raise ServiceError("PAYMENT_IDENTITY", 400)
        if result.get("trade_state") == "SUCCESS":
            self.fulfill(result, "query:" + result.get("transaction_id", ""))
        elif result.get("trade_state") in ("CLOSED", "REVOKED", "PAYERROR"):
            with self.store.connect() as db:
                db.execute("UPDATE payment_orders SET state='CLOSED' WHERE id=? AND state IN ('CREATED','PENDING')", (order_id,))
        return {"order": self.public(self.order(order_id, account))}

    def handle(self, method: str, path: str, data: dict, account: str):
        if method == "POST" and path == "/v1/orders":
            return self.create(account, data)
        if (method == "GET" and path == "/v1/orders") or (method == "POST" and path == "/v1/orders/list"):
            return self.list_orders(account, data)
        match = re.fullmatch(r"/v1/orders/([a-f0-9]{32})(/refresh|/close|/refund|/refund/cancel|/pay)?", path)
        if not match:
            raise ServiceError("ORDER_NOT_FOUND", 404)
        order_id, action = match.groups()
        self.store.rate("order-query:" + account, 60, 20)
        order = self.order(order_id, account)
        if method == "GET" and action is None:
            return {"order": self.public(order), "refunds": self.refunds.for_order(order_id), **self.refunds.ledger.info(order_id)}
        if method == "POST" and action == "/refund":
            return {"refund": self.refunds.request(order_id, account, data)}
        if method == "POST" and action == "/refund/cancel":
            if data:
                raise ServiceError("INVALID_REFUND")
            return {"refund": self.refunds.cancel(order_id, account)}
        if method == "POST" and action == "/refresh":
            self.reconcile(order_id, account)
            for refund in self.refunds.for_order(order_id):
                if refund["state"] in ("APPROVED", "PROCESSING", "ABNORMAL"):
                    self.refunds.resume(refund["id"])
            return {"order": self.public(self.order(order_id, account)), "refunds": self.refunds.for_order(order_id), **self.refunds.ledger.info(order_id)}
        if method == "POST" and action == "/pay":
            if not self.sales_open:
                raise ServiceError("PAYMENTS_DISABLED", 503)
            if set(data) != {"terms_version"} or not self.terms or data["terms_version"] != self.terms.version or order["terms_version"] != self.terms.version:
                raise ServiceError("TERMS_CHANGED", 409)
            self.reconcile(order_id, account)
            order = self.order(order_id, account)
            result = {"order": self.public(order)}
            if order["state"] == "PENDING" and order["prepay_id"] and order["expires"] > int(self.store.clock()):
                result["wechat_app"] = self.gateway.app_parameters(order["prepay_id"])
            return result
        if method == "POST" and action == "/close":
            self.reconcile(order_id, account)
            order = self.order(order_id, account)
            if order["state"] in ("CREATED", "PENDING"):
                self.gateway.close(order_id)
                with self.store.connect() as db:
                    db.execute("UPDATE payment_orders SET state='CLOSED' WHERE id=? AND state IN ('CREATED','PENDING')", (order_id,))
            return {"order": self.public(self.order(order_id, account))}
        raise ServiceError("METHOD_NOT_ALLOWED", 405)

    def list_orders(self, account: str, data: dict):
        self.store.rate("order-list:" + account, 60, 30)
        if set(data) - {"before"}:
            raise ServiceError("INVALID_ORDER")
        before = data.get("before")
        with self.store.connect() as db:
            if before is None:
                rows = db.execute("SELECT * FROM payment_orders WHERE account=? ORDER BY created DESC,id DESC LIMIT 21", (account,)).fetchall()
            else:
                if not isinstance(before, str) or not re.fullmatch(r"[a-f0-9]{32}", before):
                    raise ServiceError("INVALID_ORDER")
                cursor = db.execute("SELECT created FROM payment_orders WHERE id=? AND account=?", (before, account)).fetchone()
                if not cursor:
                    raise ServiceError("ORDER_NOT_FOUND", 404)
                rows = db.execute("SELECT * FROM payment_orders WHERE account=? AND (created<? OR (created=? AND id<?)) ORDER BY created DESC,id DESC LIMIT 21", (account, cursor[0], cursor[0], before)).fetchall()
        return {"orders": [self.public(dict(row)) for row in rows[:20]], "next_before": rows[19]["id"] if len(rows) > 20 else None}
