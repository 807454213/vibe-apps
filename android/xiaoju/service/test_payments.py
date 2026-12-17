import base64
import concurrent.futures
import copy
import json
import secrets
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from payments import Billing, Product, WechatConfig, WechatGateway
from service import Application, Config, ServiceError, encoded


class PaymentFixture:
    @classmethod
    def setUpClass(cls):
        cls.merchant = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.platform = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.payment_config = WechatConfig("wx" + "a" * 16, "190000001", "A" * 32, "PUB_KEY_ID_TEST_PINNED_001",
            cls.merchant.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()),
            cls.platform.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo),
            b"k" * 32, "https://api.example.com/v1/payments/wechat/notify")

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.now = 1900000000
        self.app = Application(Config(Path(self.temp.name) / "test.sqlite3"), clock=lambda: self.now)
        session = self.app.store.guest(secrets.token_urlsafe(32), "test-ip")
        self.token = session["token"]
        self.account = session["account"]["id"]
        self.app.store.register(self.account, {"username": "test_member", "password": "test-only-password"})
        self.gateway = WechatGateway(self.payment_config, clock=lambda: self.now)
        self.prepays = []
        def prepay(order):
            self.prepays.append(order["id"])
            return "prepay_test_" + order["id"]
        self.gateway.prepay = prepay
        self.gateway.query = lambda order_id: self.transaction(order_id)
        self.gateway.close = lambda order_id: {}
        # This amount exists only in tests, not as a published product price.
        self.billing = Billing(self.app.store, self.gateway, Product(1990))

    def error(self, code, action):
        with self.assertRaises(ServiceError) as caught:
            action()
        self.assertEqual(code, caught.exception.code)

    def create(self, request="payment-test-request-0001"):
        return self.billing.create(self.account, {"product": "monthly", "request_id": request})

    def transaction(self, order_id, transaction_id="420000000000000000000001"):
        return {"appid": self.payment_config.appid, "mchid": self.payment_config.mchid, "trade_type": "APP", "trade_state": "SUCCESS",
                "out_trade_no": order_id, "transaction_id": transaction_id, "success_time": datetime.fromtimestamp(self.now, timezone.utc).isoformat(),
                "amount": {"total": 1990, "payer_total": 1590, "currency": "CNY"}, "payer": {"openid": "private-payer-not-stored"}}

    def signed(self, raw: bytes, timestamp=None, key_id=None):
        timestamp, nonce = str(self.now if timestamp is None else timestamp), secrets.token_hex(16)
        signature = self.platform.sign(timestamp.encode() + b"\n" + nonce.encode() + b"\n" + raw + b"\n", padding.PKCS1v15(), hashes.SHA256())
        return {"wechatpay-timestamp": timestamp, "wechatpay-nonce": nonce,
                "wechatpay-serial": key_id or self.payment_config.platform_key_id,
                "wechatpay-signature": base64.b64encode(signature).decode()}

    def notification(self, transaction, event="notification-test-0001"):
        nonce = secrets.token_hex(6)
        cipher = AESGCM(self.payment_config.api_v3_key).encrypt(nonce.encode(), encoded(transaction), b"transaction")
        raw = encoded({"id": event, "event_type": "TRANSACTION.SUCCESS", "resource": {"algorithm": "AEAD_AES_256_GCM", "original_type": "transaction",
                      "nonce": nonce, "associated_data": "transaction", "ciphertext": base64.b64encode(cipher).decode()}})
        return self.signed(raw), raw

class PaymentTests(PaymentFixture, unittest.TestCase):
    def test_duplicate_order_request_reuses_prepay_and_does_not_grant(self):
        first, second = self.create(), self.create()
        self.assertEqual(first["order"]["id"], second["order"]["id"])
        self.assertEqual(1, len(self.prepays))
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])
        self.assertEqual("PENDING", first["order"]["state"])

    def test_client_cannot_choose_price_credits_or_claim_payment(self):
        for field in ("amount_cents", "credits", "is_paid", "state", "account"):
            self.error("INVALID_ORDER", lambda: self.billing.create(self.account, {"product": "monthly", "request_id": "payment-test-request-0001", field: 1}))
        self.assertEqual(0, len(self.prepays))

    def test_guest_must_register_before_purchase(self):
        guest = self.app.store.guest(secrets.token_urlsafe(32), "test-ip")
        self.error("REGISTER_BEFORE_PURCHASE", lambda: self.billing.create(guest["account"]["id"], {"product": "monthly", "request_id": "payment-test-request-0001"}))

    def test_app_pay_parameters_are_signed_by_merchant_key(self):
        result = self.create()["wechat_app"]
        message = (result["appid"] + "\n" + result["timestamp"] + "\n" + result["noncestr"] + "\n" + result["prepayid"] + "\n").encode()
        self.merchant.public_key().verify(base64.b64decode(result["sign"]), message, padding.PKCS1v15(), hashes.SHA256())
        self.assertEqual("Sign=WXPay", result["package"])
        self.assertNotIn("api_v3_key", result)

    def test_valid_encrypted_callback_grants_once_even_with_coupon(self):
        order = self.create()["order"]
        headers, raw = self.notification(self.transaction(order["id"]))
        self.billing.notification(headers, raw)
        self.billing.notification(headers, raw)
        state = self.app.store.account(self.account)
        self.assertEqual(300, state["member_remaining"])
        self.assertEqual(self.now + 30 * 86400, state["member_until"])
        self.assertEqual("PAID", self.billing.order(order["id"])["state"])
        with self.app.store.connect() as db:
            self.assertEqual(1, db.execute("SELECT count(*) FROM payment_events").fetchone()[0])
            self.assertNotIn("private-payer-not-stored", str([tuple(r) for r in db.execute("SELECT * FROM payment_orders")]))

    def test_forged_raw_signature_is_rejected_before_decryption(self):
        headers, raw = self.notification(self.transaction(self.create()["order"]["id"]))
        self.error("PAYMENT_SIGNATURE", lambda: self.billing.notification(headers, raw + b" "))
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])

    def test_unknown_public_key_or_stale_timestamp_is_rejected(self):
        headers, raw = self.notification(self.transaction(self.create()["order"]["id"]))
        self.error("PAYMENT_SIGNATURE", lambda: self.billing.notification(self.signed(raw, key_id="untrusted"), raw))
        self.error("PAYMENT_SIGNATURE", lambda: self.billing.notification(self.signed(raw, timestamp=self.now - 301), raw))

    def test_authenticated_but_invalid_ciphertext_is_rejected(self):
        headers, raw = self.notification(self.transaction(self.create()["order"]["id"]))
        payload = json.loads(raw); payload["resource"]["ciphertext"] = base64.b64encode(b"invalid-tag").decode()
        forged = encoded(payload)
        self.error("PAYMENT_PAYLOAD", lambda: self.billing.notification(self.signed(forged), forged))

    def test_amount_currency_merchant_appid_and_trade_type_must_match(self):
        order = self.create()["order"]
        for field, value, code in [("appid", "wrong", "PAYMENT_IDENTITY"), ("mchid", "99999", "PAYMENT_IDENTITY"),
                                  ("trade_type", "H5", "PAYMENT_IDENTITY"), ("trade_state", "NOTPAY", "PAYMENT_IDENTITY"),
                                  ("amount", {"total": 1, "currency": "CNY"}, "PAYMENT_AMOUNT"),
                                  ("amount", {"total": 1990, "currency": "USD"}, "PAYMENT_AMOUNT")]:
            transaction = self.transaction(order["id"]); transaction[field] = value
            headers, raw = self.notification(transaction)
            self.error(code, lambda: self.billing.notification(headers, raw))
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])

    def test_query_then_callback_and_concurrent_callbacks_never_double_grant(self):
        order = self.create()["order"]
        self.billing.reconcile(order["id"], self.account)
        headers, raw = self.notification(self.transaction(order["id"]))
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            list(pool.map(lambda _: self.billing.notification(headers, raw), range(4)))
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_member_renewal_extends_expiry_and_adds_ordered_credits(self):
        first = self.create()["order"]
        self.billing.fulfill(self.transaction(first["id"]), "first")
        second = self.create("payment-test-request-0002")["order"]
        self.billing.fulfill(self.transaction(second["id"], "420000000000000000000002"), "second")
        state = self.app.store.account(self.account)
        self.assertEqual(600, state["member_remaining"])
        self.assertEqual(self.now + 60 * 86400, state["member_until"])

    def test_transaction_id_cannot_be_applied_to_another_order(self):
        first = self.create()["order"]
        self.billing.fulfill(self.transaction(first["id"]), "first")
        second = self.create("payment-test-request-0002")["order"]
        self.error("PAYMENT_REPLAY", lambda: self.billing.fulfill(self.transaction(second["id"]), "second"))
        self.assertEqual(300, self.app.store.account(self.account)["member_remaining"])

    def test_another_account_cannot_query_or_close_order(self):
        order = self.create()["order"]
        self.error("ORDER_NOT_FOUND", lambda: self.billing.handle("GET", "/v1/orders/" + order["id"], {}, "other-account"))
        self.error("ORDER_NOT_FOUND", lambda: self.billing.handle("POST", "/v1/orders/" + order["id"] + "/close", {}, "other-account"))

    def test_pending_payment_blocks_account_deletion(self):
        self.create()
        self.error("PAYMENT_PENDING", lambda: self.app.store.delete(self.account, {"password": "test-only-password"}))

    def test_paid_account_deletion_keeps_minimal_financial_order_without_account(self):
        order = self.create()["order"]
        self.billing.fulfill(self.transaction(order["id"]), "paid-event")
        self.app.store.delete(self.account, {"password": "test-only-password"})
        stored = self.billing.order(order["id"])
        self.assertIsNone(stored["account"])
        self.assertIsNone(stored["grant_id"])
        self.assertEqual(1990, stored["amount_cents"])

    def test_failed_prepay_is_not_reported_paid_and_signed_missing_order_can_close(self):
        self.gateway.prepay = lambda order: (_ for _ in ()).throw(ServiceError("PAYMENT_PROVIDER", 503))
        self.error("PAYMENT_PROVIDER", self.create)
        with self.app.store.connect() as db:
            order = dict(db.execute("SELECT * FROM payment_orders").fetchone())
        self.assertEqual("CREATED", order["state"])
        self.gateway.query = lambda order_id: (_ for _ in ()).throw(ServiceError("PAYMENT_ORDER_MISSING", 404))
        result = self.billing.reconcile(order["id"], self.account)
        self.assertEqual("CLOSED", result["order"]["state"])
        self.app.store.delete(self.account, {"password": "test-only-password"})

    def test_verified_notpay_query_does_not_grant(self):
        order = self.create()["order"]
        transaction = self.transaction(order["id"]); transaction["trade_state"] = "NOTPAY"
        self.gateway.query = lambda _: transaction
        result = self.billing.reconcile(order["id"], self.account)
        self.assertEqual("PENDING", result["order"]["state"])
        self.assertEqual(0, self.app.store.account(self.account)["member_remaining"])


if __name__ == "__main__":
    unittest.main()
