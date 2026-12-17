"""Synthetic provider receipts only; no real payment/refund network calls."""
import copy
import io
import json
from contextlib import redirect_stdout
from datetime import datetime, timezone
import unittest
from unittest.mock import patch

from billing_ops import main, refund_inbox, review_preview, reconcile, summary
from service import ServiceError
from test_refunds import RefundFixture


class SettlementTests(RefundFixture, unittest.TestCase):
    def external(self, order, number="portal-refund_001", cents=1990, state="SUCCESS", notification=False):
        result = {"out_refund_no": number, "refund_id": "5000000000000000" + number.encode().hex()[:32],
                  "out_trade_no": order["id"], "transaction_id": self.billing.order(order["id"])["transaction_id"] or "420000000000000000000001",
                  "amount": {"total": 1990, "refund": cents, "payer_total": 1990, "payer_refund": cents}}
        if notification:
            result.update(mchid=self.payment_config.mchid, refund_status=state)
        else:
            result["status"] = state; result["amount"]["currency"] = "CNY"
        if state == "SUCCESS":
            result["success_time"] = datetime.fromtimestamp(self.now, timezone.utc).isoformat()
        return result

    def settle_external(self, order, **kwargs):
        result = self.external(order, **kwargs)
        self.refunds.settle(result, result["out_refund_no"] + ":" + result["status"])
        return result

    def test_external_full_refund_is_verified_idempotent_and_never_regranted(self):
        order = self.paid()
        request = self.requested(order)
        receipt = self.external(order, notification=True)
        headers, raw = self.callback(receipt)
        self.refunds.notification(headers, raw)
        self.refunds.notification(headers, raw)
        self.billing.fulfill(self.transaction(order["id"]), "late-paid")
        self.assertEqual("REFUNDED", self.billing.order(order["id"])["state"])
        self.assertEqual("REJECTED", self.refunds.get(request["id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])
        self.assertEqual(1990, self.refunds.ledger.info(order["id"])["refunded_cents"])
        self.assertEqual([], self.refund_calls)

    def test_refund_can_arrive_before_missed_payment_without_creating_entitlement(self):
        order = self.create()["order"]
        self.settle_external(order)
        self.billing.fulfill(self.transaction(order["id"]), "late-paid")
        self.assertEqual("REFUNDED", self.billing.order(order["id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])
        self.assertEqual(self.now, self.billing.order(order["id"])["paid_at"])

    def test_unknown_order_is_persisted_minimally_and_spoofed_identity_is_rejected(self):
        order = self.paid(); receipt = self.external(order, notification=True)
        receipt["out_trade_no"] = "foreign-order-sensitive-value"
        receipt["payer"] = {"openid": "private-payer-value"}
        headers, raw = self.callback(receipt)
        self.refunds.notification(headers, raw); self.refunds.notification(headers, raw)
        inbox = refund_inbox(self.app.config.db)
        self.assertEqual(1, len(inbox["alerts"]))
        text = json.dumps(inbox)
        self.assertNotIn("foreign-order-sensitive-value", text); self.assertNotIn("private-payer-value", text)
        self.assertEqual(1, summary(self.app.config.db)["needs_operator_attention"])
        bad = copy.deepcopy(receipt); bad["mchid"] = "other"
        headers, raw = self.callback(bad, event="another-event")
        self.error("PAYMENT_IDENTITY", lambda: self.refunds.notification(headers, raw))
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_partial_refunds_need_explicit_bounded_review_and_later_full_refund_revokes(self):
        order = self.paid()
        self.app.store.reserve(self.account, "used-request-0001", "fingerprint")
        self.app.store.finish(self.account, "used-request-0001", True, {})
        first = self.settle_external(order, cents=500)
        self.assertEqual(299, self.app.store.account(self.account)["member_remaining"])
        self.assertEqual(500, review_preview(self.app.config.db, order["id"])["refunded_cents"])
        self.error("REFUND_SUPPORT_REQUIRED", lambda: self.requested(order))
        review = lambda **kw: self.refunds.ledger.review(order["id"], confirmed_refunded=500, days=20, **kw)
        self.error("ENTITLEMENT_CHANGED", lambda: review(expected_remaining=300, remaining=200))
        self.error("INVALID_REFUND", lambda: review(expected_remaining=299, remaining=300))
        result = review(expected_remaining=299, remaining=200)
        self.assertFalse(result["refund_review_required"])
        self.assertEqual(200, self.app.store.account(self.account)["member_remaining"])
        self.refunds.settle(first, "duplicate-after-review")
        self.assertFalse(self.refunds.ledger.info(order["id"])["refund_review_required"])
        self.settle_external(order, number="portal-second", cents=200)
        self.assertTrue(self.refunds.ledger.info(order["id"])["refund_review_required"])
        self.settle_external(order, number="portal-final", cents=1290)
        self.assertEqual("REFUNDED", self.billing.order(order["id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])

    def test_partial_review_cannot_race_pending_generation_or_other_provider_refund(self):
        order = self.paid(); self.settle_external(order, cents=500)
        self.app.store.reserve(self.account, "pending-request-0001", "fingerprint")
        action = lambda: self.refunds.ledger.review(order["id"], confirmed_refunded=500, expected_remaining=299, remaining=200, days=20)
        self.error("BUSY", action)
        self.app.store.finish(self.account, "pending-request-0001", True, {})
        self.settle_external(order, number="portal-second", cents=200, state="PROCESSING")
        self.error("REFUND_PENDING", action)
        self.error("REFUND_PENDING", lambda: self.app.store.delete(self.account, {"password": "test-only-password"}))

    def test_full_refund_cannot_be_resurrected_by_failed_or_crashed_generation(self):
        for crashed in (False, True):
            if crashed:
                order = self.paid("payment-test-request-0002", "420000000000000000000002")
            else:
                order = self.paid()
            request_id = "pending-request-000" + str(int(crashed))
            self.app.store.reserve(self.account, request_id, "fingerprint")
            self.settle_external(order, number="portal-full-" + str(crashed))
            if crashed:
                self.now += 121
                self.app.store.reserve(self.account, "after-crash-request-0001", "fingerprint")
            else:
                self.app.store.finish(self.account, request_id, False, {})
            with self.app.store.connect() as db:
                grant = db.execute("SELECT remaining,expires FROM grants WHERE id=?", (self.billing.order(order["id"])["grant_id"],)).fetchone()
            self.assertEqual((0, 0), tuple(grant))

    def test_unapproved_closed_receipt_keeps_balance_and_external_processing_tracks_failed_credit(self):
        order = self.paid(); refund = self.requested(order)
        self.refunds.settle(self.receipt(refund["id"], "CLOSED"), "external-close")
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])
        refund = self.requested(order)
        self.app.store.reserve(self.account, "pending-request-0001", "fingerprint")
        self.refunds.settle(self.receipt(refund["id"]), "external-processing")
        self.app.store.finish(self.account, "pending-request-0001", False, {})
        self.refunds.settle(self.receipt(refund["id"], "CLOSED"), "external-closed")
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_closed_app_refund_never_restores_after_an_external_full_refund(self):
        order = self.paid(); refund = self.requested(order); self.refunds.approve(refund["id"])
        self.settle_external(order)
        self.refunds.settle(self.receipt(refund["id"], "CLOSED"), "late-own-closed")
        self.assertEqual("REFUNDED", self.billing.order(order["id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])

    def test_partial_review_uses_current_held_balance_instead_of_an_older_closed_refund(self):
        order = self.paid(); first = self.requested(order); self.refunds.approve(first["id"])
        self.refunds.settle(self.receipt(first["id"], "CLOSED"), "first-closed")
        self.app.store.reserve(self.account, "used-request-0001", "fingerprint")
        self.app.store.finish(self.account, "used-request-0001", True, {})
        current = self.requested(order); self.refunds.approve(current["id"])
        self.settle_external(order, cents=500)
        self.refunds.settle(self.receipt(current["id"], "CLOSED"), "current-closed")
        review = lambda remaining: self.refunds.ledger.review(order["id"], confirmed_refunded=500, expected_remaining=0, remaining=remaining, days=20)
        self.error("INVALID_REFUND", lambda: review(300))
        self.assertEqual(299, review(299)["order_remaining"])

    def test_partial_refund_arriving_during_approval_prevents_a_second_full_refund(self):
        order = self.paid(); refund = self.requested(order)
        def query(_):
            self.settle_external(order, cents=500)
            return self.transaction(order["id"])
        self.gateway.query = query
        self.error("REFUND_SUPPORT_REQUIRED", lambda: self.refunds.approve(refund["id"]))
        self.assertEqual([], self.refund_calls)

    def test_import_binds_both_ids_and_periodic_reconcile_queries_existing_external_refunds_only(self):
        order = self.paid(); pending = self.settle_external(order, state="PROCESSING")
        self.gateway.refund_query = lambda _: self.external(order)
        result = reconcile(self.billing)
        self.assertEqual(1, result["external_refunds_checked"])
        self.assertEqual(0, result["needs_operator_attention"])
        self.assertEqual([], self.refund_calls)
        bad = copy.deepcopy(pending); bad["out_refund_no"] = "other-refund"
        self.gateway.refund_query = lambda _: bad
        self.error("PAYMENT_IDENTITY", lambda: self.refunds.ledger.import_refund(pending["out_refund_no"], order["id"]))

    def test_provider_replay_mismatched_amount_and_excess_cumulative_amount_roll_back(self):
        order = self.paid(); original = self.settle_external(order, cents=500)
        bad = copy.deepcopy(original); bad["out_refund_no"] = "other-refund"
        self.error("PAYMENT_REPLAY", lambda: self.refunds.settle(bad, "another-event"))
        self.error("PAYMENT_AMOUNT", lambda: self.settle_external(order, number="over-refund", cents=1500))
        self.assertEqual(500, self.refunds.ledger.info(order["id"])["refunded_cents"])
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_cli_review_requires_order_confirmation_and_customer_agreement_before_loading_keys(self):
        order = self.paid(); self.settle_external(order, cents=500)
        base = ["billing_ops", "--database", str(self.app.config.db), "refund-review", order["id"],
                "--confirm-order", order["id"], "--confirmed-refunded", "500", "--expected-remaining", "300", "--remaining", "200", "--days", "20"]
        for extra, code in [([], "EXECUTION_NOT_CONFIRMED"), (["--execute"], "CUSTOMER_AGREEMENT_REQUIRED")]:
            with patch("sys.argv", base + extra), patch("billing_ops.load_billing") as load, redirect_stdout(io.StringIO()) as out:
                with self.assertRaises(SystemExit): main()
                self.assertIn(code, out.getvalue()); load.assert_not_called()


if __name__ == "__main__":
    unittest.main()
