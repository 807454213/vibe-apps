"""Local integration server. Bind loopback only; never expose this HTTP runner publicly."""
from __future__ import annotations

import argparse
import base64
import contextlib
import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_BODY = 4 * 1024 * 1024
VERSION = "1.8.0-rc5"
# Scrypt deliberately uses significant memory. Bound it independently of HTTP concurrency.
PASSWORD_SLOTS = threading.BoundedSemaphore(4)
PROMPTS = json.loads(Path(__file__).with_name("prompt-contract.json").read_text(encoding="utf-8"))
SAMPLE = {"replies": [
    {"topic": "本地样例一", "text": "可以先说说你最在意的部分，我们一起想想。"},
    {"topic": "本地样例二", "text": "先不急着决定，给自己一点时间也可以。"},
    {"topic": "本地样例三", "text": "你更希望我帮你想办法，还是先听你说说？"},
]}


class ServiceError(Exception):
    def __init__(self, code: str, status: int = 400):
        self.code, self.status = code, status


def digest(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def encoded(value: object) -> bytes:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode()


def text(value: object, maximum: int, *, blank: bool = True) -> str:
    if not isinstance(value, str):
        raise ServiceError("INVALID_INPUT")
    try:
        if len(value.encode("utf-16-le")) // 2 > maximum:
            raise ServiceError("INVALID_INPUT")
    except UnicodeError as exc:
        raise ServiceError("INVALID_INPUT") from exc
    if any(ord(c) < 32 and c not in "\n\t" for c in value) or (not blank and not value.strip()):
        raise ServiceError("INVALID_INPUT")
    return value.strip()


def password_hash(password: str, salt: str) -> str:
    if not PASSWORD_SLOTS.acquire(blocking=False):
        raise ServiceError("BUSY", 503)
    try:
        return hashlib.scrypt(password.encode(), salt=bytes.fromhex(salt), n=32768, r=8, p=3,
                              maxmem=64 * 1024 * 1024, dklen=32).hex()
    finally:
        PASSWORD_SLOTS.release()


def validated_password(password: object) -> str:
    if not isinstance(password, str) or not 10 <= len(password) <= 128 or any(ord(c) < 32 for c in password):
        raise ServiceError("INVALID_ACCOUNT")
    return password


def credentials(data: dict) -> tuple[str, str]:
    username, password = data.get("username"), validated_password(data.get("password"))
    if not isinstance(username, str) or not re.fullmatch(r"[a-zA-Z0-9_]{3,32}", username):
        raise ServiceError("INVALID_ACCOUNT")
    return username.lower(), password


@dataclass(frozen=True)
class Config:
    db: Path
    mode: str = "mock"
    trial: int = 10
    daily_limit: int = 1000
    max_inflight: int = 4
    per_minute: int = 6
    model: str = ""
    api_key: str = field(default="", repr=False)
    strict_images: bool = False
    new_guests_daily: int = 1000

    @classmethod
    def environment(cls, db: Path) -> Config:
        mode = os.environ.get("REPLY_MODEL_MODE", "mock")
        if mode not in ("mock", "ark"):
            raise ValueError("REPLY_MODEL_MODE must be mock or ark")
        model, key = os.environ.get("REPLY_MODEL_ID", ""), os.environ.get("REPLY_API_KEY", "")
        if mode == "ark" and os.environ.get("REPLY_API_KEY_FILE"):
            key = Path(os.environ["REPLY_API_KEY_FILE"]).read_text(encoding="utf-8").strip()
        if mode == "ark" and (os.environ.get("REPLY_ALLOW_REAL_MODEL") != "1" or
                not re.fullmatch(r"[a-zA-Z0-9._:/-]{1,180}", model) or not key or "\n" in key or "\r" in key):
            raise ValueError("Real model requires explicit opt-in and server-only credentials; values were not logged")
        return cls(db, mode, model=model, api_key=key if mode == "ark" else "")


SCHEMA = """
CREATE TABLE IF NOT EXISTS accounts(id TEXT PRIMARY KEY, username TEXT UNIQUE, salt TEXT, password_hash TEXT, created INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS account_recovery(account TEXT PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,secret_hash TEXT NOT NULL,created INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS installations(secret_hash TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, linked INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS installation_tombstones(secret_hash TEXT PRIMARY KEY, expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS sessions(token_hash TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, expires INTEGER NOT NULL, created INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS sessions_account ON sessions(account);
CREATE TABLE IF NOT EXISTS grants(id TEXT PRIMARY KEY, account TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, kind TEXT NOT NULL, remaining INTEGER NOT NULL CHECK(remaining>=0), total INTEGER NOT NULL, expires INTEGER NOT NULL, created INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS grants_account ON grants(account);
CREATE TABLE IF NOT EXISTS requests(account TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, id TEXT NOT NULL, fingerprint TEXT NOT NULL, state TEXT NOT NULL, grant_id TEXT NOT NULL REFERENCES grants(id) ON DELETE CASCADE, created INTEGER NOT NULL, input_tokens INTEGER, output_tokens INTEGER, PRIMARY KEY(account,id));
CREATE TABLE IF NOT EXISTS daily(day INTEGER PRIMARY KEY, attempts INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS guest_daily(day INTEGER PRIMARY KEY, count INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS rate_limits(bucket TEXT NOT NULL, window INTEGER NOT NULL, count INTEGER NOT NULL, expires INTEGER NOT NULL, PRIMARY KEY(bucket,window));
"""


class Store:
    def __init__(self, config: Config, clock=time.time):
        self.config, self.clock = config, clock
        config.db.parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.executescript(SCHEMA)

    @contextlib.contextmanager
    def connect(self):
        db = sqlite3.connect(self.config.db, timeout=10, isolation_level=None)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        try:
            yield db
        finally:
            db.close()

    @contextlib.contextmanager
    def transaction(self):
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            try:
                yield db
                db.execute("COMMIT")
            except BaseException:
                db.execute("ROLLBACK")
                raise

    def rate(self, bucket: str, seconds: int, limit: int):
        now = int(self.clock())
        window = now // seconds
        with self.transaction() as db:
            # Buckets contain a purpose and salted/hashed identity, never credentials or a raw IP.
            row = db.execute("SELECT count FROM rate_limits WHERE bucket=? AND window=?", (bucket, window)).fetchone()
            if row and row[0] >= limit:
                raise ServiceError("RATE_LIMIT", 429)
            db.execute("INSERT INTO rate_limits VALUES(?,?,1,?) ON CONFLICT(bucket,window) DO UPDATE SET count=count+1", (bucket, window, (window + 3) * seconds))
            # Keep at most the recent windows for this rate class.
            db.execute("DELETE FROM rate_limits WHERE expires<?", (now,))

    def _session(self, db, account: str) -> str:
        now, token = int(self.clock()), secrets.token_urlsafe(32)
        db.execute("DELETE FROM sessions WHERE expires<=?", (now,))
        db.execute("INSERT INTO sessions VALUES(?,?,?,?)", (digest(token), account, now + 30 * 86400, now))
        rows = db.execute("SELECT token_hash FROM sessions WHERE account=? ORDER BY created DESC,rowid DESC LIMIT -1 OFFSET 8", (account,)).fetchall()
        db.executemany("DELETE FROM sessions WHERE token_hash=?", [(r[0],) for r in rows])
        return token

    def authenticate(self, token: str) -> str:
        if not re.fullmatch(r"[A-Za-z0-9_-]{40,100}", token):
            raise ServiceError("SESSION_EXPIRED", 401)
        with self.connect() as db:
            row = db.execute("SELECT account FROM sessions WHERE token_hash=? AND expires>?", (digest(token), int(self.clock()))).fetchone()
        if not row:
            raise ServiceError("SESSION_EXPIRED", 401)
        return row[0]

    def guest(self, secret: object, ip: str) -> dict:
        if not isinstance(secret, str) or not re.fullmatch(r"[A-Za-z0-9_-]{40,100}", secret):
            raise ServiceError("INVALID_INPUT")
        self.rate("guest:" + digest(ip), 3600, 20)
        now = int(self.clock())
        with self.transaction() as db:
            db.execute("DELETE FROM installation_tombstones WHERE expires<=?", (now,))
            trial = 0 if db.execute("SELECT 1 FROM installation_tombstones WHERE secret_hash=?", (digest(secret),)).fetchone() else self.config.trial
            row = db.execute("SELECT account,linked FROM installations WHERE secret_hash=?", (digest(secret),)).fetchone()
            if row and row[1]:
                raise ServiceError("LOGIN_REQUIRED", 401)
            if row:
                account = row[0]
            else:
                created_today = db.execute("SELECT count FROM guest_daily WHERE day=?", (now // 86400,)).fetchone()
                if created_today and created_today[0] >= self.config.new_guests_daily:
                    raise ServiceError("DAILY_LIMIT", 429)
                db.execute("INSERT INTO guest_daily VALUES(?,1) ON CONFLICT(day) DO UPDATE SET count=count+1", (now // 86400,))
                account = secrets.token_hex(16)
                db.execute("INSERT INTO accounts(id,created) VALUES(?,?)", (account, now))
                db.execute("INSERT INTO installations(secret_hash,account) VALUES(?,?)", (digest(secret), account))
                db.execute("INSERT INTO grants VALUES(?,?,?,?,?,?,?)", (secrets.token_hex(16), account, "trial", trial, trial, now + 365 * 86400, now))
            token = self._session(db, account)
        return {"token": token, "account": self.account(account)}

    def register(self, account: str, data: dict, *, with_recovery=False) -> dict:
        username, password = credentials(data)
        salt = secrets.token_hex(16)
        value = password_hash(password, salt)
        recovery_code = secrets.token_hex(32)
        with self.transaction() as db:
            row = db.execute("SELECT username FROM accounts WHERE id=?", (account,)).fetchone()
            if not row or row[0]:
                raise ServiceError("ALREADY_REGISTERED", 409)
            try:
                db.execute("UPDATE accounts SET username=?,salt=?,password_hash=? WHERE id=?", (username, salt, value, account))
            except sqlite3.IntegrityError as exc:
                raise ServiceError("ACCOUNT_UNAVAILABLE", 409) from exc
            db.execute("UPDATE installations SET linked=1 WHERE account=?", (account,))
            db.execute("INSERT INTO account_recovery VALUES(?,?,?)", (account, digest(recovery_code), int(self.clock())))
        result = self.account(account)
        return {"account": result, "recovery_code": recovery_code} if with_recovery else result

    def login(self, data: dict, ip: str) -> dict:
        self.rate("login:" + digest(ip), 600, 12)
        username, password = credentials(data)
        with self.connect() as db:
            row = db.execute("SELECT id,salt,password_hash FROM accounts WHERE username=?", (username,)).fetchone()
        calculated = password_hash(password, row[1] if row else "00" * 16)
        if not row or not hmac.compare_digest(calculated, row[2]):
            raise ServiceError("LOGIN_FAILED", 401)
        with self.transaction() as db:
            current = db.execute("SELECT password_hash FROM accounts WHERE id=?", (row[0],)).fetchone()
            if not current or not hmac.compare_digest(current[0], row[2]):
                raise ServiceError("LOGIN_FAILED", 401)
            token = self._session(db, row[0])
        return {"token": token, "account": self.account(row[0])}

    def recovery_code(self, account: str, data: dict) -> str:
        password = validated_password(data.get("password"))
        with self.connect() as db:
            row = db.execute("SELECT salt,password_hash FROM accounts WHERE id=?", (account,)).fetchone()
        if not row or not row[1] or not hmac.compare_digest(password_hash(password, row[0]), row[1]):
            raise ServiceError("LOGIN_FAILED", 401)
        code = secrets.token_hex(32)
        with self.transaction() as db:
            current = db.execute("SELECT password_hash FROM accounts WHERE id=?", (account,)).fetchone()
            if not current or not hmac.compare_digest(current[0], row[1]):
                raise ServiceError("LOGIN_FAILED", 401)
            db.execute("INSERT INTO account_recovery VALUES(?,?,?) ON CONFLICT(account) DO UPDATE SET secret_hash=excluded.secret_hash,created=excluded.created", (account, digest(code), int(self.clock())))
        return code

    def reset_password(self, data: dict, ip: str) -> dict:
        self.rate("recovery-ip:" + digest(ip), 3600, 8)
        if set(data) != {"username", "recovery_code", "new_password"}:
            raise ServiceError("RECOVERY_FAILED", 401)
        username, password = credentials({"username": data["username"], "password": data["new_password"]})
        self.rate("recovery-account:" + digest(username), 3600, 5)
        value = data["recovery_code"]
        code = value.replace("-", "").replace(" ", "").lower() if isinstance(value, str) and len(value) <= 100 else ""
        if not re.fullmatch(r"[a-f0-9]{64}", code):
            raise ServiceError("RECOVERY_FAILED", 401)
        with self.connect() as db:
            row = db.execute("SELECT a.id,r.secret_hash FROM accounts a JOIN account_recovery r ON r.account=a.id WHERE a.username=?", (username,)).fetchone()
        if not hmac.compare_digest(digest(code), row[1] if row else "0" * 64) or not row:
            raise ServiceError("RECOVERY_FAILED", 401)
        salt, replacement = secrets.token_hex(16), secrets.token_hex(32)
        calculated = password_hash(password, salt)
        with self.transaction() as db:
            changed = db.execute("UPDATE account_recovery SET secret_hash=?,created=? WHERE account=? AND secret_hash=?", (digest(replacement), int(self.clock()), row[0], row[1])).rowcount
            if changed != 1:
                raise ServiceError("RECOVERY_FAILED", 401)
            db.execute("UPDATE accounts SET salt=?,password_hash=? WHERE id=?", (salt, calculated, row[0]))
            db.execute("DELETE FROM sessions WHERE account=?", (row[0],))
            token = self._session(db, row[0])
        return {"token": token, "account": self.account(row[0]), "recovery_code": replacement}

    def logout(self, token: str):
        with self.connect() as db:
            db.execute("DELETE FROM sessions WHERE token_hash=?", (digest(token),))

    def account(self, account: str) -> dict:
        now = int(self.clock())
        with self.connect() as db:
            row = db.execute("SELECT username FROM accounts WHERE id=?", (account,)).fetchone()
            grants = db.execute("SELECT kind,remaining,total,expires FROM grants WHERE account=? AND expires>?", (account, now)).fetchall()
        if not row:
            raise ServiceError("SESSION_EXPIRED", 401)
        members = [g for g in grants if g["kind"] == "member"]
        return {"id": account, "username": row[0], "trial_remaining": sum(g["remaining"] for g in grants if g["kind"] == "trial"),
                "member_remaining": sum(g["remaining"] for g in members), "member_until": max((g["expires"] for g in members), default=0),
                "mode": self.config.mode, "payments_enabled": False}

    def grant(self, username: str, credits: int, days: int):
        if not 1 <= credits <= 100000 or not 1 <= days <= 366:
            raise ValueError("Invalid test entitlement")
        with self.transaction() as db:
            row = db.execute("SELECT id FROM accounts WHERE username=?", (username.lower(),)).fetchone()
            if not row:
                raise ValueError("Account not found")
            now = int(self.clock())
            db.execute("INSERT INTO grants VALUES(?,?,?,?,?,?,?)", (secrets.token_hex(16), row[0], "member", credits, credits, now + days * 86400, now))

    @staticmethod
    def return_credit(db, grant_id):
        # A failed generation must not resurrect a fully refunded grant. If its refund
        # is still processing, preserve the credit in the held balance for a possible CLOSED receipt.
        returned = db.execute("UPDATE grants SET remaining=remaining+1 WHERE id=? AND expires>0", (grant_id,)).rowcount
        if not returned and db.execute("SELECT 1 FROM sqlite_master WHERE name='refund_requests'").fetchone():
            db.execute("UPDATE refund_requests SET held_credits=held_credits+1 WHERE state IN ('APPROVED','PROCESSING','ABNORMAL') AND order_id IN (SELECT id FROM payment_orders WHERE grant_id=? AND state='REFUNDING')", (grant_id,))

    def reserve(self, account: str, request_id: str, fingerprint: str) -> str:
        now = int(self.clock())
        with self.transaction() as db:
            # Recover crashed operations conservatively; never retry their upstream call.
            old = db.execute("SELECT account,id,grant_id FROM requests WHERE state='pending' AND created<?", (now - 120,)).fetchall()
            for row in old:
                self.return_credit(db, row["grant_id"])
                db.execute("UPDATE requests SET state='failed' WHERE account=? AND id=?", (row["account"], row["id"]))
            previous = db.execute("SELECT fingerprint,state FROM requests WHERE account=? AND id=?", (account, request_id)).fetchone()
            if previous:
                if previous[0] != fingerprint:
                    raise ServiceError("IDEMPOTENCY_CONFLICT", 409)
                return previous[1]
            if db.execute("SELECT count(*) FROM requests WHERE state='pending'").fetchone()[0] >= self.config.max_inflight:
                raise ServiceError("BUSY", 429)
            if db.execute("SELECT count(*) FROM requests WHERE account=? AND state='pending'", (account,)).fetchone()[0]:
                raise ServiceError("BUSY", 429)
            if db.execute("SELECT count(*) FROM requests WHERE account=? AND created>?", (account, now - 60)).fetchone()[0] >= self.config.per_minute:
                raise ServiceError("RATE_LIMIT", 429)
            attempts = db.execute("SELECT attempts FROM daily WHERE day=?", (now // 86400,)).fetchone()
            if attempts and attempts[0] >= self.config.daily_limit:
                raise ServiceError("DAILY_LIMIT", 429)
            grant = db.execute("SELECT id FROM grants WHERE account=? AND expires>? AND remaining>0 ORDER BY CASE kind WHEN 'member' THEN 0 ELSE 1 END,expires LIMIT 1", (account, now)).fetchone()
            if not grant:
                raise ServiceError("QUOTA_EXHAUSTED", 402)
            db.execute("UPDATE grants SET remaining=remaining-1 WHERE id=?", (grant[0],))
            db.execute("INSERT INTO requests(account,id,fingerprint,state,grant_id,created) VALUES(?,?,?,'pending',?,?)", (account, request_id, fingerprint, grant[0], now))
            db.execute("INSERT INTO daily VALUES(?,1) ON CONFLICT(day) DO UPDATE SET attempts=attempts+1", (now // 86400,))
            return "new"

    def finish(self, account: str, request_id: str, success: bool, usage: dict | None = None):
        usage = usage or {}
        def count(name):
            value = usage.get(name)
            return value if type(value) is int and 0 <= value <= 10000000 else None
        with self.transaction() as db:
            row = db.execute("SELECT grant_id FROM requests WHERE account=? AND id=? AND state='pending'", (account, request_id)).fetchone()
            if row:
                if not success:
                    self.return_credit(db, row[0])
                db.execute("UPDATE requests SET state=?,input_tokens=?,output_tokens=? WHERE account=? AND id=?", ("succeeded" if success else "failed", count("prompt_tokens"), count("completion_tokens"), account, request_id))

    def delete(self, account: str, data: dict):
        with self.connect() as db:
            row = db.execute("SELECT salt,password_hash FROM accounts WHERE id=?", (account,)).fetchone()
        if row and row[1]:
            password = validated_password(data.get("password"))
            if not hmac.compare_digest(password_hash(password, row[0]), row[1]):
                raise ServiceError("LOGIN_FAILED", 401)
        with self.transaction() as db:
            if db.execute("SELECT 1 FROM requests WHERE account=? AND state='pending'", (account,)).fetchone():
                raise ServiceError("BUSY", 409)
            if db.execute("SELECT 1 FROM sqlite_master WHERE name='payment_orders'").fetchone():
                if db.execute("SELECT 1 FROM payment_orders WHERE account=? AND state IN ('CREATED','PENDING')", (account,)).fetchone():
                    raise ServiceError("PAYMENT_PENDING", 409)
                if db.execute("SELECT 1 FROM sqlite_master WHERE name='refund_requests'").fetchone() and db.execute("SELECT 1 FROM refund_requests r JOIN payment_orders o ON o.id=r.order_id WHERE o.account=? AND r.state IN ('REQUESTED','APPROVED','PROCESSING','ABNORMAL')", (account,)).fetchone():
                    raise ServiceError("REFUND_PENDING", 409)
                if db.execute("SELECT 1 FROM sqlite_master WHERE name='refund_reviews'").fetchone() and db.execute("SELECT 1 FROM refund_reviews r JOIN payment_orders o ON o.id=r.order_id WHERE o.account=? AND r.state='OPEN'", (account,)).fetchone():
                    raise ServiceError("REFUND_PENDING", 409)
            db.execute("INSERT OR REPLACE INTO installation_tombstones SELECT secret_hash,? FROM installations WHERE account=?", (int(self.clock()) + 90 * 86400, account))
            db.execute("DELETE FROM accounts WHERE id=?", (account,))


def validate_replies(data: object) -> dict:
    if not isinstance(data, dict):
        raise ServiceError("MODEL_FORMAT", 502)
    if data.get("needs_more_context") is True:
        raise ServiceError("NEEDS_CONTEXT", 422)
    rows = data.get("replies")
    if not isinstance(rows, list) or len(rows) != 3:
        raise ServiceError("MODEL_FORMAT", 502)
    try:
        clean = [{"topic": text(r.get("topic"), 24, blank=False), "text": text(r.get("text"), 280, blank=False)} for r in rows if isinstance(r, dict)]
        if len(clean) != 3 or any(len(r["topic"]) < 2 or "\n" in r["topic"] or "\t" in r["topic"] for r in clean) or len({r["topic"] for r in clean}) != 3 or len({r["text"] for r in clean}) != 3:
            raise ValueError()
        return {"replies": clean}
    except (ServiceError, ValueError, AttributeError) as exc:
        raise ServiceError("MODEL_FORMAT", 502) from exc


def generation_input(data: dict, *, strict_image: bool = False) -> dict:
    if set(data) - {"request_id", "image_base64", "kind", "app", "refinement", "profile", "previous"}:
        raise ServiceError("INVALID_INPUT")
    request_id = data.get("request_id")
    if not isinstance(request_id, str) or not re.fullmatch(r"[a-zA-Z0-9-]{16,80}", request_id):
        raise ServiceError("INVALID_INPUT")
    image = data.get("image_base64")
    if not isinstance(image, str) or len(image) > 3 * 1024 * 1024:
        raise ServiceError("INVALID_IMAGE")
    try:
        raw = base64.b64decode(image, validate=True)
    except (ValueError, TypeError) as exc:
        raise ServiceError("INVALID_IMAGE") from exc
    if not 100 <= len(raw) <= 2 * 1024 * 1024 or not raw.startswith(b"\xff\xd8\xff") or not raw.endswith(b"\xff\xd9"):
        raise ServiceError("INVALID_IMAGE")
    if strict_image:
        # Decode and strip metadata in memory before an untrusted image reaches the model.
        import io
        import warnings
        from PIL import Image
        try:
            with warnings.catch_warnings():
                warnings.simplefilter("error", Image.DecompressionBombWarning)
                with Image.open(io.BytesIO(raw)) as probe:
                    if probe.format != "JPEG" or min(probe.size) < 100 or max(probe.size) > 4096 or probe.width * probe.height > 12_000_000:
                        raise ValueError()
                    probe.verify()
                with Image.open(io.BytesIO(raw)) as decoded:
                    decoded.load()
                    clean = decoded.convert("RGB")
                    try:
                        target = io.BytesIO()
                        clean.save(target, format="JPEG", quality=85)
                        if target.tell() > 2 * 1024 * 1024:
                            raise ValueError()
                        image = base64.b64encode(target.getvalue()).decode("ascii")
                    finally:
                        clean.close()
        except (Exception, Image.DecompressionBombError) as exc:
            raise ServiceError("INVALID_IMAGE") from exc
    kind, app = data.get("kind", "UNKNOWN"), data.get("app", "other")
    if kind not in ("PRIVATE", "GROUP", "UNKNOWN") or app not in ("com.tencent.mm", "com.tencent.mobileqq", "com.hpbr.bosszhipin", "other"):
        raise ServiceError("INVALID_INPUT")
    profile = data.get("profile")
    if profile is not None:
        if not isinstance(profile, dict) or set(profile) - {"nickname", "background", "personality", "style", "boundaries"}:
            raise ServiceError("INVALID_INPUT")
        profile = {key: text(profile.get(key, ""), 40 if key == "nickname" else 240) for key in ("nickname", "background", "personality", "style", "boundaries")}
    previous = data.get("previous", [])
    if not isinstance(previous, list) or len(previous) > 3:
        raise ServiceError("INVALID_INPUT")
    return {"request_id": request_id, "image_base64": image, "kind": kind, "app": app,
            "refinement": text(data.get("refinement", ""), 1000), "profile": profile,
            "previous": [text(p, 280) for p in previous]}


def model_body(config: Config, data: dict) -> dict:
    prompt = PROMPTS[data["app"] + ":" + data["kind"]]
    task = "请先核对发言归属和讨论对象，再根据当前话题和我已经说过的内容，给我三个合适的后续接法。"
    if data["previous"]:
        task += "这次请换不同表达，避免重复这些候选：" + "；".join(data["previous"])
    if data["profile"] and any(data["profile"].values()):
        task += "\n长期个人资料（按需参考，不要主动披露）：\n" + json.dumps(data["profile"], ensure_ascii=False)
    if data["refinement"]:
        task += "\n本次调整方向（仅用于本次会话，优先于长期表达偏好）：\n" + data["refinement"]
    return {"model": config.model, "stream": False, "max_tokens": 700, "messages": [
        {"role": "system", "content": prompt},
        {"role": "user", "content": [{"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + data["image_base64"]}},
                                     {"type": "text", "text": task}]}]}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class ArkProvider:
    def __init__(self, config: Config):
        self.config = config
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

    def __call__(self, data: dict) -> tuple[dict, dict]:
        request = urllib.request.Request("https://ark.cn-beijing.volces.com/api/v3/chat/completions", encoded(model_body(self.config, data)),
                                         {"Authorization": "Bearer " + self.config.api_key, "Content-Type": "application/json"})
        try:
            deadline = time.monotonic() + 25
            with self.opener.open(request, timeout=8) as response:
                body = bytearray()
                while True:
                    if time.monotonic() > deadline:
                        raise ServiceError("MODEL_TIMEOUT", 504)
                    part = response.read1(8192)
                    if not part:
                        break
                    body.extend(part)
                    if len(body) > 128 * 1024:
                        raise ServiceError("MODEL_FORMAT", 502)
            payload = json.loads(body)
            choice = payload["choices"][0]
            if choice.get("finish_reason") == "length":
                raise ServiceError("MODEL_FORMAT", 502)
            source = choice["message"]["content"].strip()
            if source.startswith("```json") and source.endswith("```"):
                source = source[7:-3].strip()
            return validate_replies(json.loads(source)), payload.get("usage", {})
        except urllib.error.HTTPError as exc:
            exc.close()
            raise ServiceError("MODEL_RATE_LIMIT" if exc.code == 429 else "MODEL_UNAVAILABLE", 503) from exc
        except (TimeoutError, urllib.error.URLError) as exc:
            raise ServiceError("MODEL_UNAVAILABLE", 503) from exc
        except (ValueError, KeyError, IndexError, TypeError, AttributeError) as exc:
            raise ServiceError("MODEL_FORMAT", 502) from exc


class Application:
    def __init__(self, config: Config, provider=None, clock=time.time):
        self.config, self.clock = config, clock
        self.store = Store(config, clock)
        self.provider = provider or (ArkProvider(config) if config.mode == "ark" else lambda data: (SAMPLE, {}))
        self.cache: dict[tuple[str, str], tuple[float, dict]] = {}
        self.cache_lock = threading.Lock()
        self.password_slots = threading.BoundedSemaphore(2)
        self.image_slots = threading.BoundedSemaphore(config.max_inflight)

    def handle(self, method: str, path: str, data: dict, token: str = "", ip: str = "127.0.0.1") -> dict:
        if method == "GET" and path == "/health":
            return {"version": VERSION, "mode": self.config.mode, "payments_enabled": False}
        if method == "GET" and path == "/v1/products":
            return {"payments_enabled": False, "products": []}
        if method == "POST" and path == "/v1/sessions/guest":
            return self.store.guest(data.get("installation_secret"), ip)
        if method == "POST" and path == "/v1/sessions/login":
            if not self.password_slots.acquire(blocking=False):
                raise ServiceError("BUSY", 429)
            try:
                return self.store.login(data, ip)
            finally:
                self.password_slots.release()
        if method == "POST" and path == "/v1/sessions/recover":
            if not self.password_slots.acquire(blocking=False):
                raise ServiceError("BUSY", 429)
            try:
                return self.store.reset_password(data, ip)
            finally:
                self.password_slots.release()
        account = self.store.authenticate(token)
        if method == "GET" and path == "/v1/account":
            return {"account": self.store.account(account)}
        if method == "GET" and path == "/v1/orders":
            with self.store.connect() as db:
                if not db.execute("SELECT 1 FROM sqlite_master WHERE name='payment_orders'").fetchone():
                    return {"orders": [], "next_before": None}
            raise ServiceError("PAYMENTS_DISABLED", 503)
        if method == "POST" and path == "/v1/account/register":
            self.store.rate("register:" + account, 600, 6)
            if not self.password_slots.acquire(blocking=False):
                raise ServiceError("BUSY", 429)
            try:
                return self.store.register(account, data, with_recovery=True)
            finally:
                self.password_slots.release()
        if method == "POST" and path == "/v1/account/recovery-code":
            self.store.rate("recovery-rotate:" + account, 3600, 5)
            if not self.password_slots.acquire(blocking=False):
                raise ServiceError("BUSY", 429)
            try:
                return {"recovery_code": self.store.recovery_code(account, data)}
            finally:
                self.password_slots.release()
        if method == "POST" and path == "/v1/sessions/logout":
            self.store.logout(token)
            return {"ok": True}
        if method == "POST" and path == "/v1/account/delete":
            self.store.rate("delete:" + account, 600, 6)
            if not self.password_slots.acquire(blocking=False):
                raise ServiceError("BUSY", 429)
            try:
                self.store.delete(account, data)
            finally:
                self.password_slots.release()
            with self.cache_lock:
                self.cache = {k: v for k, v in self.cache.items() if k[0] != account}
            return {"ok": True}
        if method == "POST" and path == "/v1/replies":
            self.store.rate("generation-input:" + account, 60, self.config.per_minute)
            if not self.image_slots.acquire(blocking=False):
                raise ServiceError("BUSY", 429)
            try:
                valid = generation_input(data, strict_image=self.config.strict_images)
            finally:
                self.image_slots.release()
            request_id = valid["request_id"]
            state = self.store.reserve(account, request_id, hashlib.sha256(encoded(valid)).hexdigest())
            if state != "new":
                with self.cache_lock:
                    cached = self.cache.get((account, request_id))
                if state == "succeeded" and cached and cached[0] > self.clock():
                    return {**cached[1], "account": self.store.account(account)}
                raise ServiceError("REQUEST_PENDING" if state == "pending" else "REQUEST_FINISHED", 409)
            try:
                result, usage = self.provider(valid)
                result = validate_replies(result)
                self.store.finish(account, request_id, True, usage)
                response = {**result, "mode": self.config.mode}
                with self.cache_lock:
                    now = self.clock()
                    self.cache = {k: v for k, v in self.cache.items() if v[0] > now}
                    if len(self.cache) >= 2000:
                        self.cache.pop(next(iter(self.cache)))
                    self.cache[(account, request_id)] = (now + 300, response)
                return {**response, "account": self.store.account(account)}
            except Exception:
                self.store.finish(account, request_id, False)
                raise
        raise ServiceError("NOT_FOUND", 404)


class LocalServer(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, address, app: Application):
        if address[0] not in ("127.0.0.1", "::1", "localhost"):
            raise ValueError("This local HTTP runner only binds loopback; public deployment requires a reviewed TLS gateway")
        self.app, self.slots = app, threading.BoundedSemaphore(16)
        super().__init__(address, Handler)

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    server_version = "XiaojuLocal/1"
    sys_version = ""
    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def log_message(self, *_):
        pass  # No request body, account, token, IP, or URL logging.

    def do_GET(self):
        self.dispatch()

    def do_POST(self):
        self.dispatch()

    def dispatch(self):
        try:
            if self.headers.get("Origin") or self.headers.get("Transfer-Encoding"):
                raise ServiceError("INVALID_REQUEST")
            expected = {f"127.0.0.1:{self.server.server_port}", f"localhost:{self.server.server_port}"}
            if self.headers.get("Host") not in expected:
                raise ServiceError("INVALID_HOST")
            data = {}
            if self.command == "POST":
                if self.headers.get_content_type() != "application/json":
                    raise ServiceError("JSON_REQUIRED", 415)
                lengths = self.headers.get_all("Content-Length", [])
                if len(lengths) != 1 or not lengths[0].isascii() or not lengths[0].isdigit():
                    raise ServiceError("INVALID_REQUEST")
                length = int(lengths[0])
                if not 0 < length <= MAX_BODY:
                    raise ServiceError("BODY_TOO_LARGE", 413)
                raw = self.rfile.read(length)
                if len(raw) != length:
                    raise ServiceError("INVALID_REQUEST")
                try:
                    data = json.loads(raw)
                except (ValueError, UnicodeError, RecursionError) as exc:
                    raise ServiceError("INVALID_JSON") from exc
                if not isinstance(data, dict):
                    raise ServiceError("INVALID_JSON")
            auth = self.headers.get("Authorization", "")
            token = auth[7:] if auth.startswith("Bearer ") else ""
            result = self.server.app.handle(self.command, self.path, data, token, self.client_address[0])
            self.respond(200, result)
        except ServiceError as exc:
            self.respond(exc.status, {"error": {"code": exc.code}})
        except (TimeoutError, ConnectionError, BrokenPipeError):
            self.close_connection = True
        except Exception:
            self.respond(500, {"error": {"code": "SERVICE_ERROR"}})

    def respond(self, status: int, data: dict):
        body = encoded(data)
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True


def main():
    parser = argparse.ArgumentParser(description="Xiaoju local service; no public deployment or payment processing")
    parser.add_argument("--db", type=Path, default=Path(os.environ.get("LOCALAPPDATA", Path.home())) / "ReplyAssistantService" / "local.sqlite3")
    parser.add_argument("--port", type=int, default=8765)
    sub = parser.add_subparsers(dest="command")
    sub.add_parser("serve")
    grant = sub.add_parser("grant-test-member")
    grant.add_argument("username")
    grant.add_argument("--credits", type=int, default=300)
    grant.add_argument("--days", type=int, default=30)
    args = parser.parse_args()
    config = Config.environment(args.db)
    if args.command == "grant-test-member":
        Store(config).grant(args.username, args.credits, args.days)
        print("Test entitlement granted; this is not a payment receipt.")
        return
    app = Application(config)
    with LocalServer(("127.0.0.1", args.port), app) as server:
        print(f"Xiaoju local service: 127.0.0.1:{server.server_port}; mode={config.mode}; payments disabled", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
