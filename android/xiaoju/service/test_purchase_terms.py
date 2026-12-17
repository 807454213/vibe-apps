from dataclasses import replace
import unittest

from payments import PurchaseTerms
from test_payments import PaymentFixture


class PurchaseTermsTests(PaymentFixture, unittest.TestCase):
    def setUp(self):
        super().setUp()
        self.billing.terms = PurchaseTerms("test-v1", "合成测试主体", "https://example.com/member-terms", "https://example.com/privacy", "test@example.com")

    def create(self, request="payment-test-request-0001"):
        return self.billing.create(self.account, {"product": "monthly", "request_id": request, "terms_version": self.billing.terms.version})

    def test_published_terms_version_is_required_and_snapshotted(self):
        self.error("TERMS_CHANGED", lambda: self.billing.create(self.account, {"product": "monthly", "request_id": "payment-test-request-0001", "terms_version": "old"}))
        first = self.create()["order"]
        self.assertEqual("test-v1", first["terms_version"])
        self.billing.terms = replace(self.billing.terms, version="test-v2")
        self.error("IDEMPOTENCY_CONFLICT", self.create)
        original = self.billing.create(self.account, {"product": "monthly", "request_id": "payment-test-request-0001", "terms_version": "test-v1"})
        self.assertEqual(first["id"], original["order"]["id"])

    def test_closed_sales_keeps_order_history_but_cannot_create_or_resume_payment(self):
        order = self.create()["order"]
        self.billing.sales_open = False
        self.assertEqual(1, len(self.billing.handle("GET", "/v1/orders", {}, self.account)["orders"]))
        self.error("PAYMENTS_DISABLED", self.create)
        self.error("PAYMENTS_DISABLED", lambda: self.billing.handle("POST", "/v1/orders/" + order["id"] + "/pay", {"terms_version": "test-v1"}, self.account))

    def test_resuming_known_order_reuses_prepay_and_never_creates_another_order(self):
        order = self.create()["order"]
        transaction = self.transaction(order["id"]); transaction["trade_state"] = "NOTPAY"
        self.gateway.query = lambda _: transaction
        result = self.billing.handle("POST", "/v1/orders/" + order["id"] + "/pay", {"terms_version": "test-v1"}, self.account)
        self.assertIn("wechat_app", result)
        self.assertEqual(1, len(self.prepays))
        self.assertEqual(1, len(self.billing.list_orders(self.account, {})["orders"]))

    def test_unsafe_or_missing_published_legal_metadata_is_rejected(self):
        for changes in ({"version": ""}, {"merchant": ""}, {"terms_url": "http://example.com"}, {"privacy_url": "https://user:password@example.com"}, {"support_email": "not-an-email"}):
            with self.assertRaises(ValueError):
                replace(self.billing.terms, **changes)


if __name__ == "__main__":
    unittest.main()
