package local.reply.assistant

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MembershipTest {
    private class Session : ServiceSession {
        override var token = "t".repeat(43)
        override val installationSecret = "i".repeat(64)
        override var loginRequired = true
        override var accountJson = ""
        override var consent = true
    }
    private fun client(server: MockWebServer, session: Session = Session()) = ManagedServiceClient(session, server.url("").newBuilder().host("127.0.0.1").build().toString(), true)
    private fun response(json: JSONObject) = MockResponse().setBody(json.toString()).setHeader("Content-Type", "application/json")
    private fun account() = JSONObject().put("id", "a".repeat(32)).put("username", "test_user").put("trial_remaining", 9).put("member_remaining", 300).put("member_until", 1900000000).put("mode", "ark")
    private fun product() = JSONObject().put("id", "monthly").put("title", "合成测试会员").put("amount_cents", 1990).put("currency", "CNY").put("credits", 300).put("duration_days", 30).put("auto_renew", false)
    private fun terms() = JSONObject().put("version", "test-v1").put("merchant", "合成测试主体").put("terms_url", "https://example.com/terms").put("privacy_url", "https://example.com/privacy").put("support_email", "test@example.com")
    private fun order(state: String = "PENDING") = JSONObject().put("id", "b".repeat(32)).put("title", "合成测试会员").put("amount_cents", 1990).put("credits", 300).put("days", 30).put("created", 1900000000).put("expires", 1900000900).put("state", state).put("terms_version", "test-v1")

    @Test fun closedCatalogNeverShowsSamplePrice() {
        val result = MemberCatalog.parse(JSONObject().put("payments_enabled", false).put("products", org.json.JSONArray().put(product())))
        assertFalse(result.enabled); assertNull(result.product); assertNull(result.terms)
    }
    @Test fun catalogRequiresExplicitPriceCurrencyManualRenewalAndLegalUrls() {
        assertEquals("¥19.90", MemberRules.price(MemberProduct.parse(product()).cents))
        assertThrows(ReplyFailure::class.java) { MemberProduct.parse(product().put("auto_renew", true)) }
        assertThrows(ReplyFailure::class.java) { MemberProduct.parse(product().put("currency", "USD")) }
        assertThrows(ReplyFailure::class.java) { MemberTerms.parse(terms().put("terms_url", "http://example.com")) }
        assertThrows(ReplyFailure::class.java) { MemberTerms.parse(terms().put("privacy_url", "https://user:password@example.com")) }
    }
    @Test fun recoveryResponseNeverStoresRawCodeInCachedAccount() {
        MockWebServer().use { server ->
            server.start(); val session = Session()
            server.enqueue(response(JSONObject().put("account", account()).put("recovery_code", "c".repeat(64))))
            val result = client(server, session).registerAccess("test_user", "test-password")
            assertEquals("c".repeat(64), result.recoveryCode)
            assertFalse(session.accountJson.contains("c".repeat(64)))
            assertEquals("/v1/account/register", server.takeRequest().path)
        }
    }
    @Test fun recoveryUsesReplacementSessionAndPreservesSafeErrorForInvalidCode() {
        MockWebServer().use { server ->
            server.start(); val session = Session()
            server.enqueue(response(JSONObject().put("token", "n".repeat(43)).put("account", account()).put("recovery_code", "d".repeat(64))))
            client(server, session).recover("test_user", "c".repeat(64), "new-password")
            assertEquals("n".repeat(43), session.token)
            val request = server.takeRequest()
            assertEquals("/v1/sessions/recover", request.path); assertNull(request.getHeader("Authorization"))
            server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":{\"code\":\"RECOVERY_FAILED\",\"message\":\"private-debug\"}}"))
            val failure = assertThrows(ReplyFailure::class.java) { client(server, session).recover("test_user", "e".repeat(64), "new-password") }
            assertEquals(FailureKind.SERVICE_RECOVERY, failure.kind); assertEquals("n".repeat(43), session.token)
        }
    }
    @Test fun newFinancialAndRecoveryCallsAllRequireConsent() {
        MockWebServer().use { server ->
            server.start(); val client = client(server, Session().apply { consent = false })
            val calls: List<() -> Any?> = listOf({client.catalog()}, {client.orders()}, {client.checkout("request-test-00001", "test-v1")},
                {client.recover("test_user", "c".repeat(64), "new-password")}, {client.recoveryCode("test-password")}, {client.logout()})
            calls.forEach { call -> assertEquals(FailureKind.SERVICE_CONSENT, assertThrows(ReplyFailure::class.java) { call() }.kind) }
            assertEquals(0, server.requestCount)
        }
    }
    @Test fun checkoutSendsOnlyProductRequestIdAndAcceptedTermsVersion() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(response(JSONObject().put("order", order())))
            client(server).checkout("request-test-00001", "test-v1")
            val sent = JSONObject(server.takeRequest().body.readUtf8())
            assertEquals(setOf("product", "request_id", "terms_version"), sent.keys().asSequence().toSet())
            assertEquals("request-test-00001", sent.getString("request_id"))
        }
    }
    @Test fun existingOrderResumeNeverCreatesNewOrder() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(response(JSONObject().put("order", order("PAID"))))
            val result = client(server).resumeOrder("b".repeat(32), "test-v1")
            assertEquals("付款已确认", result.order.label); assertNull(result.wechat)
            assertEquals("/v1/orders/" + "b".repeat(32) + "/pay", server.takeRequest().path)
        }
    }
    @Test fun changedAccountCannotCreatePaymentForTheWrongDisplayedIdentity() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(response(JSONObject().put("account", account().put("id", "e".repeat(32)))))
            val error = assertThrows(ReplyFailure::class.java) { client(server).checkout("request-test-00001", "test-v1", "a".repeat(32)) }
            assertEquals(FailureKind.SERVICE_AUTH, error.kind)
            assertEquals(1, server.requestCount); assertEquals("/v1/account", server.takeRequest().path)
        }
    }
    @Test fun unsafeOrderIdAndUnknownRefundReasonNeverReachServer() {
        MockWebServer().use { server ->
            server.start(); val client = client(server)
            assertThrows(ReplyFailure::class.java) { client.order("../admin") }
            assertThrows(ReplyFailure::class.java) { client.refund("b".repeat(32), "chat contents") }
            assertEquals(0, server.requestCount)
        }
    }
    @Test fun sdkArgumentsMustMatchBuildAppIdAndNeverImplyMembershipSuccess() {
        val appId = "wx" + "a".repeat(16)
        val data = JSONObject().put("appid", appId).put("partnerid", "190000001").put("prepayid", "prepay_test_1234")
            .put("package", "Sign=WXPay").put("noncestr", "a".repeat(16)).put("timestamp", "1900000000")
            .put("sign", java.util.Base64.getEncoder().encodeToString(ByteArray(256)))
        assertEquals(appId, WechatArguments.parse(data, appId).appId)
        assertThrows(ReplyFailure::class.java) { WechatArguments.parse(data, "wx" + "b".repeat(16)) }
        assertThrows(ReplyFailure::class.java) { WechatArguments.parse(data, "") }
        assertEquals("等待付款", MemberOrder.parse(order()).label)
    }
    @Test fun partialRefundDetailsRemainDistinctFromOriginalPurchaseAndRequireBoundedAmounts() {
        val json = JSONObject().put("order", order("PAID")).put("refund_review_required", true).put("refunded_cents", 500)
            .put("entitlement_days", 20).put("order_remaining", 200)
        val result = OrderDetail.parse(json)
        assertEquals(500, result.refundedCents); assertTrue(result.refundReviewRequired)
        assertEquals(1990, result.order.cents); assertEquals(30, result.order.days)
        assertThrows(ReplyFailure::class.java) { OrderDetail.parse(json.put("refunded_cents", 1991)) }
        assertThrows(ReplyFailure::class.java) { OrderDetail.parse(json.put("refunded_cents", 500).put("order_remaining", 301)) }
        assertEquals(0, OrderDetail.parse(JSONObject().put("order", order("PAID"))).refundedCents)
    }
}
