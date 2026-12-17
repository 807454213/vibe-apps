package local.reply.assistant

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ManagedServiceTest {
    private class Session : ServiceSession {
        override var token = ""
        override val installationSecret = "i".repeat(64)
        override var loginRequired = false
        override var accountJson = ""
        override var consent = true
    }
    private fun account(trial: Int = 10) = JSONObject().put("id", "a".repeat(32)).put("username", JSONObject.NULL)
        .put("trial_remaining", trial).put("member_remaining", 0).put("member_until", 0).put("mode", "mock")
    private fun response(json: JSONObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(json.toString())
    private fun guest() = response(JSONObject().put("token", "t".repeat(43)).put("account", account()))
    private fun client(session: Session, server: MockWebServer): ManagedServiceClient {
        // A Windows hosts-file reverse lookup can assign a non-loopback hostname to 127.0.0.1.
        // Keep the transport test on explicit loopback; do not weaken the production URL checks.
        val address = server.url("").newBuilder().host("127.0.0.1").build().toString()
        return ManagedServiceClient(session, address, true)
    }

    @Test fun productionRequiresHttpsAndEndpointCannotContainCredentialsOrQuery() {
        assertEquals("https://example.com/api", ServiceAddress.normalize("https://example.com/api/", false))
        assertEquals("http://127.0.0.1:8765", ServiceAddress.normalize("http://127.0.0.1:8765", true))
        for (value in listOf("", "http://example.com", "https://name:secret@example.com", "https://example.com?token=secret", "https://example.com#fragment"))
            assertThrows(ReplyFailure::class.java) { ServiceAddress.normalize(value, false) }
        assertThrows(ReplyFailure::class.java) { ServiceAddress.normalize("http://127.0.0.1:8765", false) }
    }
    @Test fun generationBootstrapsOnceAndNeverSendsModelCredentialsOrSystemPrompt() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(guest())
            server.enqueue(response(JSONObject().put("replies", org.json.JSONArray().put(JSONObject().put("topic", "方向一").put("text", "第一条"))
                .put(JSONObject().put("topic", "方向二").put("text", "第二条")).put(JSONObject().put("topic", "方向三").put("text", "第三条"))).put("account", account(9))))
            val session = Session(); val client = client(session, server)
            val call = client.newReplyCall(byteArrayOf(1, 2, 3), emptyList(), "com.tencent.mobileqq", ChatKind.GROUP, "简短", PersonalProfile(personality = "慢热"))
            assertEquals(3, client.executeReply(call).size)
            val bootstrap = server.takeRequest(); val request = server.takeRequest()
            assertEquals("/v1/sessions/guest", bootstrap.path)
            assertEquals("/v1/replies", request.path)
            assertEquals("Bearer " + "t".repeat(43), request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals("GROUP", body.getString("kind")); assertEquals("慢热", body.getJSONObject("profile").getString("personality"))
            for (key in listOf("api_key", "model", "messages", "is_member", "credits")) assertFalse(body.has(key))
            assertEquals(9, client.cachedAccount()!!.trial)
        }
    }
    @Test fun noServiceRequestBeforeDataConsent() {
        MockWebServer().use { server ->
            server.start(); val session = Session().apply { consent = false }
            assertThrows(ReplyFailure::class.java) { client(session, server).account() }
            assertEquals(0, server.requestCount)
        }
    }
    @Test fun savedSessionSkipsBootstrapAndQuotaErrorsDoNotLeakRawServerMessages() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setResponseCode(402).setBody("{\"error\":{\"code\":\"QUOTA_EXHAUSTED\",\"message\":\"sensitive_debug_value\"}}"))
            val session = Session().apply { token = "t".repeat(43) }
            val client = client(session, server)
            val error = assertThrows(ReplyFailure::class.java) { client.executeReply(client.newReplyCall(byteArrayOf(1), emptyList(), null, ChatKind.UNKNOWN, "", null)) }
            assertEquals(FailureKind.SERVICE_QUOTA, error.kind); assertFalse(error.message!!.contains("sensitive_debug_value"))
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun expiredRegisteredSessionRequiresLoginAndNeverCreatesFreshTrial() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":{\"code\":\"SESSION_EXPIRED\"}}"))
            val session = Session().apply { token = "t".repeat(43); loginRequired = true }
            val client = client(session, server)
            assertThrows(ReplyFailure::class.java) { client.account() }
            assertEquals("", session.token)
            assertThrows(ReplyFailure::class.java) { client.account() }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun noAutomaticRedirectOrCredentialForwarding() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/unsafe").newBuilder().host("127.0.0.1").build()).setBody("{}"))
            val session = Session().apply { token = "t".repeat(43) }
            assertThrows(ReplyFailure::class.java) { client(session, server).account() }
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun invalidBalancesAndAccountIdentityAreRejected() {
        assertThrows(ReplyFailure::class.java) { ServiceAccount.parse(account(-1)) }
        assertThrows(ReplyFailure::class.java) { ServiceAccount.parse(account().put("id", "bad")) }
        assertThrows(ReplyFailure::class.java) { ServiceAccount.parse(account().put("member_remaining", 1000001)) }
        assertThrows(ReplyFailure::class.java) { ServiceAccount.parse(account().put("mode", "unexpected")) }
    }
    @Test fun oversizedResponseIsRejected() {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setBody("x".repeat(128 * 1024 + 1)))
            val session = Session().apply { token = "t".repeat(43) }
            val error = assertThrows(ReplyFailure::class.java) { client(session, server).account() }
            assertEquals(FailureKind.SERVICE_FORMAT, error.kind)
        }
    }
    @Test fun optionalProfileAndPackageIdentityAreMinimized() {
        MockWebServer().use { server ->
            server.start(); val session = Session().apply { token = "t".repeat(43) }
            val request = client(session, server).newReplyCall(byteArrayOf(1), emptyList(), "private.other.app", ChatKind.UNKNOWN, "", PersonalProfile()).request()
            val buffer = okio.Buffer(); request.body!!.writeTo(buffer)
            val body = JSONObject(buffer.readUtf8())
            assertEquals("other", body.getString("app")); assertFalse(body.has("profile")); assertEquals(0, server.requestCount)
        }
    }
    @Test fun serverPromptsExactlyPreserveAllExistingAppAndChatInstructions() {
        val contract = JSONObject(File(requireNotNull(System.getProperty("replyPromptContract"))).readText())
        val provider = DoubaoProvider()
        for (app in listOf("com.tencent.mm", "com.tencent.mobileqq", "com.hpbr.bosszhipin", "other")) {
            for (kind in ChatKind.entries) {
                val request = provider.newCall(ModelConfig("test-key", "test-model"), byteArrayOf(1), packageName = app, kind = kind).request()
                val buffer = okio.Buffer(); request.body!!.writeTo(buffer)
                val prompt = JSONObject(buffer.readUtf8()).getJSONArray("messages").getJSONObject(0).getString("content")
                assertEquals("$app:$kind", prompt, contract.getString("$app:$kind"))
            }
        }
    }
}
