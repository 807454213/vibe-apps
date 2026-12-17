package local.reply.assistant

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

object ServiceAddress {
    fun normalize(value: String, debug: Boolean): String {
        val clean = value.trim().trimEnd('/')
        val uri = try { URI(clean) } catch (_: Exception) { throw ReplyFailure(FailureKind.SERVICE_CONFIG) }
        val loopback = debug && uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost")
        if ((!loopback && uri.scheme != "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null || uri.port !in -1..65535 ||
            uri.rawPath.orEmpty().contains("..")) throw ReplyFailure(FailureKind.SERVICE_CONFIG)
        return clean
    }
}

interface ServiceSession {
    var token: String
    val installationSecret: String
    var loginRequired: Boolean
    var accountJson: String
    val consent: Boolean
}

data class ServiceAccount(val id: String, val username: String?, val trial: Int, val member: Int,
    val memberUntil: Long, val mock: Boolean) {
    val total: Int get() = trial + member
    companion object {
        fun parse(json: JSONObject): ServiceAccount {
            try {
                val id = json.getString("id")
                val username = if (json.isNull("username")) null else json.getString("username")
                val trial = json.getInt("trial_remaining"); val member = json.getInt("member_remaining")
                val until = json.getLong("member_until"); val mode = json.getString("mode")
                if (!Regex("[a-f0-9]{32}").matches(id) || trial !in 0..1000000 || member !in 0..1000000 || until < 0 ||
                    mode !in setOf("mock", "ark") || (username != null && !Regex("[a-z0-9_]{3,32}").matches(username)))
                    throw IllegalArgumentException()
                return ServiceAccount(id, username, trial, member, until, mode == "mock")
            } catch (_: Exception) { throw ReplyFailure(FailureKind.SERVICE_FORMAT) }
        }
    }
}

class ManagedServiceClient(private val session: ServiceSession, baseUrl: String, debug: Boolean,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(40, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS).writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()) {
    private val base = ServiceAddress.normalize(baseUrl, debug)
    companion object { private val sessionLock = Any() }

    constructor(settings: AppSettings) : this(settings.serviceSession(), BuildConfig.SERVICE_BASE_URL, BuildConfig.DEBUG)

    private fun request(path: String, data: JSONObject? = null, token: String = ""): Call {
        val builder = Request.Builder().url(base + path)
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
        if (data != null) builder.post(data.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        return client.newCall(builder.build())
    }
    private fun parse(response: Response): JSONObject {
        response.use {
            val source = it.body?.source() ?: throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            source.request(128 * 1024L + 1)
            if (source.buffer.size > 128 * 1024) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            val json = try { JSONObject(source.readUtf8()) } catch (_: Exception) { throw ReplyFailure(FailureKind.SERVICE_FORMAT) }
            if (!it.isSuccessful) {
                val code = json.optJSONObject("error")?.optString("code")
                if (it.code == 401 && code in setOf("SESSION_EXPIRED", "LOGIN_REQUIRED")) session.token = ""
                throw ReplyFailure(when (code) {
                    "SESSION_EXPIRED", "LOGIN_REQUIRED" -> FailureKind.SERVICE_AUTH
                    "LOGIN_FAILED" -> FailureKind.SERVICE_LOGIN
                    "ACCOUNT_UNAVAILABLE", "ALREADY_REGISTERED" -> FailureKind.SERVICE_ACCOUNT
                    "INVALID_ACCOUNT" -> FailureKind.SERVICE_PASSWORD
                    "QUOTA_EXHAUSTED" -> FailureKind.SERVICE_QUOTA
                    "TRIAL_ENDED" -> FailureKind.SERVICE_QUOTA
                    "PAYMENTS_DISABLED", "PAYMENT_PROVIDER", "INVALID_ORDER", "ORDER_NOT_FOUND" -> FailureKind.SERVICE_PAYMENT
                    "PAYMENT_PENDING", "REFUND_PENDING", "REFUND_STATE", "REFUND_SUPPORT_REQUIRED" -> FailureKind.SERVICE_PAYMENT_PENDING
                    "TERMS_CHANGED" -> FailureKind.SERVICE_TERMS
                    "RECOVERY_FAILED" -> FailureKind.SERVICE_RECOVERY
                    "RATE_LIMIT", "MODEL_RATE_LIMIT", "DAILY_LIMIT", "BUSY" -> FailureKind.SERVICE_BUSY
                    "NEEDS_CONTEXT" -> FailureKind.CONTEXT
                    "REQUEST_PENDING", "REQUEST_FINISHED", "IDEMPOTENCY_CONFLICT" -> FailureKind.SERVICE_RESULT
                    "MODEL_TIMEOUT" -> FailureKind.SERVICE_TIMEOUT
                    else -> FailureKind.SERVER
                })
            }
            return json
        }
    }
    private fun remember(json: JSONObject): ServiceAccount {
        val account = ServiceAccount.parse(json)
        session.accountJson = json.toString()
        session.loginRequired = account.username != null
        return account
    }
    private fun acceptSession(json: JSONObject): ServiceAccount {
        val token = json.optString("token")
        if (!Regex("[A-Za-z0-9_-]{40,100}").matches(token)) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
        val account = remember(json.getJSONObject("account"))
        session.token = token
        return account
    }
    private fun ensureToken(): String = synchronized(sessionLock) {
        if (!session.consent) throw ReplyFailure(FailureKind.SERVICE_CONSENT)
        if (session.token.isNotEmpty()) return@synchronized session.token
        if (session.loginRequired) throw ReplyFailure(FailureKind.SERVICE_AUTH)
        acceptSession(parse(request("/v1/sessions/guest", JSONObject().put("installation_secret", session.installationSecret)).execute()))
        session.token
    }
    fun cachedAccount(): ServiceAccount? = try { ServiceAccount.parse(JSONObject(session.accountJson)) } catch (_: Exception) { null }
    fun account(): ServiceAccount = remember(parse(request("/v1/account", token = ensureToken()).execute()).getJSONObject("account"))
    fun register(username: String, password: String): ServiceAccount = remember(parse(request("/v1/account/register",
        JSONObject().put("username", username).put("password", password), ensureToken()).execute()).getJSONObject("account"))
    fun registerAccess(username: String, password: String): AccountAccess = decode {
        val response = parse(request("/v1/account/register", JSONObject().put("username", username).put("password", password), ensureToken()).execute())
        AccountAccess(remember(response.getJSONObject("account")), MemberRules.recovery(response.getString("recovery_code")))
    }
    fun recover(username: String, recoveryCode: String, newPassword: String): AccountAccess = decode {
        requireConsent()
        val response = parse(request("/v1/sessions/recover", JSONObject().put("username", username).put("recovery_code", MemberRules.recovery(recoveryCode)).put("new_password", newPassword)).execute())
        AccountAccess(acceptSession(response), MemberRules.recovery(response.getString("recovery_code")))
    }
    fun recoveryCode(password: String): String = decode {
        MemberRules.recovery(parse(request("/v1/account/recovery-code", JSONObject().put("password", password), ensureToken()).execute()).getString("recovery_code"))
    }
    private fun requireConsent() { if (!session.consent) throw ReplyFailure(FailureKind.SERVICE_CONSENT) }
    private fun <T> decode(block: () -> T): T = try { block() } catch (error: ReplyFailure) { throw error } catch (_: java.io.IOException) { throw ReplyFailure(FailureKind.NETWORK) } catch (_: Exception) { throw ReplyFailure(FailureKind.SERVICE_FORMAT) }
    fun catalog(): MemberCatalog = decode { requireConsent(); MemberCatalog.parse(parse(request("/v1/products").execute())) }
    fun orders(before: String? = null): OrderPage = decode {
        val result = if (before == null) parse(request("/v1/orders", token = ensureToken()).execute()) else
            parse(request("/v1/orders/list", JSONObject().put("before", MemberRules.id(before)), ensureToken()).execute())
        val rows = result.getJSONArray("orders")
        if (rows.length() > 20) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
        OrderPage((0 until rows.length()).map { MemberOrder.parse(rows.getJSONObject(it)) }, if (result.isNull("next_before")) null else MemberRules.id(result.getString("next_before")))
    }
    fun order(id: String, refresh: Boolean = false): OrderDetail = decode {
        val result = parse(request("/v1/orders/" + MemberRules.id(id) + if(refresh) "/refresh" else "", if(refresh) JSONObject() else null, ensureToken()).execute())
        OrderDetail.parse(result)
    }
    private fun financialToken(expectedAccount: String?): String {
        val token = ensureToken()
        if(expectedAccount != null) {
            MemberRules.id(expectedAccount)
            val actual = ServiceAccount.parse(parse(request("/v1/account", token = token).execute()).getJSONObject("account"))
            if(actual.id != expectedAccount) throw ReplyFailure(FailureKind.SERVICE_AUTH)
        }
        return token
    }
    fun checkout(requestId: String, termsVersion: String, expectedAccount: String? = null): Checkout = decode {
        if (!Regex("[A-Za-z0-9-]{16,80}").matches(requestId)) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
        val token = financialToken(expectedAccount)
        val result = parse(request("/v1/orders", JSONObject().put("product", "monthly").put("request_id", requestId).put("terms_version", termsVersion), token).execute())
        Checkout(MemberOrder.parse(result.getJSONObject("order")), result.optJSONObject("wechat_app"))
    }
    fun closeOrder(id: String): MemberOrder = decode { MemberOrder.parse(parse(request("/v1/orders/" + MemberRules.id(id) + "/close", JSONObject(), ensureToken()).execute()).getJSONObject("order")) }
    fun resumeOrder(id: String, termsVersion: String, expectedAccount: String? = null): Checkout = decode {
        val token = financialToken(expectedAccount)
        val result = parse(request("/v1/orders/" + MemberRules.id(id) + "/pay", JSONObject().put("terms_version", termsVersion), token).execute())
        Checkout(MemberOrder.parse(result.getJSONObject("order")), result.optJSONObject("wechat_app"))
    }
    fun refund(id: String, reason: String): MemberRefund = decode {
        if (reason !in setOf("not_needed", "quality", "technical", "other")) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
        MemberRefund.parse(parse(request("/v1/orders/" + MemberRules.id(id) + "/refund", JSONObject().put("reason", reason), ensureToken()).execute()).getJSONObject("refund"))
    }
    fun cancelRefund(id: String): MemberRefund = decode { MemberRefund.parse(parse(request("/v1/orders/" + MemberRules.id(id) + "/refund/cancel", JSONObject(), ensureToken()).execute()).getJSONObject("refund")) }
    fun login(username: String, password: String): ServiceAccount {
        if (!session.consent) throw ReplyFailure(FailureKind.SERVICE_CONSENT)
        return acceptSession(parse(request("/v1/sessions/login", JSONObject().put("username", username).put("password", password)).execute()))
    }
    fun logout() { requireConsent(); parse(request("/v1/sessions/logout", JSONObject(), session.token).execute()); session.token = ""; session.accountJson = "" }
    fun delete(password: String) {
        parse(request("/v1/account/delete", JSONObject().put("password", password), ensureToken()).execute())
        session.token = ""; session.accountJson = ""; session.loginRequired = false
    }
    fun newReplyCall(jpeg: ByteArray, previous: List<ReplySuggestion>, packageName: String?, kind: ChatKind,
        refinement: String, profile: PersonalProfile?): Call {
        val body = JSONObject().put("request_id", UUID.randomUUID().toString())
            .put("image_base64", java.util.Base64.getEncoder().encodeToString(jpeg))
            .put("kind", kind.name).put("app", packageName.takeIf { it in setOf("com.tencent.mm", "com.tencent.mobileqq", "com.hpbr.bosszhipin") } ?: "other")
            .put("refinement", Refinement.validate(refinement)).put("previous", JSONArray(previous.map { it.text }))
        profile?.normalized()?.takeIf { it.hasContent }?.let { body.put("profile", JSONObject(it.toJson())) }
        return request("/v1/replies", body, ensureToken())
    }
    fun executeReply(call: Call): List<ReplySuggestion> {
        val response = parse(call.execute())
        response.optJSONObject("account")?.let(::remember)
        return ReplyCodec.parse(response.toString())
    }
}

/** Captures the service choice for the whole operation, including response decoding. */
class GenerationProvider(settings: AppSettings) {
    private val managed = if (settings.usesManagedService) ManagedServiceClient(settings) else null
    private val direct = if (managed == null) DoubaoProvider() else null
    private val config = if (managed == null) settings.modelConfig() else null
    fun newCall(jpeg: ByteArray, previous: List<ReplySuggestion>, packageName: String?, kind: ChatKind,
        refinement: String, profile: PersonalProfile?): Call = managed?.newReplyCall(jpeg, previous, packageName, kind, refinement, profile)
        ?: direct!!.newCall(config!!, jpeg, previous, packageName, kind, refinement, profile)
    fun execute(call: Call) = managed?.executeReply(call) ?: direct!!.execute(call)
}
