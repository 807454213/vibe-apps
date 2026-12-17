import base64
import io
import json
import re
from types import SimpleNamespace
import unittest
import urllib.error
from urllib.parse import urlsplit

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding

from payments import WechatGateway
from service import ServiceError, encoded
from test_payments import PaymentFixture


class PaymentGatewayTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        PaymentFixture.setUpClass.__func__(cls)

    def setUp(self):
        self.now = 1900000000
        self.gateway = WechatGateway(self.payment_config, clock=lambda: self.now)

    signed = PaymentFixture.signed
    error = PaymentFixture.error

    def response(self, raw):
        stream = io.BytesIO(raw)
        stream.headers = self.signed(raw)
        return stream

    def test_refund_request_uses_exact_server_amount_and_verifiable_utf8_signature(self):
        captured = []
        def send(request, timeout):
            captured.append(request)
            return self.response(encoded({"status": "PROCESSING"}))
        self.gateway.opener = SimpleNamespace(open=send)
        self.gateway.refund({"id": "b" * 32}, {"transaction_id": "420000000000000000000001", "amount_cents": 1990})
        request = captured[0]
        self.assertEqual("https://api.mch.weixin.qq.com/v3/refund/domestic/refunds", request.full_url)
        body = json.loads(request.data)
        self.assertEqual({"total": 1990, "refund": 1990, "currency": "CNY"}, body["amount"])
        self.assertEqual("https://api.example.com/v1/payments/wechat/refund-notify", body["notify_url"])
        auth = dict(re.findall(r'(\w+)="([^"]+)"', request.get_header("Authorization")))
        self.assertEqual(self.payment_config.mchid, auth["mchid"])
        path = urlsplit(request.full_url).path
        canonical = ("POST\n" + path + "\n" + auth["timestamp"] + "\n" + auth["nonce_str"] + "\n").encode() + request.data + b"\n"
        self.merchant.public_key().verify(base64.b64decode(auth["signature"]), canonical, padding.PKCS1v15(), hashes.SHA256())

    def test_only_signed_refund_not_found_can_authorize_original_id_retry(self):
        raw = encoded({"code": "RESOURCE_NOT_EXISTS"})
        def missing(request, timeout):
            raise urllib.error.HTTPError(request.full_url, 404, "not found", self.signed(raw), io.BytesIO(raw))
        self.gateway.opener = SimpleNamespace(open=missing)
        self.error("REFUND_NOT_FOUND", lambda: self.gateway.refund_query("a" * 32))
        def forged(request, timeout):
            raise urllib.error.HTTPError(request.full_url, 404, "not found", self.signed(raw), io.BytesIO(raw + b" "))
        self.gateway.opener = SimpleNamespace(open=forged)
        self.error("PAYMENT_SIGNATURE", lambda: self.gateway.refund_query("a" * 32))

    def test_signed_non_json_error_is_a_safe_provider_error(self):
        raw = b"private-provider-error-not-json"
        def invalid(request, timeout):
            raise urllib.error.HTTPError(request.full_url, 500, "failure", self.signed(raw), io.BytesIO(raw))
        self.gateway.opener = SimpleNamespace(open=invalid)
        self.error("PAYMENT_PROVIDER", lambda: self.gateway.refund_query("a" * 32))

    def test_provider_response_size_is_bounded(self):
        self.gateway.opener = SimpleNamespace(open=lambda *_args, **_kwargs: self.response(b"x" * 65537))
        self.error("PAYMENT_PROVIDER", lambda: self.gateway.refund_query("a" * 32))

    def test_signed_response_is_verified_before_trusting_payload(self):
        raw = encoded({"status": "SUCCESS"})
        def tampered(*_args, **_kwargs):
            stream = self.response(raw)
            stream.headers = self.signed(encoded({"status": "PROCESSING"}))
            return stream
        self.gateway.opener = SimpleNamespace(open=tampered)
        self.error("PAYMENT_SIGNATURE", lambda: self.gateway.refund_query("a" * 32))


if __name__ == "__main__":
    unittest.main()
