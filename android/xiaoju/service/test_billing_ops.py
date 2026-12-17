import io
import json
import os
from contextlib import redirect_stdout
from pathlib import Path
import unittest
from unittest.mock import patch

from billing_ops import main, preview, reconcile, summary
from service import ServiceError
from test_refunds import RefundFixture


class BillingOpsTests(RefundFixture, unittest.TestCase):
    def test_missed_payment_callback_is_recovered_without_granting_twice(self):
        order = self.create()["order"]
        result = reconcile(self.billing)
        self.assertEqual(1, result["orders_checked"])
        self.assertEqual([], result["failures"])
        self.assertEqual("PAID", self.billing.order(order["id"])["state"])
        reconcile(self.billing)
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_expired_unpaid_order_is_closed_by_verified_provider_operation(self):
        order = self.create()["order"]
        self.now += 1000
        transaction = self.transaction(order["id"]); transaction["trade_state"] = "NOTPAY"
        self.gateway.query = lambda _: transaction
        closed = []
        self.gateway.close = lambda order_id: closed.append(order_id)
        result = reconcile(self.billing)
        self.assertEqual([], result["failures"])
        self.assertEqual([order["id"]], closed)
        self.assertEqual("CLOSED", self.billing.order(order["id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])

    def test_provider_timeout_keeps_order_pending_and_reports_safe_error(self):
        order = self.create()["order"]
        self.gateway.query = lambda _: (_ for _ in ()).throw(ServiceError("PAYMENT_PROVIDER", 503))
        result = reconcile(self.billing)
        self.assertEqual("PAYMENT_PROVIDER", result["failures"][0]["code"])
        self.assertEqual("PENDING", self.billing.order(order["id"])["state"])

    def test_failing_old_order_cannot_starve_later_missed_callback(self):
        first = self.create()["order"]
        import secrets
        session = self.app.store.guest(secrets.token_urlsafe(32), "another-ip")
        other = session["account"]["id"]
        self.app.store.register(other, {"username": "second_user", "password": "second-password"})
        self.now += 1
        second = self.billing.create(other, {"product": "monthly", "request_id": "another-request-0001"})["order"]
        def query(order_id):
            if order_id == first["id"]:
                raise ServiceError("PAYMENT_PROVIDER", 503)
            return self.transaction(order_id, "420000000000000000000002")
        self.gateway.query = query
        reconcile(self.billing, limit=1)
        reconcile(self.billing, limit=1)
        self.assertEqual("PAID", self.billing.order(second["id"])["state"])

    def test_repeated_errors_are_backed_off_and_attention_clears_after_payment_recovery(self):
        order = self.create()["order"]
        self.gateway.query = lambda _: (_ for _ in ()).throw(ServiceError("PAYMENT_PROVIDER", 503))
        for _ in range(3):
            reconcile(self.billing)
            self.now += 2000
        self.assertEqual(1, summary(self.app.config.db)["unresolved_check_errors"])
        self.gateway.query = lambda _: self.transaction(order["id"])
        reconcile(self.billing)
        self.assertEqual(0, summary(self.app.config.db)["unresolved_check_errors"])
        self.assertEqual("PAID", self.billing.order(order["id"])["state"])

    def test_payment_racing_with_close_is_never_marked_closed(self):
        order = self.create()["order"]
        self.now += 1000
        transaction = self.transaction(order["id"]); transaction["trade_state"] = "NOTPAY"
        self.gateway.query = lambda _: transaction
        def paid_while_closing(order_id):
            self.billing.fulfill(self.transaction(order_id), "paid-race")
            raise ServiceError("PAYMENT_PROVIDER", 503)
        self.gateway.close = paid_while_closing
        self.assertEqual(1, len(reconcile(self.billing)["failures"]))
        self.assertEqual("PAID", self.billing.order(order["id"])["state"])
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_missed_refund_callback_is_recovered_but_pending_request_is_never_auto_approved(self):
        refund = self.requested()
        self.assertEqual(0, reconcile(self.billing)["refunds_checked"])
        self.assertEqual([], self.refund_calls)
        self.refunds.approve(refund["id"])
        self.gateway.refund_query = lambda _: self.receipt(refund["id"], "SUCCESS")
        result = reconcile(self.billing)
        self.assertEqual(1, result["refunds_checked"])
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])
        self.assertEqual(1, len(self.refund_calls))

    def test_status_and_preview_do_not_expose_credentials_or_query_a_provider(self):
        refund = self.requested()
        status = summary(self.app.config.db)
        self.assertEqual(1, status["needs_operator_attention"])
        result = preview(self.app.config.db, refund["id"])
        self.assertEqual(1990, result["amount_cents"])
        self.assertEqual(300, result["remaining_credits"])
        output = json.dumps(result) + json.dumps(status)
        for secret in ("test_member", "test-only-password", self.token, "private-payer-not-stored"):
            self.assertNotIn(secret, output)

    def test_status_never_creates_a_missing_database(self):
        path = Path(self.temp.name) / "missing.sqlite3"
        with self.assertRaises(ValueError):
            summary(path)
        self.assertFalse(path.exists())

    def test_cli_missing_execution_or_wrong_order_confirmation_never_loads_gateway(self):
        refund = self.requested()
        for extra, code in [([], "EXECUTION_NOT_CONFIRMED"), (["--execute"], "ORDER_CONFIRMATION_MISMATCH")]:
            arguments = ["billing_ops", "--database", str(self.app.config.db), "refund-approve", refund["id"], "--confirm-order", "wrong-order", *extra]
            with patch("sys.argv", arguments), patch("billing_ops.load_billing") as load, redirect_stdout(io.StringIO()) as output:
                with self.assertRaises(SystemExit):
                    main()
                self.assertIn(code, output.getvalue())
                load.assert_not_called()

    def test_payment_switch_off_prevents_operator_network_calls(self):
        from billing_ops import load_billing
        with patch.dict(os.environ, {}, clear=True):
            self.error("PAYMENTS_DISABLED", lambda: load_billing(self.app.config.db))


if __name__ == "__main__":
    unittest.main()
