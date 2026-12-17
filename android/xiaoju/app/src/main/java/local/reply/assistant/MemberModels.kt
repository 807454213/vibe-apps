package local.reply.assistant

import org.json.JSONObject
import java.net.URI
import java.util.Locale

object MemberRules {
    fun id(value: String): String = value.takeIf { Regex("[a-f0-9]{32}").matches(it) } ?: throw ReplyFailure(FailureKind.SERVICE_FORMAT)
    fun legalUrl(value: String): String {
        val uri = try { URI(value) } catch (_: Exception) { throw ReplyFailure(FailureKind.SERVICE_FORMAT) }
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || value.length > 500)
            throw ReplyFailure(FailureKind.SERVICE_FORMAT)
        return value
    }
    fun recovery(value: String): String = value.replace("-", "").replace(" ", "").lowercase(Locale.ROOT)
        .takeIf { Regex("[a-f0-9]{64}").matches(it) } ?: throw ReplyFailure(FailureKind.SERVICE_RECOVERY)
    fun price(cents: Int) = String.format(Locale.CHINA, "¥%d.%02d", cents / 100, cents % 100)
}

data class AccountAccess(val account: ServiceAccount, val recoveryCode: String)
data class MemberProduct(val id: String, val title: String, val cents: Int, val credits: Int, val days: Int) {
    companion object {
        fun parse(j: JSONObject): MemberProduct {
            val result = MemberProduct(j.getString("id"), j.getString("title"), j.getInt("amount_cents"), j.getInt("credits"), j.getInt("duration_days"))
            if (result.id != "monthly" || result.title.length !in 1..80 || result.cents !in 1..100000 || result.credits !in 1..100000 || result.days != 30 || j.getString("currency") != "CNY" || j.getBoolean("auto_renew"))
                throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            return result
        }
    }
}
data class MemberTerms(val version: String, val merchant: String, val termsUrl: String, val privacyUrl: String, val support: String) {
    companion object {
        fun parse(j: JSONObject): MemberTerms {
            val result = MemberTerms(j.getString("version"), j.getString("merchant"), MemberRules.legalUrl(j.getString("terms_url")), MemberRules.legalUrl(j.getString("privacy_url")), j.getString("support_email"))
            if (!Regex("[A-Za-z0-9._-]{1,40}").matches(result.version) || result.merchant.length !in 1..80 || result.support.length !in 5..200 || !result.support.contains('@'))
                throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            return result
        }
    }
}
data class MemberCatalog(val enabled: Boolean, val product: MemberProduct?, val terms: MemberTerms?) {
    companion object {
        fun parse(j: JSONObject): MemberCatalog {
            if (!j.getBoolean("payments_enabled")) return MemberCatalog(false, null, null)
            val products = j.getJSONArray("products")
            if (products.length() != 1) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            return MemberCatalog(true, MemberProduct.parse(products.getJSONObject(0)), MemberTerms.parse(j.getJSONObject("terms")))
        }
    }
}
data class MemberOrder(val id: String, val title: String, val cents: Int, val credits: Int, val days: Int,
    val created: Long, val expires: Long, val state: String, val termsVersion: String?) {
    val pending get() = state in setOf("CREATED", "PENDING")
    val label get() = when(state) { "CREATED" -> "正在确认订单"; "PENDING" -> "等待付款"; "PAID" -> "付款已确认"; "CLOSED" -> "订单已关闭"; "REFUNDING" -> "退款处理中"; "REFUNDED" -> "退款已确认"; else -> "请刷新核对" }
    companion object {
        fun parse(j: JSONObject): MemberOrder {
            val result = MemberOrder(MemberRules.id(j.getString("id")), j.getString("title"), j.getInt("amount_cents"), j.getInt("credits"), j.getInt("days"), j.getLong("created"), j.getLong("expires"), j.getString("state"), if(j.isNull("terms_version")) null else j.getString("terms_version"))
            if (result.cents !in 1..100000 || result.credits !in 1..100000 || result.days != 30 || result.created < 0 || result.expires < result.created || result.title.length !in 1..80 || result.state !in setOf("CREATED","PENDING","PAID","CLOSED","REFUNDING","REFUNDED"))
                throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            return result
        }
    }
}
data class MemberRefund(val id: String, val state: String, val decision: String?) {
    val label get() = when(state) { "REQUESTED" -> "退款待审核"; "APPROVED", "PROCESSING" -> "退款处理中"; "SUCCESS" -> "退款已确认"; "ABNORMAL" -> "退款异常，请联系客服"; "CLOSED" -> "退款已关闭"; "REJECTED" -> if(decision == "withdrawn") "已撤回申请" else "请联系客服核对申请"; else -> "请刷新核对" }
    companion object {
        fun parse(j: JSONObject): MemberRefund {
            val result = MemberRefund(MemberRules.id(j.getString("id")), j.getString("state"), if(j.isNull("decision")) null else j.getString("decision"))
            if(result.state !in setOf("REQUESTED","APPROVED","PROCESSING","SUCCESS","ABNORMAL","CLOSED","REJECTED")) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            return result
        }
    }
}
data class OrderPage(val orders: List<MemberOrder>, val next: String?)
data class OrderDetail(val order: MemberOrder, val refunds: List<MemberRefund>, val refundReviewRequired: Boolean = false,
    val refundedCents: Int = 0, val entitlementDays: Int = order.days, val orderRemaining: Int = 0) {
    companion object {
        fun parse(j: JSONObject): OrderDetail {
            val order = MemberOrder.parse(j.getJSONObject("order"))
            val rows = j.optJSONArray("refunds") ?: org.json.JSONArray()
            if(rows.length() > 100) throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            val refunds = (0 until rows.length()).map { MemberRefund.parse(rows.getJSONObject(it)) }
            if(listOf("refund_review_required", "refunded_cents", "entitlement_days", "order_remaining").none { j.has(it) }) return OrderDetail(order, refunds)
            val result = OrderDetail(order, refunds, j.getBoolean("refund_review_required"), j.getInt("refunded_cents"), j.getInt("entitlement_days"), j.getInt("order_remaining"))
            if(result.refundedCents !in 0..order.cents || result.entitlementDays !in 0..order.days || result.orderRemaining !in 0..order.credits)
                throw ReplyFailure(FailureKind.SERVICE_FORMAT)
            return result
        }
    }
}
data class Checkout(val order: MemberOrder, val wechat: JSONObject?)

data class WechatArguments(val appId: String, val partnerId: String, val prepayId: String, val nonce: String, val timestamp: String, val sign: String) {
    companion object {
        fun parse(j: JSONObject, expectedAppId: String): WechatArguments {
            val result = WechatArguments(j.getString("appid"), j.getString("partnerid"), j.getString("prepayid"), j.getString("noncestr"), j.getString("timestamp"), j.getString("sign"))
            if (!Regex("wx[a-fA-F0-9]{16}").matches(expectedAppId) || result.appId != expectedAppId || !Regex("[0-9]{6,20}").matches(result.partnerId) ||
                !Regex("[A-Za-z0-9_-]{8,128}").matches(result.prepayId) || !Regex("[A-Za-z0-9]{8,128}").matches(result.nonce) ||
                !Regex("[0-9]{10,12}").matches(result.timestamp) || j.getString("package") != "Sign=WXPay" ||
                try { java.util.Base64.getDecoder().decode(result.sign).size < 256 } catch (_: Exception) { true }) throw ReplyFailure(FailureKind.SERVICE_PAYMENT)
            return result
        }
    }
}
