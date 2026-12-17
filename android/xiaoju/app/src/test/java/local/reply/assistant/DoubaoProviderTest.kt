package local.reply.assistant

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class DoubaoProviderTest {
    private lateinit var server: MockWebServer
    private val config = ModelConfig("synthetic-test-key", "ep-synthetic-test")
    private val reply = """{"replies":[{"topic":"放慢节奏","text":"慢慢走走也不错。"},{"topic":"聊聊去处","text":"你更想去公园还是河边？"},{"topic":"周末放空","text":"给周末安排一个放空任务吧。"}]}"""
    @Before fun start() { server = MockWebServer(); server.start() }
    @After fun stop() { server.shutdown() }
    private fun provider(client: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build()) =
        DoubaoProvider(client, server.url("/api/v3/chat/completions").toString())
    private fun response() = JSONObject().put("choices", org.json.JSONArray().put(JSONObject()
        .put("finish_reason", "stop").put("message", JSONObject().put("content", reply)))).toString()
    @Test fun sendsOnlyExplicitImageAndGetsThreeReplies() {
        server.enqueue(MockResponse().setBody(response()))
        val provider = provider()
        val result = provider.execute(provider.newCall(config, byteArrayOf(1, 2, 3)))
        assertEquals(3, result.size)
        val request = server.takeRequest()
        assertEquals("Bearer synthetic-test-key", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("ep-synthetic-test", body.getString("model"))
        val image = body.getJSONArray("messages").getJSONObject(1).getJSONArray("content").getJSONObject(0)
        assertEquals("data:image/jpeg;base64,AQID", image.getJSONObject("image_url").getString("url"))
        assertFalse(body.getBoolean("stream"))
        val prompt = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("自主选出三个"))
        assertTrue(prompt.contains("topic"))
        assertFalse(prompt.contains("natural"))
    }
    @Test fun mapsAuthRateLimitAndServerFailuresWithoutRetrying() {
        listOf(400 to FailureKind.REQUEST, 401 to FailureKind.AUTH, 403 to FailureKind.AUTH, 429 to FailureKind.RATE_LIMIT, 503 to FailureKind.SERVER).forEach { (status, kind) ->
            server.enqueue(MockResponse().setResponseCode(status).setBody("secret body must not be surfaced"))
            val provider = provider()
            fails(kind) { provider.execute(provider.newCall(config, byteArrayOf(0))) }
        }
        assertEquals(5, server.requestCount)
    }
    @Test fun knownChatHasTrustedSideMappingAndDoesNotReplyToOwnLastMessage() {
        val provider = provider()
        val call = provider.newCall(config, byteArrayOf(1), packageName = "com.tencent.mm")
        val body = okio.Buffer().also { call.request().body!!.writeTo(it) }.readUtf8()
        val prompt = JSONObject(body).getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(prompt.contains("左侧气泡是对方，右侧气泡是我"))
        assertTrue(prompt.contains("不重复回答自己的问题"))
        assertTrue(prompt.contains("若只看到我的发言"))
        assertTrue(prompt.contains("引用框内文字"))
        assertTrue(prompt.contains("needs_more_context"))
        assertEquals(0, server.requestCount)
    }
    @Test fun genericAppsDoNotReceiveAnUnverifiedSideMapping() {
        assertFalse(SpeakerGuide.sided("other.chat.app"))
        assertTrue(SpeakerGuide.instruction("other.chat.app").contains("布局未预设"))
        assertFalse(SpeakerGuide.instruction("other.chat.app").contains("左侧气泡是对方"))
    }
    @Test fun groupAndBackgroundReachTheModelWithoutChangingTheOutputContract() {
        val call = provider().newCall(config, byteArrayOf(1), packageName = "com.tencent.mm", kind = ChatKind.GROUP,
            refinement = "这是同事工作群，请简洁、客气，不替我承诺时间。")
        val body = JSONObject(okio.Buffer().also { call.request().body!!.writeTo(it) }.readUtf8())
        val messages = body.getJSONArray("messages")
        val system = messages.getJSONObject(0).getString("content")
        val task = messages.getJSONObject(1).getJSONArray("content").getJSONObject(1).getString("text")
        assertTrue(system.contains("不同群成员"))
        assertTrue(system.contains("不添加我未明确给出的承诺"))
        assertTrue(system.contains("不能默认") || system.contains("不要默认"))
        assertTrue(system.contains("JSON"))
        assertTrue(task.contains("这是同事工作群"))
        assertFalse(system.contains("这是同事工作群"))
        assertEquals(0, server.requestCount)
    }
    @Test fun unmarkedChatIsNotForcedIntoAPrivateConversation() {
        val call = provider().newCall(config, byteArrayOf(1), packageName = "com.tencent.mobileqq", kind = ChatKind.UNKNOWN)
        val body = JSONObject(okio.Buffer().also { call.request().body!!.writeTo(it) }.readUtf8())
        val system = body.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(system.contains("先判断是私聊还是群聊"))
        assertTrue(system.contains("不能默认所有人都在对我说话"))
    }
    @Test fun personalProfileAndCurrentDirectionHaveSeparateUserContext() {
        val profile = PersonalProfile("测试称呼", "虚构学生背景", "慢热", "通常简短", "不承诺时间")
        val call = provider().newCall(config, byteArrayOf(1, 2, 3), refinement = "这次解释详细一点", profile = profile)
        val body = JSONObject(okio.Buffer().also { call.request().body!!.writeTo(it) }.readUtf8())
        val messages = body.getJSONArray("messages")
        val system = messages.getJSONObject(0).getString("content")
        val content = messages.getJSONObject(1).getJSONArray("content")
        val task = content.getJSONObject(1).getString("text")
        assertTrue(task.contains("虚构学生背景"))
        assertTrue(task.contains("这次解释详细一点"))
        assertFalse(system.contains("虚构学生背景"))
        assertTrue(system.contains("本次调整方向优先于长期表达偏好"))
        assertTrue(system.contains("不主动自报"))
        assertTrue(system.contains("JSON"))
        assertEquals("data:image/jpeg;base64,AQID", content.getJSONObject(0).getJSONObject("image_url").getString("url"))
        assertEquals(0, server.requestCount)
    }
    @Test fun emptyOrUnusedProfilesAreAbsentFromTheRequestData() {
        for (profile in listOf(null, PersonalProfile())) {
            val call = provider().newCall(config, byteArrayOf(1), profile = profile)
            val body = JSONObject(okio.Buffer().also { call.request().body!!.writeTo(it) }.readUtf8())
            val task = body.getJSONArray("messages").getJSONObject(1).getJSONArray("content").getJSONObject(1).getString("text")
            assertFalse(task.contains("长期个人资料（"))
            assertFalse(task.contains("nickname"))
        }
    }
    @Test fun rejectsWrongFormatAndTruncatedOutput() {
        server.enqueue(MockResponse().setBody("not JSON"))
        server.enqueue(MockResponse().setBody(response().replace("stop", "length")))
        val provider = provider()
        repeat(2) { fails(FailureKind.FORMAT) { provider.execute(provider.newCall(config, byteArrayOf(0))) } }
    }
    @Test fun exposesKnownErrorCodeWithoutRawProviderMessage() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"InvalidEndpointOrModel.NotFound","param":"model","message":"private credential and user data"}}"""))
        val provider = provider()
        try { provider.execute(provider.newCall(config, byteArrayOf(0))); fail("Expected failure") }
        catch (failure: ReplyFailure) {
            assertEquals(FailureKind.REQUEST, failure.kind)
            assertTrue(failure.message!!.contains("HTTP 404"))
            assertTrue(failure.message!!.contains("InvalidEndpointOrModel.NotFound"))
            assertTrue(failure.message!!.contains("参数：model"))
            assertFalse(failure.message!!.contains("private credential"))
        }
    }
    @Test fun unknownCodeAndParameterCannotExposeEchoedSecrets() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"synthetic-test-key","param":"Authorization","message":"synthetic-test-key"}}"""))
        val provider = provider()
        try { provider.execute(provider.newCall(config, byteArrayOf(0))); fail("Expected failure") }
        catch (failure: ReplyFailure) { assertEquals("HTTP 400", failure.safeDetail); assertFalse(failure.message!!.contains(config.apiKey)) }
    }
    @Test fun unopenedModelHasActionableChineseGuidance() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"ModelNotOpen","message":"private account metadata"}}"""))
        val provider = provider()
        try { provider.execute(provider.newCall(config, byteArrayOf(0))); fail("Expected failure") }
        catch (failure: ReplyFailure) {
            assertEquals(FailureKind.MODEL_NOT_OPEN, failure.kind)
            assertTrue(failure.message!!.contains("开通管理"))
            assertFalse(failure.message!!.contains("private account metadata"))
        }
    }
    @Test fun oversizedErrorBodyIsNotRendered() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("x".repeat(20000)))
        val provider = provider()
        try { provider.execute(provider.newCall(config, byteArrayOf(0))); fail("Expected failure") }
        catch (failure: ReplyFailure) { assertEquals("HTTP 400", failure.safeDetail) }
    }
    @Test fun enforcesWholeCallTimeoutAndNoRetry() {
        server.enqueue(MockResponse().setBody(response()).setBodyDelay(1, TimeUnit.SECONDS))
        val provider = provider(OkHttpClient.Builder().callTimeout(120, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build())
        fails(FailureKind.TIMEOUT) { provider.execute(provider.newCall(config, byteArrayOf(0))) }
        assertEquals(1, server.requestCount)
    }
    @Test fun cancellationDoesNotProduceUsableReplies() {
        val provider = provider()
        val call = provider.newCall(config, byteArrayOf(0))
        call.cancel()
        fails(FailureKind.CANCELED) { provider.execute(call) }
        assertEquals(0, server.requestCount)
    }
    private fun fails(kind: FailureKind, action: () -> Unit) {
        try { action(); fail("Expected $kind") } catch (failure: ReplyFailure) { assertEquals(kind, failure.kind) }
    }
}
