"""Production ASGI boundary; the old stdlib runner remains loopback-only."""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import ipaddress
import json
import os
import re
from dataclasses import dataclass, field, replace
from pathlib import Path
from urllib.parse import urlsplit

PRODUCTION_VERSION = "1.8.0-rc5"

try:
    from .service import Application, Config, MAX_BODY, ServiceError, encoded
except ImportError:
    from service import Application, Config, MAX_BODY, ServiceError, encoded


def secret_file(name: str, *, minimum: int = 32) -> bytes:
    path = os.environ.get(name, "")
    if not path:
        raise ValueError(f"Missing {name}; use a file outside the source tree")
    value = Path(path).read_bytes().strip()
    if len(value) < minimum or len(value) > 8192:
        raise ValueError(f"Invalid {name}; value not logged")
    return value


@dataclass(frozen=True)
class PublicSettings:
    base_url: str
    proxy_secret: bytes = field(repr=False)
    ip_secret: bytes = field(repr=False)
    trusted_proxies: tuple[str, ...] = ("172.30.0.2/32",)

    def __post_init__(self):
        parsed = urlsplit(self.base_url)
        if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path not in ("", "/") or parsed.port not in (None, 443):
            raise ValueError("REPLY_PUBLIC_URL must be an HTTPS origin")
        if not re.fullmatch(r"[A-Za-z0-9.-]+", parsed.hostname) or parsed.hostname.endswith(".invalid"):
            raise ValueError("Invalid public hostname")
        if len(self.proxy_secret) < 32 or len(self.ip_secret) < 32:
            raise ValueError("Production secrets must be at least 32 bytes")
        for network in self.trusted_proxies:
            if ipaddress.ip_network(network).prefixlen == 0:
                raise ValueError("Do not trust every address as a proxy")

    @property
    def host(self):
        return urlsplit(self.base_url).hostname.lower()

    @classmethod
    def environment(cls):
        return cls(os.environ.get("REPLY_PUBLIC_URL", ""), secret_file("REPLY_PROXY_SECRET_FILE"),
                   secret_file("REPLY_IP_SECRET_FILE"), tuple(os.environ.get("REPLY_TRUSTED_PROXY_CIDRS", "172.30.0.2/32").split(",")))


class ProductionApp:
    def __init__(self, application: Application, settings: PublicSettings, billing=None):
        self.application, self.settings, self.billing = application, settings, billing
        self.slots = asyncio.Semaphore(32)
        self.metrics = {"requests": 0, "rejected": 0, "errors": 0}

    def identity(self, scope: dict, headers: dict[str, str]) -> str:
        peer = ipaddress.ip_address(scope.get("client", ("0.0.0.0", 0))[0])
        if not any(peer in ipaddress.ip_network(cidr) for cidr in self.settings.trusted_proxies):
            raise ServiceError("UNTRUSTED_PROXY", 403)
        provided = headers.get("x-xiaoju-proxy-key", "").encode()
        if not hmac.compare_digest(provided, self.settings.proxy_secret):
            raise ServiceError("UNTRUSTED_PROXY", 403)
        if headers.get("x-forwarded-proto") != "https":
            raise ServiceError("HTTPS_REQUIRED", 400)
        if headers.get("host", "").lower() not in (self.settings.host, self.settings.host + ":443"):
            raise ServiceError("INVALID_HOST", 400)
        try:
            client_ip = str(ipaddress.ip_address(headers.get("x-xiaoju-client-ip", "")))
        except ValueError as exc:
            raise ServiceError("INVALID_CLIENT", 400) from exc
        # Persistent rate buckets get a keyed digest, never the raw forwarded IP.
        return hmac.new(self.settings.ip_secret, client_ip.encode(), hashlib.sha256).hexdigest()

    async def __call__(self, scope, receive, send):
        if scope["type"] == "lifespan":
            while True:
                message = await receive()
                if message["type"] == "lifespan.startup":
                    await send({"type": "lifespan.startup.complete"})
                elif message["type"] == "lifespan.shutdown":
                    await send({"type": "lifespan.shutdown.complete"})
                    return
        if scope["type"] != "http":
            return
        try:
            if self.slots.locked():
                raise ServiceError("BUSY", 503)
            async with self.slots:
                await self.dispatch(scope, receive, send)
        except ServiceError as exc:
            self.metrics["rejected"] += 1
            await self.respond(send, exc.status, {"error": {"code": exc.code}})
        except (TimeoutError, asyncio.TimeoutError):
            await self.respond(send, 408, {"error": {"code": "REQUEST_TIMEOUT"}})
        except Exception:
            self.metrics["errors"] += 1
            await self.respond(send, 500, {"error": {"code": "SERVICE_ERROR"}})

    async def dispatch(self, scope, receive, send):
        method, path = scope["method"], scope["path"]
        self.metrics["requests"] += 1
        raw_headers = scope.get("headers", [])
        headers = {}
        for raw_key, raw_value in raw_headers:
            key = raw_key.decode("latin1").lower()
            if key in headers and key in ("host", "content-length", "authorization", "x-xiaoju-proxy-key", "x-xiaoju-client-ip", "x-forwarded-proto"):
                raise ServiceError("INVALID_REQUEST", 400)
            headers[key] = raw_value.decode("latin1")
        # Container readiness is reachable only from loopback without the proxy credential.
        peer = ipaddress.ip_address(scope.get("client", ("0.0.0.0", 0))[0])
        if method == "GET" and path == "/health" and peer.is_loopback:
            await asyncio.to_thread(self.database_ready)
            await self.respond(send, 200, {"status": "ok", "version": PRODUCTION_VERSION, "mode": self.application.config.mode})
            return
        identity = self.identity(scope, headers)
        if scope.get("query_string") or headers.get("origin"):
            raise ServiceError("INVALID_REQUEST", 400)
        if method == "GET" and path == "/health":
            await asyncio.to_thread(self.database_ready)
            await self.respond(send, 200, {"status": "ok", "version": PRODUCTION_VERSION, "mode": self.application.config.mode,
                                           "payments_enabled": self.billing is not None})
            return
        if method not in ("GET", "POST"):
            raise ServiceError("METHOD_NOT_ALLOWED", 405)
        raw = b""
        if method == "POST":
            if headers.get("content-type", "").split(";", 1)[0].strip().lower() != "application/json":
                raise ServiceError("JSON_REQUIRED", 415)
            maximum = 64 * 1024 if path in ("/v1/payments/wechat/notify", "/v1/payments/wechat/refund-notify") else MAX_BODY
            declared = headers.get("content-length")
            if declared is not None and (not declared.isascii() or not declared.isdigit()):
                raise ServiceError("INVALID_REQUEST", 400)
            if declared is not None and int(declared) > maximum:
                raise ServiceError("BODY_TOO_LARGE", 413)
            chunks, count = [], 0
            async with asyncio.timeout(10):
                while True:
                    message = await receive()
                    if message["type"] == "http.disconnect":
                        return
                    count += len(message.get("body", b""))
                    if count > maximum:
                        raise ServiceError("BODY_TOO_LARGE", 413)
                    chunks.append(message.get("body", b""))
                    if not message.get("more_body", False):
                        break
            raw = b"".join(chunks)
            if declared is not None and int(declared) != len(raw):
                raise ServiceError("INVALID_REQUEST", 400)
        if path in ("/v1/payments/wechat/notify", "/v1/payments/wechat/refund-notify") and method == "POST":
            if self.billing is None:
                raise ServiceError("PAYMENTS_DISABLED", 503)
            callback = self.billing.refunds.notification if path.endswith("/refund-notify") else self.billing.notification
            await asyncio.to_thread(callback, headers, raw)
            await self.respond(send, 204, None)
            return
        data = {}
        if method == "POST":
            try:
                data = json.loads(raw)
            except (ValueError, RecursionError) as exc:
                raise ServiceError("INVALID_JSON", 400) from exc
            if not isinstance(data, dict):
                raise ServiceError("INVALID_JSON", 400)
        token = headers.get("authorization", "")
        token = token[7:] if token.startswith("Bearer ") else ""
        if path == "/v1/products" and method == "GET":
            sales_open = self.billing is not None and self.billing.sales_open
            result = {"payments_enabled": sales_open, "products": [self.billing.product.public()] if sales_open else []}
            if self.billing is not None and self.billing.terms is not None:
                result["terms"] = self.billing.terms.public()
        elif path == "/v1/orders" or path.startswith("/v1/orders/"):
            if self.billing is None:
                raise ServiceError("PAYMENTS_DISABLED", 503)
            account = await asyncio.to_thread(self.application.store.authenticate, token)
            result = await asyncio.to_thread(self.billing.handle, method, path, data, account)
        else:
            result = await asyncio.to_thread(self.application.handle, method, path, data, token, identity)
            if isinstance(result.get("account"), dict):
                result["account"]["payments_enabled"] = self.billing is not None
        await self.respond(send, 200, result)

    def database_ready(self):
        with self.application.store.transaction() as db:
            db.execute("SELECT id FROM accounts LIMIT 1").fetchone()

    @staticmethod
    async def respond(send, status, value):
        body = b"" if value is None else encoded(value)
        await send({"type": "http.response.start", "status": status, "headers": [
            (b"content-type", b"application/json; charset=utf-8"), (b"content-length", str(len(body)).encode()),
            (b"cache-control", b"no-store"), (b"x-content-type-options", b"nosniff")]})
        await send({"type": "http.response.body", "body": body})


def create_app():
    # A public deployment must never silently serve the demo responses.
    if os.environ.get("REPLY_PUBLIC_LAUNCH_APPROVED") != "1":
        raise ValueError("Public deployment requires explicit operator launch approval and completed external requirements")
    db = Path(os.environ.get("REPLY_DB_PATH", "/var/lib/xiaoju/service.sqlite3"))
    config = Config.environment(db)
    if config.mode != "ark":
        raise ValueError("Production cannot use mock responses")
    config = replace(config, strict_images=True, new_guests_daily=200)
    settings = PublicSettings.environment()
    application = Application(config)
    billing = None
    if os.environ.get("REPLY_PAYMENTS_ENABLED") == "1":
        try:
            from .payments import Billing, Product, PurchaseTerms, WechatConfig, WechatGateway
        except ImportError:
            from payments import Billing, Product, PurchaseTerms, WechatConfig, WechatGateway
        payment_config = WechatConfig.environment(settings.base_url)
        billing = Billing(application.store, WechatGateway(payment_config), Product.environment(), PurchaseTerms.environment())
        billing.sales_open = os.environ.get("REPLY_SALES_OPEN") == "1"
    return ProductionApp(application, settings, billing)
