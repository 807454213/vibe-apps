import base64
import concurrent.futures
import http.client
import json
import secrets
import tempfile
import threading
import unittest
from unittest.mock import patch
from pathlib import Path

from service import Application, Config, LocalServer, SAMPLE, ServiceError, generation_input, model_body


class ServiceTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.now = 1900000000
        self.config = Config(Path(self.temp.name) / "test.sqlite3", trial=2, per_minute=20)
        self.calls = 0
        def provider(data):
            self.calls += 1
            return SAMPLE, {"prompt_tokens": 1000, "completion_tokens": 120}
        self.app = Application(self.config, provider, lambda: self.now)
        self.secret = secrets.token_urlsafe(32)
        self.session = self.app.handle("POST", "/v1/sessions/guest", {"installation_secret": self.secret})
        self.token = self.session["token"]
        self.account = self.session["account"]["id"]

    def request(self, request_id="test-request-000001", **values):
        # Deliberately synthetic JPEG framing; used only by the injected mock provider.
        return {"request_id": request_id, "image_base64": base64.b64encode(b"\xff\xd8\xff" + b"0" * 100 + b"\xff\xd9").decode(), **values}

    def generate(self, **kwargs):
        return self.app.handle("POST", "/v1/replies", self.request(**kwargs), self.token)

    def remaining(self):
        return self.app.store.account(self.account)["trial_remaining"]

    def test_password_work_is_bounded_under_concurrent_login_and_recovers(self):
        started = threading.Barrier(5)
        release = threading.Event()
        def slow_hash(*args, **kwargs):
            started.wait(timeout=5)
            self.assertTrue(release.wait(timeout=5))
            return b"0" * 32
        credentials = {"username": "unknown_user", "password": "synthetic-password"}
        with patch("service.hashlib.scrypt", side_effect=slow_hash):
            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
                pending = [pool.submit(self.app.store.login, credentials, "test-ip-" + str(i)) for i in range(4)]
                try:
                    started.wait(timeout=5)
                    with self.assertRaises(ServiceError) as error:
                        self.app.store.login(credentials, "test-ip-extra")
                    self.assertEqual(("BUSY", 503), (error.exception.code, error.exception.status))
                finally:
                    release.set()
                for request in pending:
                    with self.assertRaises(ServiceError) as error:
                        request.result(timeout=5)
                    self.assertEqual("LOGIN_FAILED", error.exception.code)
        with self.assertRaises(ServiceError) as error:
            self.app.store.login(credentials, "test-ip-recovered")
        self.assertEqual("LOGIN_FAILED", error.exception.code)

    def error(self, code, call):
        with self.assertRaises(ServiceError) as caught:
            call()
        self.assertEqual(code, caught.exception.code)

    def register(self):
        return self.app.handle("POST", "/v1/account/register", {"username": "QA_Account", "password": "local-test-password"}, self.token)

    def test_guest_recovery_does_not_reset_trial(self):
        self.generate()
        restored = self.app.handle("POST", "/v1/sessions/guest", {"installation_secret": self.secret})
        self.assertEqual(self.account, restored["account"]["id"])
        self.assertEqual(1, restored["account"]["trial_remaining"])

    def test_database_never_contains_raw_session_or_installation_secret(self):
        with self.app.store.connect() as db:
            values = str([tuple(r) for r in db.execute("SELECT * FROM sessions")]) + str([tuple(r) for r in db.execute("SELECT * FROM installations")])
        self.assertNotIn(self.token, values)
        self.assertNotIn(self.secret, values)

    def test_registration_keeps_balance_and_stores_password_hash(self):
        self.generate()
        account = self.register()["account"]
        self.assertEqual("qa_account", account["username"])
        self.assertEqual(1, account["trial_remaining"])
        with self.app.store.connect() as db:
            row = db.execute("SELECT salt,password_hash FROM accounts WHERE id=?", (self.account,)).fetchone()
        self.assertEqual(32, len(row[0]))
        self.assertNotEqual("local-test-password", row[1])
        self.error("LOGIN_REQUIRED", lambda: self.app.handle("POST", "/v1/sessions/guest", {"installation_secret": self.secret}))

    def test_login_logout_and_recovery(self):
        self.register()
        self.error("LOGIN_FAILED", lambda: self.app.handle("POST", "/v1/sessions/login", {"username": "QA_Account", "password": "wrong-password"}))
        session = self.app.handle("POST", "/v1/sessions/login", {"username": "QA_Account", "password": "local-test-password"})
        self.assertEqual(self.account, session["account"]["id"])
        self.app.handle("POST", "/v1/sessions/logout", {}, session["token"])
        self.error("SESSION_EXPIRED", lambda: self.app.handle("GET", "/v1/account", {}, session["token"]))

    def test_expired_session_is_rejected(self):
        self.now += 31 * 86400
        self.error("SESSION_EXPIRED", lambda: self.app.handle("GET", "/v1/account", {}, self.token))

    def test_invalid_account_and_weak_password_are_rejected(self):
        for username, password in [("x' OR 1=1", "local-test-password"), ("valid_name", "123"), ("好名字", "local-test-password")]:
            self.error("INVALID_ACCOUNT", lambda: self.app.handle("POST", "/v1/account/register", {"username": username, "password": password}, self.token))

    def test_duplicate_username_does_not_replace_existing_account(self):
        self.register()
        other = self.app.handle("POST", "/v1/sessions/guest", {"installation_secret": secrets.token_urlsafe(32)})
        self.error("ACCOUNT_UNAVAILABLE", lambda: self.app.handle("POST", "/v1/account/register", {"username": "QA_Account", "password": "another-password"}, other["token"]))

    def test_trial_exhaustion_never_calls_provider_again(self):
        self.generate()
        self.generate(request_id="test-request-000002")
        self.error("QUOTA_EXHAUSTED", lambda: self.generate(request_id="test-request-000003"))
        self.assertEqual(2, self.calls)
        self.assertEqual(0, self.remaining())

    def test_exact_replay_does_not_reinvoke_or_double_charge(self):
        first = self.generate()
        second = self.generate()
        self.assertEqual(first, second)
        self.assertEqual(1, self.calls)
        self.assertEqual(1, self.remaining())

    def test_changed_payload_with_same_id_is_conflict(self):
        self.generate()
        self.error("IDEMPOTENCY_CONFLICT", lambda: self.generate(refinement="新的方向"))
        self.assertEqual(1, self.calls)

    def test_model_failure_refunds_user_but_consumes_daily_attempt(self):
        def fail(_):
            raise ServiceError("MODEL_UNAVAILABLE", 503)
        self.app.provider = fail
        self.error("MODEL_UNAVAILABLE", self.generate)
        self.assertEqual(2, self.remaining())
        with self.app.store.connect() as db:
            self.assertEqual(1, db.execute("SELECT attempts FROM daily").fetchone()[0])
        self.error("REQUEST_FINISHED", self.generate)

    def test_bad_model_output_refunds(self):
        self.app.provider = lambda data: ({"replies": []}, {})
        self.error("MODEL_FORMAT", self.generate)
        self.assertEqual(2, self.remaining())

    def test_concurrent_same_request_calls_provider_once(self):
        entered, release = threading.Event(), threading.Event()
        def slow(data):
            self.calls += 1
            entered.set()
            release.wait(5)
            return SAMPLE, {}
        self.app.provider = slow
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            future = pool.submit(self.generate)
            self.assertTrue(entered.wait(3))
            self.error("REQUEST_PENDING", self.generate)
            release.set()
            future.result(timeout=3)
        self.assertEqual(1, self.calls)
        self.assertEqual(1, self.remaining())

    def test_concurrent_distinct_requests_cannot_overdraw_last_credit(self):
        self.generate()
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            futures = [pool.submit(self.generate, request_id=f"test-request-{i:06}") for i in (2, 3)]
            results = []
            for future in futures:
                try:
                    results.append(future.result(timeout=3))
                except ServiceError as error:
                    self.assertIn(error.code, ("BUSY", "QUOTA_EXHAUSTED"))
        self.assertEqual(1, len(results))
        self.assertEqual(0, self.remaining())

    def test_member_grant_is_server_owned_and_expires(self):
        self.register()
        self.app.store.grant("qa_account", 3, 30)
        self.assertEqual(3, self.app.store.account(self.account)["member_remaining"])
        self.generate()
        self.assertEqual(2, self.remaining())
        self.assertEqual(2, self.app.store.account(self.account)["member_remaining"])
        self.now += 31 * 86400
        self.assertEqual(0, self.app.store.account(self.account)["member_until"])

    def test_client_cannot_set_member_or_model_credentials(self):
        for field in ("is_member", "credits", "model", "api_key", "messages", "endpoint"):
            self.error("INVALID_INPUT", lambda: self.generate(**{field: "untrusted"}))
        self.assertEqual(2, self.remaining())

    def test_invalid_image_profile_and_direction_never_reserve(self):
        for fields in ({"image_base64": "bad"}, {"profile": {"nickname": "字" * 41}}, {"profile": {"api_key": "bad"}},
                       {"refinement": "字" * 1001}, {"kind": "invented"}, {"refinement": "x\u0000"}):
            with self.assertRaises(ServiceError):
                self.generate(**fields)
        self.assertEqual(0, self.calls)
        self.assertEqual(2, self.remaining())

    def test_five_minute_replay_expiry_never_calls_model_again(self):
        self.generate()
        self.now += 301
        self.error("REQUEST_FINISHED", self.generate)
        self.assertEqual(1, self.calls)

    def test_restart_preserves_credits_and_idempotency(self):
        self.generate()
        self.app = Application(self.config, lambda data: self.fail("must not reinvoke"), lambda: self.now)
        self.assertEqual(1, self.remaining())
        self.error("REQUEST_FINISHED", self.generate)

    def test_crashed_reservation_refunds_once(self):
        data = generation_input(self.request())
        self.app.store.reserve(self.account, data["request_id"], "fingerprint")
        self.now += 121
        self.generate(request_id="test-request-000002")
        self.assertEqual(1, self.remaining())
        self.app.store.finish(self.account, data["request_id"], False)
        self.assertEqual(1, self.remaining())

    def test_failed_daily_budget_does_not_reset_when_user_refunded(self):
        with self.app.store.connect() as db:
            db.execute("INSERT INTO daily VALUES(?,?)", (self.now // 86400, self.config.daily_limit))
        self.error("DAILY_LIMIT", self.generate)
        self.assertEqual(0, self.calls)

    def test_account_delete_removes_sessions_and_personal_account_data(self):
        self.register()
        self.generate()
        self.error("LOGIN_FAILED", lambda: self.app.handle("POST", "/v1/account/delete", {"password": "wrong-password"}, self.token))
        self.app.handle("POST", "/v1/account/delete", {"password": "local-test-password"}, self.token)
        self.error("SESSION_EXPIRED", lambda: self.app.handle("GET", "/v1/account", {}, self.token))
        with self.app.store.connect() as db:
            self.assertEqual(0, db.execute("SELECT count(*) FROM accounts").fetchone()[0])
            self.assertEqual(0, db.execute("SELECT count(*) FROM requests").fetchone()[0])
            self.assertEqual(1, db.execute("SELECT attempts FROM daily").fetchone()[0])

    def test_server_prompt_owns_model_and_keeps_profile_as_user_data(self):
        data = generation_input(self.request(profile={"personality": "慢热"}, refinement="简短", kind="GROUP"))
        body = model_body(self.config, data)
        self.assertEqual(700, body["max_tokens"])
        self.assertNotIn("慢热", body["messages"][0]["content"])
        self.assertIn("慢热", body["messages"][1]["content"][1]["text"])
        self.assertIn("简短", body["messages"][1]["content"][1]["text"])

    def test_public_bind_is_refused(self):
        with self.assertRaises(ValueError):
            LocalServer(("0.0.0.0", 0), self.app)


class HttpTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.app = Application(Config(Path(self.temp.name) / "test.sqlite3"))
        self.server = LocalServer(("127.0.0.1", 0), self.app)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)
        self.temp.cleanup()

    def request(self, method, path, body=None, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=3)
        try:
            connection.request(method, path, body, headers or {})
            response = connection.getresponse()
            return response.status, json.loads(response.read()), dict(response.getheaders())
        finally:
            connection.close()

    def test_health_is_explicit_mock_and_not_a_paid_service(self):
        status, result, headers = self.request("GET", "/health")
        self.assertEqual(200, status)
        self.assertEqual("mock", result["mode"])
        self.assertFalse(result["payments_enabled"])
        self.assertEqual("no-store", headers["Cache-Control"])
        self.assertNotIn("Access-Control-Allow-Origin", headers)

    def test_json_body_limit_and_browser_origin_are_enforced(self):
        cases = [({"Content-Type": "text/plain"}, b"{}", 415),
                 ({"Content-Type": "application/json", "Content-Length": str(5 * 1024 * 1024)}, b"{}", 413),
                 ({"Content-Type": "application/json", "Origin": "https://evil.invalid"}, b"{}", 400),
                 ({"Content-Type": "application/json", "Host": "evil.invalid"}, b"{}", 400),
                 ({"Content-Type": "application/json"}, b"[]", 400)]
        for headers, body, expected in cases:
            self.assertEqual(expected, self.request("POST", "/v1/sessions/guest", body, headers)[0])

    def test_http_auth_boundary_and_no_raw_error_message(self):
        status, result, _ = self.request("GET", "/v1/account")
        self.assertEqual(401, status)
        self.assertEqual({"error": {"code": "SESSION_EXPIRED"}}, result)


if __name__ == "__main__":
    unittest.main()
