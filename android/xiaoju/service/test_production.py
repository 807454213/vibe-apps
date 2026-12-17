import base64
import io
import json
import os
import secrets
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path
from unittest.mock import patch

import httpx
from PIL import Image

from production import ProductionApp, PublicSettings, create_app
from service import Application, Config, SAMPLE, ServiceError, generation_input


class ProductionTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.core = Application(Config(Path(self.temp.name) / "test.sqlite3", strict_images=True))
        self.settings = PublicSettings("https://api.example.com", b"p" * 32, b"i" * 32, ("127.0.0.1/32",))
        self.app = ProductionApp(self.core, self.settings)
        self.client = httpx.AsyncClient(transport=httpx.ASGITransport(app=self.app, client=("127.0.0.1", 12345)), base_url="https://api.example.com")
        self.headers = {"X-Xiaoju-Proxy-Key": "p" * 32, "X-Forwarded-Proto": "https", "X-Xiaoju-Client-IP": "203.0.113.12"}

    async def asyncTearDown(self):
        await self.client.aclose()
        self.temp.cleanup()

    async def guest(self):
        response = await self.client.post("/v1/sessions/guest", headers=self.headers, json={"installation_secret": secrets.token_urlsafe(32)})
        self.assertEqual(200, response.status_code)
        return response.json()

    async def test_untrusted_direct_request_and_spoofed_proxy_are_rejected(self):
        for headers in ({}, {**self.headers, "X-Xiaoju-Proxy-Key": "forged"}, {**self.headers, "X-Forwarded-Proto": "http"}):
            response = await self.client.post("/v1/sessions/guest", headers=headers, json={})
            self.assertIn(response.status_code, (400, 403))

    async def test_valid_proxy_identity_is_hashed_for_rate_storage(self):
        await self.guest()
        with self.core.store.connect() as db:
            value = str([tuple(r) for r in db.execute("SELECT * FROM rate_limits")])
        self.assertNotIn("203.0.113.12", value)
        self.assertNotIn("p" * 32, value)

    async def test_browser_origins_queries_and_bad_host_are_rejected(self):
        for url, headers in [("/v1/account?token=secret", self.headers), ("/v1/account", {**self.headers, "Origin": "https://elsewhere.example"}),
                             ("/v1/account", {**self.headers, "Host": "evil.example"})]:
            response = await self.client.get(url, headers=headers)
            self.assertEqual(400, response.status_code)

    async def test_chunked_input_is_bounded_even_without_content_length(self):
        async def chunks():
            for _ in range(5):
                yield b"x" * 1024 * 1024
        response = await self.client.post("/v1/sessions/guest", headers={**self.headers, "Content-Type": "application/json"}, content=chunks())
        self.assertEqual(413, response.status_code)

    async def test_duplicate_security_headers_are_rejected(self):
        headers = list(self.headers.items()) + [("Host", "api.example.com"), ("Host", "evil.example")]
        response = await self.client.get("/v1/account", headers=headers)
        self.assertEqual(400, response.status_code)

    async def test_health_checks_database_and_no_upstream_call(self):
        self.core.provider = lambda data: self.fail("health must not invoke model")
        response = await self.client.get("/health")
        self.assertEqual("ok", response.json()["status"])

    async def test_public_gateway_health_checks_schema_and_reports_production_version(self):
        settings = replace(self.settings, trusted_proxies=("172.30.0.2/32",))
        app = ProductionApp(self.core, settings)
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app, client=("172.30.0.2", 12345)), base_url="https://api.example.com") as client:
            response = await client.get("/health", headers=self.headers)
            self.assertEqual(200, response.status_code)
            self.assertEqual("1.8.0-rc5", response.json()["version"])
            self.assertFalse(response.json()["payments_enabled"])
            with self.core.store.connect() as db:
                db.execute("DROP TABLE accounts")
            response = await client.get("/health", headers=self.headers)
            self.assertEqual(500, response.status_code)
            self.assertNotIn("accounts", response.text)

    async def test_payments_remain_unavailable_without_merchant_configuration(self):
        response = await self.client.get("/v1/products", headers=self.headers)
        self.assertEqual({"payments_enabled": False, "products": []}, response.json())
        response = await self.client.post("/v1/orders", headers=self.headers, json={"is_paid": True})
        self.assertEqual(503, response.status_code)

    async def test_invalid_json_does_not_echo_body(self):
        response = await self.client.post("/v1/sessions/guest", headers={**self.headers, "Content-Type": "application/json"}, content=b"secret-bad-json")
        self.assertEqual(400, response.status_code)
        self.assertNotIn("secret-bad-json", response.text)

    async def test_full_jpeg_generation_uses_real_http_boundary_and_reflects_quota(self):
        session = await self.guest()
        image = io.BytesIO()
        with Image.new("RGB", (200, 300), "white") as bitmap:
            bitmap.save(image, format="JPEG")
        request = {"request_id": "production-test-0001", "image_base64": base64.b64encode(image.getvalue()).decode()}
        headers = {**self.headers, "Authorization": "Bearer " + session["token"]}
        result = await self.client.post("/v1/replies", headers=headers, json=request)
        self.assertEqual(200, result.status_code)
        self.assertEqual(3, len(result.json()["replies"]))
        self.assertEqual(9, result.json()["account"]["trial_remaining"])


class ProductionValidationTests(unittest.TestCase):
    def test_production_factory_refuses_default_demo_or_missing_operator_approval(self):
        with patch.dict(os.environ, {}, clear=True):
            with self.assertRaises(ValueError):
                create_app()
        with patch.dict(os.environ, {"REPLY_PUBLIC_LAUNCH_APPROVED": "1"}, clear=True):
            with self.assertRaises(ValueError):
                create_app()

    def test_proxy_all_addresses_or_embedded_credentials_are_not_allowed(self):
        for url, cidrs in [("https://user:secret@example.com", ("127.0.0.1/32",)), ("http://example.com", ("127.0.0.1/32",)),
                           ("https://example.com", ("0.0.0.0/0",))]:
            with self.assertRaises(ValueError):
                PublicSettings(url, b"p" * 32, b"i" * 32, cidrs)

    def test_framed_garbage_and_oversize_dimensions_are_rejected_before_reserve(self):
        request = {"request_id": "production-test-0001", "image_base64": base64.b64encode(b"\xff\xd8\xff" + b"x" * 100 + b"\xff\xd9").decode()}
        with self.assertRaises(ServiceError):
            generation_input(request, strict_image=True)
        image = io.BytesIO()
        with Image.new("RGB", (5000, 100), "white") as bitmap:
            bitmap.save(image, format="JPEG")
        request["image_base64"] = base64.b64encode(image.getvalue()).decode()
        with self.assertRaises(ServiceError):
            generation_input(request, strict_image=True)

    def test_decoded_jpeg_has_metadata_removed(self):
        image = io.BytesIO()
        with Image.new("RGB", (200, 200), "white") as bitmap:
            exif = Image.Exif(); exif[270] = "private metadata marker"
            bitmap.save(image, format="JPEG", exif=exif)
        result = generation_input({"request_id": "production-test-0001", "image_base64": base64.b64encode(image.getvalue()).decode()}, strict_image=True)
        self.assertNotIn(b"private metadata marker", base64.b64decode(result["image_base64"]))

    def test_deleted_installation_cannot_claim_another_free_trial(self):
        with tempfile.TemporaryDirectory() as temp:
            app = Application(Config(Path(temp) / "test.sqlite3"))
            secret = secrets.token_urlsafe(32)
            session = app.store.guest(secret, "test-ip")
            app.store.delete(session["account"]["id"], {})
            replacement = app.store.guest(secret, "test-ip")
            self.assertEqual(0, replacement["account"]["trial_remaining"])
            self.assertNotEqual(session["account"]["id"], replacement["account"]["id"])

    def test_new_guest_daily_limit_survives_account_deletion(self):
        with tempfile.TemporaryDirectory() as temp:
            app = Application(Config(Path(temp) / "test.sqlite3", new_guests_daily=1))
            session = app.store.guest(secrets.token_urlsafe(32), "test-ip")
            app.store.delete(session["account"]["id"], {})
            with self.assertRaises(ServiceError) as caught:
                app.store.guest(secrets.token_urlsafe(32), "other-ip")
            self.assertEqual("DAILY_LIMIT", caught.exception.code)


if __name__ == "__main__":
    unittest.main()
