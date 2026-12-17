import concurrent.futures
import secrets
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import service
from service import Application, Config, ServiceError


class RecoveryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.app = Application(Config(Path(self.temp.name) / "test.sqlite3"))
        self.installation = secrets.token_urlsafe(32)
        self.session = self.app.handle("POST", "/v1/sessions/guest", {"installation_secret": self.installation})
        self.token = self.session["token"]
        self.registered = self.app.handle("POST", "/v1/account/register", {"username": "recovery_user", "password": " original-password "}, self.token)
        self.code = self.registered["recovery_code"]
        self.account = self.registered["account"]["id"]

    def reset(self, **values):
        return self.app.handle("POST", "/v1/sessions/recover", {"username": "recovery_user", "recovery_code": self.code, "new_password": "new-test-password", **values})

    def error(self, code, action):
        with self.assertRaises(ServiceError) as error:
            action()
        self.assertEqual(code, error.exception.code)

    def test_registration_returns_code_once_without_storing_it_in_database(self):
        self.assertRegex(self.code, r"^[a-f0-9]{64}$")
        self.assertNotIn("recovery_code", self.registered["account"])
        with self.app.store.connect() as db:
            self.assertNotEqual(self.code, db.execute("SELECT secret_hash FROM account_recovery").fetchone()[0])

    def test_reset_preserves_quota_invalidates_old_sessions_password_and_code(self):
        result = self.reset()
        self.assertEqual(self.account, result["account"]["id"])
        self.assertEqual(10, result["account"]["trial_remaining"])
        self.assertNotEqual(self.code, result["recovery_code"])
        self.error("SESSION_EXPIRED", lambda: self.app.store.authenticate(self.token))
        self.error("LOGIN_FAILED", lambda: self.app.store.login({"username": "recovery_user", "password": " original-password "}, "old"))
        self.error("RECOVERY_FAILED", self.reset)
        self.assertEqual(self.account, self.app.store.authenticate(result["token"]))

    def test_wrong_user_and_wrong_code_share_safe_error_and_do_not_revoke_session(self):
        self.error("RECOVERY_FAILED", lambda: self.reset(username="unknown_user"))
        self.error("RECOVERY_FAILED", lambda: self.reset(recovery_code="0" * 64))
        self.assertEqual(self.account, self.app.store.authenticate(self.token))

    def test_rotating_code_requires_password_and_invalidates_previous_code(self):
        self.error("LOGIN_FAILED", lambda: self.app.store.recovery_code(self.account, {"password": "wrong-password"}))
        new = self.app.handle("POST", "/v1/account/recovery-code", {"password": " original-password "}, self.token)["recovery_code"]
        self.error("RECOVERY_FAILED", self.reset)
        self.reset(recovery_code="-".join(new[i:i+8] for i in range(0, len(new), 8)).upper())

    def test_recovery_code_is_consumed_once_under_concurrent_requests(self):
        def recover(_):
            try:
                return self.app.store.reset_password({"username": "recovery_user", "recovery_code": self.code, "new_password": "new-test-password"}, "same-ip")
            except ServiceError as error:
                return error.code
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            results = list(pool.map(recover, range(2)))
        self.assertEqual(1, sum(isinstance(value, dict) for value in results))
        self.assertIn("RECOVERY_FAILED", results)

    def test_login_cannot_issue_session_for_password_reset_during_verification(self):
        original = service.password_hash
        def changed_during_hash(password, salt):
            result = original(password, salt)
            if password == " original-password ":
                self.reset()
            return result
        with patch("service.password_hash", side_effect=changed_during_hash):
            self.error("LOGIN_FAILED", lambda: self.app.store.login({"username": "recovery_user", "password": " original-password "}, "race"))

    def test_password_whitespace_is_preserved_for_login_and_delete(self):
        self.app.store.login({"username": "recovery_user", "password": " original-password "}, "login")
        self.app.store.delete(self.account, {"password": " original-password "})
        with self.app.store.connect() as db:
            self.assertEqual(0, db.execute("SELECT count(*) FROM account_recovery").fetchone()[0])

    def test_deleted_account_can_register_again_without_receiving_more_trial(self):
        self.app.store.delete(self.account, {"password": " original-password "})
        session = self.app.handle("POST", "/v1/sessions/guest", {"installation_secret": self.installation})
        self.assertEqual(0, session["account"]["trial_remaining"])
        result = self.app.handle("POST", "/v1/account/register", {"username": "new_account", "password": "new-password"}, session["token"])
        self.assertEqual(0, result["account"]["trial_remaining"])


if __name__ == "__main__":
    unittest.main()
