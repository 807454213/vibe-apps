import base64
import concurrent.futures
import copy
import secrets
import unittest
from datetime import datetime, timezone

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from service import ServiceError, encoded
from test_payments import PaymentFixture


class RefundFixture(PaymentFixture):
    def setUp(self):
        super().setUp()
        self.refunds = self.billing.refunds
        self.refund_calls = []
        def submit(refund, order):
            self.refund_calls.append(refund["id"])
            return self.receipt(refund["id"])
        self.gateway.refund = submit
        self.gateway.refund_query = lambda refund_id: self.receipt(refund_id)

    def paid(self, request="payment-test-request-0001", transaction_id="420000000000000000000001"):
        order = self.create(request)["order"]
        self.billing.fulfill(self.transaction(order["id"], transaction_id), "paid:" + request)
        return order

    def requested(self, order=None):
        order = order or self.paid()
        return self.refunds.request(order["id"], self.account, {"reason": "quality"})

    def receipt(self, refund_id, status="PROCESSING", notification=False):
        refund = self.refunds.get(refund_id)
        order = self.billing.order(refund["order_id"])
        result = {"out_refund_no": refund_id, "refund_id": "50000000" + refund_id,
                  "transaction_id": order["transaction_id"], "out_trade_no": order["id"],
                  "amount": {"total": 1990, "refund": 1990, "payer_total": 1590, "payer_refund": 1590}}
        if notification:
            result.update(mchid=self.payment_config.mchid, refund_status=status)
        else:
            result["status"] = status
            result["amount"]["currency"] = "CNY"
        if status == "SUCCESS":
            result["success_time"] = datetime.fromtimestamp(self.now, timezone.utc).isoformat()
        return result

    def callback(self, result, event="refund-notification-0001", event_type=None):
        nonce = secrets.token_hex(6)
        cipher = AESGCM(self.payment_config.api_v3_key).encrypt(nonce.encode(), encoded(result), b"refund")
        raw = encoded({"id": event, "event_type": event_type or "REFUND." + result["refund_status"],
                       "resource": {"algorithm": "AEAD_AES_256_GCM", "original_type": "refund", "nonce": nonce,
                                    "associated_data": "refund", "ciphertext": base64.b64encode(cipher).decode()}})
        return self.signed(raw), raw

class RefundTests(RefundFixture, unittest.TestCase):
    def test_request_is_idempotent_and_leaves_rights_until_operator_approval(self):
        order = self.paid()
        first, second = self.requested(order), self.requested(order)
        self.assertEqual(first["id"], second["id"])
        self.assertEqual("REQUESTED", first["state"])
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])
        self.assertEqual([], self.refund_calls)

    def test_client_cannot_set_amount_or_approve_or_access_other_account_order(self):
        order = self.paid()
        for data in ({"reason": "quality", "amount_cents": 1}, {"reason": "quality", "state": "SUCCESS"}, {"reason": "raw private chat"}):
            self.error("INVALID_REFUND", lambda: self.refunds.request(order["id"], self.account, data))
        self.error("ORDER_NOT_FOUND", lambda: self.refunds.request(order["id"], "other", {"reason": "quality"}))

    def test_approved_processing_holds_only_that_orders_entitlement(self):
        refund = self.requested()
        result = self.refunds.approve(refund["id"])
        self.assertEqual("PROCESSING", result["state"])
        state = self.app.store.account(self.account)
        self.assertEqual((0, 10), (state["member_remaining"], state["trial_remaining"]))
        self.assertEqual("REFUNDING", self.billing.order(refund["order_id"])["state"])

    def test_official_refund_callback_without_currency_is_accepted_and_replay_safe(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        receipt = self.receipt(refund["id"], "SUCCESS", notification=True)
        self.assertNotIn("currency", receipt["amount"])
        headers, raw = self.callback(receipt)
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            list(pool.map(lambda _: self.refunds.notification(headers, raw), range(4)))
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])
        self.assertEqual("REFUNDED", self.billing.order(refund["order_id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])
        self.billing.fulfill(self.transaction(refund["order_id"]), "late-paid-callback")
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])

    def test_forged_or_mismatched_refund_never_settles(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        result = self.receipt(refund["id"], "SUCCESS", notification=True)
        headers, raw = self.callback(result)
        self.error("PAYMENT_SIGNATURE", lambda: self.refunds.notification(headers, raw + b" "))
        for field, value, code in [("mchid", "wrong", "PAYMENT_IDENTITY"), ("transaction_id", "wrong", "PAYMENT_IDENTITY"),
                                   ("out_trade_no", "wrong", "PAYMENT_IDENTITY"), ("amount", {"total": 1990, "refund": 1}, "PAYMENT_AMOUNT")]:
            invalid = copy.deepcopy(result); invalid[field] = value
            headers, raw = self.callback(invalid)
            self.error(code, lambda: self.refunds.notification(headers, raw))
        self.assertEqual("PROCESSING", self.refunds.get(refund["id"])["state"])

    def test_query_currency_and_event_type_must_match(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        result = self.receipt(refund["id"], "SUCCESS")
        result["amount"]["currency"] = "USD"
        self.error("PAYMENT_AMOUNT", lambda: self.refunds.settle(result, "wrong-currency"))
        headers, raw = self.callback(self.receipt(refund["id"], "SUCCESS", True), event_type="REFUND.CLOSED")
        self.error("INVALID_REFUND", lambda: self.refunds.notification(headers, raw))

    def test_closed_refund_restores_used_balance_and_expiry_exactly_once(self):
        order = self.paid()
        self.app.store.reserve(self.account, "used-request-0001", "fingerprint")
        self.app.store.finish(self.account, "used-request-0001", True, {})
        refund = self.requested(order)
        self.refunds.approve(refund["id"])
        result = self.receipt(refund["id"], "CLOSED")
        self.refunds.settle(result, "closed-query")
        self.refunds.settle(result, "closed-again")
        state = self.app.store.account(self.account)
        self.assertEqual(299, state["member_remaining"])
        self.assertEqual(self.now + 30 * 86400, state["member_until"])
        self.assertEqual("PAID", self.billing.order(order["id"])["state"])

    def test_unknown_timeout_queries_before_retrying_same_refund_id(self):
        refund = self.requested()
        def timeout(row, order):
            self.refund_calls.append(row["id"])
            raise ServiceError("PAYMENT_PROVIDER", 503)
        self.gateway.refund = timeout
        self.error("PAYMENT_PROVIDER", lambda: self.refunds.approve(refund["id"]))
        self.assertEqual("APPROVED", self.refunds.get(refund["id"])["state"])
        self.gateway.refund_query = lambda _: self.receipt(refund["id"], "SUCCESS")
        self.refunds.approve(refund["id"])
        self.assertEqual([refund["id"]], self.refund_calls)
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])

    def test_confirmed_missing_refund_retries_original_id(self):
        refund = self.requested()
        original = self.gateway.refund
        self.gateway.refund = lambda *_: (_ for _ in ()).throw(ServiceError("PAYMENT_PROVIDER", 503))
        self.error("PAYMENT_PROVIDER", lambda: self.refunds.approve(refund["id"]))
        self.gateway.refund_query = lambda _: (_ for _ in ()).throw(ServiceError("REFUND_NOT_FOUND", 404))
        self.gateway.refund = original
        self.refunds.resume(refund["id"])
        self.assertEqual([refund["id"]], self.refund_calls)

    def test_refund_restart_recovers_same_persistent_id_and_cannot_resubmit_a_settled_refund(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        from payments import Billing
        from service import Store
        restarted = Billing(Store(self.app.config, clock=lambda: self.now), self.gateway, self.billing.product)
        self.gateway.refund_query = lambda _: self.receipt(refund["id"], "SUCCESS")
        restarted.refunds.resume(refund["id"])
        restarted.refunds.approve(refund["id"])
        self.assertEqual([refund["id"]], self.refund_calls)
        self.assertEqual("SUCCESS", restarted.refunds.get(refund["id"])["state"])

    def test_financial_state_survives_consistent_backup_and_restore(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        from pathlib import Path
        from ops import backup, restore
        from payments import Billing
        from service import Config, Store
        root = Path(self.temp.name)
        manifest = backup(self.app.config.db, root / "backups")
        recovered = restore(manifest, root / "restored.sqlite3")
        restored = Billing(Store(Config(recovered), clock=lambda: self.now), self.gateway, self.billing.product)
        self.assertEqual("PROCESSING", restored.refunds.get(refund["id"])["state"])
        self.gateway.refund_query = lambda _: self.receipt(refund["id"], "SUCCESS")
        restored.refunds.resume(refund["id"])
        self.assertEqual("REFUNDED", restored.order(refund["order_id"])["state"])
        self.assertEqual(0, restored.store.account(self.account)["member_remaining"])

    def test_pending_refund_blocks_deletion_and_success_keeps_minimal_financial_record(self):
        refund = self.requested()
        self.error("REFUND_PENDING", lambda: self.app.store.delete(self.account, {"password": "test-only-password"}))
        self.refunds.approve(refund["id"])
        self.refunds.settle(self.receipt(refund["id"], "SUCCESS"), "settled")
        self.app.store.delete(self.account, {"password": "test-only-password"})
        self.assertIsNone(self.billing.order(refund["order_id"])["account"])
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])
        headers, raw = self.callback(self.receipt(refund["id"], "SUCCESS", True))
        self.refunds.notification(headers, raw)

    def test_active_generation_prevents_refund_submission(self):
        order = self.paid()
        self.app.store.reserve(self.account, "pending-generation-0001", "fingerprint")
        refund = self.requested(order)
        self.error("BUSY", lambda: self.refunds.approve(refund["id"]))
        self.assertEqual([], self.refund_calls)
        self.assertEqual(299, self.app.store.account(self.account)["member_remaining"])

    def test_refunding_earlier_order_rebuilds_only_paid_terms_without_resetting_time(self):
        start = self.now
        first = self.paid()
        self.now += 10 * 86400
        self.paid("payment-test-request-0002", "420000000000000000000002")
        self.now += 10 * 86400
        self.paid("payment-test-request-0003", "420000000000000000000003")
        refund = self.requested(first)
        self.refunds.approve(refund["id"])
        state = self.app.store.account(self.account)
        self.assertEqual(600, state["member_remaining"])
        self.assertEqual(start + 70 * 86400, state["member_until"])
        self.refunds.settle(self.receipt(refund["id"], "CLOSED"), "closed")
        self.assertEqual(start + 90 * 86400, self.app.store.account(self.account)["member_until"])

    def test_abnormal_requires_operator_attention_and_cannot_be_overwritten_by_old_processing(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        self.refunds.settle(self.receipt(refund["id"], "ABNORMAL"), "abnormal")
        self.refunds.settle(self.receipt(refund["id"]), "old-processing")
        self.assertEqual("ABNORMAL", self.refunds.get(refund["id"])["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])
        self.refunds.settle(self.receipt(refund["id"], "SUCCESS"), "operator-resolved")
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])

    def test_rejection_leaves_entitlements_and_allows_fresh_request(self):
        order = self.paid()
        refund = self.requested(order)
        self.refunds.reject(refund["id"], "support_required")
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])
        self.assertNotEqual(refund["id"], self.requested(order)["id"])

    def test_customer_can_withdraw_unreviewed_request_and_delete_account(self):
        order = self.paid()
        self.requested(order)
        result = self.billing.handle("POST", "/v1/orders/" + order["id"] + "/refund/cancel", {}, self.account)
        self.assertEqual("withdrawn", result["refund"]["decision"])
        self.app.store.delete(self.account, {"password": "test-only-password"})

    def test_reviewed_refund_cannot_be_withdrawn_and_settlement_cannot_reverse(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        self.error("REFUND_STATE", lambda: self.refunds.cancel(refund["order_id"], self.account))
        self.refunds.settle(self.receipt(refund["id"], "SUCCESS"), "success")
        self.refunds.settle(self.receipt(refund["id"]), "stale-processing")
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])
        self.error("REFUND_STATE", lambda: self.refunds.settle(self.receipt(refund["id"], "CLOSED"), "contradiction"))

    def test_older_paid_schema_is_migrated_with_stable_fulfillment_order(self):
        first = self.paid()
        self.paid("payment-test-request-0002", "420000000000000000000002")
        with self.app.store.connect() as db:
            db.execute("ALTER TABLE payment_orders DROP COLUMN entitlement_seq")
            db.execute("ALTER TABLE payment_orders DROP COLUMN fulfilled_at")
        from payments import Billing
        migrated = Billing(self.app.store, self.gateway, self.billing.product)
        with self.app.store.connect() as db:
            sequence = [row[0] for row in db.execute("SELECT id FROM payment_orders ORDER BY entitlement_seq")]
        self.assertEqual(first["id"], sequence[0])
        self.assertEqual(600, self.app.store.account(self.account)["member_remaining"])
        self.assertEqual(2, len(migrated.list_orders(self.account, {})["orders"]))

    def test_order_history_is_paginated_and_account_scoped(self):
        for i in range(22):
            self.now += 100
            self.paid("history-request-" + str(i).zfill(8), "42000000" + str(i).zfill(16))
        first = self.billing.handle("GET", "/v1/orders", {}, self.account)
        self.assertEqual(20, len(first["orders"]))
        second = self.billing.handle("POST", "/v1/orders/list", {"before": first["next_before"]}, self.account)
        self.assertEqual(2, len(second["orders"]))
        self.assertIsNone(second["next_before"])
        self.assertEqual(22, len({row["id"] for row in first["orders"] + second["orders"]}))
        self.assertEqual([], self.billing.handle("GET", "/v1/orders", {}, "other")["orders"])
        self.error("ORDER_NOT_FOUND", lambda: self.billing.handle("POST", "/v1/orders/list", {"before": first["next_before"]}, "other"))


if __name__ == "__main__":
    unittest.main()
