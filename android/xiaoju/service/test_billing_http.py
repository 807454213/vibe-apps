import unittest

import httpx

from production import ProductionApp, PublicSettings
from test_refunds import RefundFixture


class BillingHttpTests(RefundFixture, unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        settings = PublicSettings("https://api.example.com", b"p" * 32, b"i" * 32, ("127.0.0.1/32",))
        app = ProductionApp(self.app, settings, self.billing)
        self.client = httpx.AsyncClient(transport=httpx.ASGITransport(app=app, client=("127.0.0.1", 12345)), base_url=settings.base_url)
        self.headers = {"X-Xiaoju-Proxy-Key": "p" * 32, "X-Xiaoju-Client-IP": "203.0.113.12", "X-Forwarded-Proto": "https"}
        self.auth = {**self.headers, "Authorization": "Bearer " + self.token}

    async def asyncTearDown(self):
        await self.client.aclose()

    async def test_authenticated_customer_can_read_own_orders_and_request_but_cannot_approve_refund(self):
        order = self.paid()
        response = await self.client.get("/v1/orders", headers=self.auth)
        self.assertEqual(order["id"], response.json()["orders"][0]["id"])
        response = await self.client.post("/v1/orders/" + order["id"] + "/refund", headers=self.auth, json={"reason": "quality"})
        self.assertEqual("REQUESTED", response.json()["refund"]["state"])
        response = await self.client.post("/v1/orders/" + order["id"] + "/refund/approve", headers=self.auth, json={})
        self.assertEqual(404, response.status_code)
        self.assertEqual([], self.refund_calls)
        response = await self.client.get("/v1/orders/" + order["id"], headers=self.auth)
        self.assertEqual(1, len(response.json()["refunds"]))
        response = await self.client.post("/v1/orders/" + order["id"] + "/refund/cancel", headers=self.auth, json={})
        self.assertEqual("withdrawn", response.json()["refund"]["decision"])

    async def test_order_list_and_refund_creation_require_authentication(self):
        order = self.paid()
        response = await self.client.get("/v1/orders", headers=self.headers)
        self.assertEqual(401, response.status_code)
        response = await self.client.post("/v1/orders/" + order["id"] + "/refund", headers=self.headers, json={"reason": "quality"})
        self.assertEqual(401, response.status_code)

    async def test_verified_refund_notification_works_without_bearer_and_rejects_tampering(self):
        refund = self.requested()
        self.refunds.approve(refund["id"])
        signed, raw = self.callback(self.receipt(refund["id"], "SUCCESS", True))
        headers = {**self.headers, **signed, "Content-Type": "application/json"}
        response = await self.client.post("/v1/payments/wechat/refund-notify", headers=headers, content=raw + b" ")
        self.assertEqual(401, response.status_code)
        response = await self.client.post("/v1/payments/wechat/refund-notify", headers=headers, content=raw)
        self.assertEqual(204, response.status_code)
        self.assertEqual("SUCCESS", self.refunds.get(refund["id"])["state"])

    async def test_refund_notifications_have_separate_small_body_limit(self):
        response = await self.client.post("/v1/payments/wechat/refund-notify", headers={**self.headers, "Content-Type": "application/json"}, content=b"x" * 65537)
        self.assertEqual(413, response.status_code)


if __name__ == "__main__":
    unittest.main()
