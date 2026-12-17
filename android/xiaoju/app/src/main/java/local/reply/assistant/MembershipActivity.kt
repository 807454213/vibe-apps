package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import org.json.JSONObject
import local.reply.assistant.Ui.add
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MembershipActivity : Activity() {
    private lateinit var settings: AppSettings
    private val worker = Executors.newSingleThreadExecutor()
    private var alive = true
    private var busy = false
    private var account: ServiceAccount? = null
    private var catalog: MemberCatalog? = null
    private var orders = emptyList<MemberOrder>()
    private var cursor: String? = null
    private var detail: OrderDetail? = null
    private var message = ""
    private var lastRefresh = 0L
    private var resumed = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        settings = AppSettings(this)
        render()
        if(settings.serviceConfigured && settings.serviceConsent) load()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); refreshPending() }
    override fun onResume() {
        super.onResume(); resumed = true
        if(!::settings.isInitialized || catalog == null || busy) return
        val cached = try { ManagedServiceClient(settings).cachedAccount() } catch(_: Exception) { null }
        if(cached?.id != account?.id || cached?.username != account?.username) {
            account = cached; orders = emptyList(); cursor = null; detail = null; render()
            if(cached != null && settings.serviceConsent) load()
        } else refreshPending()
    }
    override fun onPause() { resumed = false; super.onPause() }
    private fun pending(): JSONObject? = try { JSONObject(settings.pendingCheckout).takeIf { it.optString("account") == account?.id } } catch(_: Exception) { null }
    private fun refreshPending() {
        if(busy || !settings.serviceConsent || SystemClock.elapsedRealtime() - lastRefresh < 3000) return
        val id = pending()?.optString("order").orEmpty().ifBlank { detail?.order?.takeIf { it.pending }?.id ?: return }
        work {
            val client = ManagedServiceClient(settings)
            showOrder(client.order(id, true)); account = client.account(); lastRefresh = SystemClock.elapsedRealtime()
            message = "已从后台核对订单。"
        }
    }
    private fun load() = work {
        val client = ManagedServiceClient(settings)
        account = client.account(); catalog = client.catalog()
        if(account?.username != null) {
            try { val page = client.orders(); orders = page.orders; cursor = page.next }
            catch(e: ReplyFailure) { if(e.kind != FailureKind.SERVICE_PAYMENT) throw e }
        }
        pending()?.optString("order")?.takeIf { it.isNotBlank() }?.let { showOrder(client.order(it, true)) }
        lastRefresh = SystemClock.elapsedRealtime()
    }
    private fun render() {
        val body = Ui.screen(this, "会员与订单", "按月手动购买，价格与用量由后台核对。")
        fun button(card: android.widget.LinearLayout, text: String, primary: Boolean = false, click: () -> Unit) {
            card.add(Ui.button(this, text, primary) { if(!busy) click() }.apply { isEnabled = !busy }, 10)
        }
        val offer = Ui.card(this).apply { background = Ui.gradient(this@MembershipActivity) }
        val product = catalog?.product; val terms = catalog?.terms
        offer.add(Ui.text(this, product?.title ?: "让接话更轻松", 22f, bold = true))
        if(product != null) offer.add(Ui.text(this, "${MemberRules.price(product.cents)} / ${product.days} 天 · ${product.credits} 次\n手动续费，不自动扣款。", 17f), 12)
        else offer.add(Ui.text(this, "会员购买尚未开放。试用与已有资格可以在账号与用量中查看。", 14f, Ui.muted), 12)
        account?.let { offer.add(Ui.text(this, "试用 ${it.trial} 次 · 会员 ${it.member} 次" + if(it.mock) "\n本地演示服务，不产生真实付款。" else "", 14f, Ui.muted), 12) }
        if(product != null && terms != null) {
            offer.add(Ui.text(this, "服务提供者：${terms.merchant}", 13f, Ui.muted), 10)
            button(offer, "阅读会员服务条款") { open(terms.termsUrl) }
            button(offer, "阅读隐私政策") { open(terms.privacyUrl) }
            if(account?.username == null) button(offer, "保存账号后购买") { startActivity(Intent(this, AccountActivity::class.java)) }
            else if(catalog?.enabled == true && WechatPayment.configured && account?.mock == false) button(offer, "${MemberRules.price(product.cents)} · 购买 30 天", true) { confirmPurchase(product, terms) }
            else offer.add(Ui.text(this, "当前版本暂未开放付款。", 13f, Ui.orange), 10)
        }
        button(offer, if(busy) "正在核对…" else "刷新会员与订单") {
            if(!settings.serviceConfigured) { message = FailureKind.SERVICE_CONFIG.message; render() }
            else ManagedConsent.request(this) { load() }
        }
        offer.add(Ui.text(this, "成功生成一组三条建议计 1 次，换一批和应用调整另计。付款是否成功以后台核对为准。", 12f, Ui.muted), 12)
        body.add(offer, 18)
        if(message.isNotBlank()) body.add(Ui.text(this, message, 13f, Ui.orange), 14)
        detail?.let { selected ->
            val card = Ui.card(this)
            card.add(Ui.text(this, selected.order.label, 20f, bold = true))
            card.add(Ui.text(this, "${selected.order.title} · ${MemberRules.price(selected.order.cents)}\n${selected.order.credits} 次 / ${selected.order.days} 天\n订单号：${selected.order.id}\n创建于 ${date(selected.order.created)}", 14f), 12)
            selected.refunds.forEach { card.add(Ui.text(this, it.label, 14f, Ui.orange), 10) }
            if(selected.refundedCents > 0) card.add(Ui.text(this, "订单退款金额 ${MemberRules.price(selected.refundedCents)}\n实际到账请查看微信账单。", 14f, Ui.orange), 10)
            if(selected.refundReviewRequired) card.add(Ui.text(this, "退款与会员权益正在核对，请联系客服确认。", 14f, Ui.orange), 10)
            else if(selected.refundedCents in 1 until selected.order.cents) card.add(Ui.text(this, "部分退款已核对，当前可用权益请查看账号与用量。", 13f, Ui.muted), 10)
            button(card, "向后台核对状态", true) { work { val client = ManagedServiceClient(settings); detail = client.order(selected.order.id, true); account = client.account() } }
            if(selected.order.pending) {
                if(catalog?.enabled == true && terms != null && WechatPayment.configured && account?.mock == false)
                    button(card, "继续支付") { confirmPurchase(null, terms, selected.order) }
                button(card, "关闭未付款订单") {
                    AlertDialog.Builder(this).setTitle("关闭这笔订单？").setMessage("后台会先核对付款结果；已确认付款的订单不会被当作未付款关闭。")
                        .setNegativeButton("返回", null).setPositiveButton("核对并关闭") { _, _ -> work { val client = ManagedServiceClient(settings); client.closeOrder(selected.order.id); detail = client.order(selected.order.id); account = client.account() } }.show()
                }
            }
            val active = selected.refunds.lastOrNull { it.state !in setOf("REJECTED", "CLOSED") }
            if(selected.order.state == "PAID" && active == null && !selected.refundReviewRequired && selected.refundedCents == 0) button(card, "申请全额退款") { refundDialog(selected.order) }
            if(active?.state == "REQUESTED") button(card, "撤回待审核申请") { work { val client = ManagedServiceClient(settings); client.cancelRefund(selected.order.id); detail = client.order(selected.order.id) } }
            card.add(Ui.text(this, "申请提交不代表退款已完成。退款处理中或异常时，请核对状态并联系客服。", 12f, Ui.muted), 12)
            button(card, "收起订单详情") { detail = null; render() }
            body.add(card, 16)
        }
        val history = Ui.card(this)
        history.add(Ui.text(this, "订单记录", 18f, bold = true))
        if(orders.isEmpty()) history.add(Ui.text(this, "登录后可查看后台保存的订单。", 13f, Ui.muted), 12)
        orders.forEach { row -> button(history, "${row.label} · ${MemberRules.price(row.cents)}\n${date(row.created)}") { work { detail = ManagedServiceClient(settings).order(row.id) } } }
        cursor?.let { before -> button(history, "加载更早订单") { work { val page = ManagedServiceClient(settings).orders(before); orders = (orders + page.orders).distinctBy { it.id }; cursor = page.next } } }
        body.add(history, 16)
        body.add(Ui.nav(this, "反馈与客服", terms?.support ?: "https://github.com/807454213/vibe-apps/issues", "person") { startActivity(Intent(this, FeedbackActivity::class.java)) }, 14)
    }
    private fun confirmPurchase(product: MemberProduct?, terms: MemberTerms, existing: MemberOrder? = null) {
        val cents = existing?.cents ?: product?.cents ?: return
        if(existing != null && existing.termsVersion != terms.version) { message = FailureKind.SERVICE_TERMS.message; render(); return }
        AlertDialog.Builder(this).setTitle("确认购买 ${MemberRules.price(cents)}")
            .setMessage("${existing?.title ?: product?.title}，${existing?.credits ?: product?.credits} 次，30 天。手动续费，不自动扣款。\n\n请先阅读本页会员条款和隐私政策。继续将使用腾讯微信 OpenSDK 跳转微信完成付款；SDK 会处理完成支付所需的应用、设备和网络信息，具体见其个人信息处理规则。\n\n服务提供者：${terms.merchant}\n条款版本：${terms.version}")
            .setNeutralButton("SDK 个人信息规则") { _, _ -> open(WechatPayment.PRIVACY_URL) }
            .setNegativeButton("返回", null).setPositiveButton("同意条款并前往微信") { _, _ -> checkout(product, terms, existing) }.show()
    }
    private fun checkout(product: MemberProduct?, terms: MemberTerms, existing: MemberOrder?) {
        if(account?.username == null || account?.mock != false || !settings.serviceConsent || !WechatPayment.configured) return
        val expectedAccount = account!!.id
        val saved = pending()
        val requestId = saved?.optString("request").orEmpty().ifBlank { UUID.randomUUID().toString() }
        if(existing == null) settings.pendingCheckout = JSONObject().put("account", account!!.id).put("request", requestId).put("terms", terms.version).toString()
        var arguments: WechatArguments? = null
        work(action = {
            val client = ManagedServiceClient(settings)
            val result = if(existing == null) client.checkout(requestId, terms.version, expectedAccount) else client.resumeOrder(existing.id, terms.version, expectedAccount)
            detail = OrderDetail(result.order, emptyList())
            if((product != null && (result.order.cents != product.cents || result.order.credits != product.credits)) || result.order.termsVersion != terms.version) throw ReplyFailure(FailureKind.SERVICE_TERMS)
            settings.pendingCheckout = if(result.order.pending) JSONObject().put("account", expectedAccount).put("request", requestId).put("order", result.order.id).put("terms", terms.version).toString() else ""
            if(result.order.state == "PENDING" && result.wechat != null) arguments = WechatArguments.parse(result.wechat, BuildConfig.WECHAT_APP_ID)
            message = if(arguments != null) "请完成微信页面操作，返回后将向后台核对。" else result.order.label + "，请刷新核对。"
        }, after = {
            if(ManagedServiceClient(settings).cachedAccount()?.id != expectedAccount) { message = FailureKind.SERVICE_AUTH.message; render() }
            else arguments?.let { try { WechatPayment.launch(this, it) } catch(e: Exception) { message = (e as? ReplyFailure)?.message ?: FailureKind.SERVICE_PAYMENT.message; render() } }
        })
    }
    private fun refundDialog(order: MemberOrder) {
        val labels = arrayOf("暂时不需要", "回复质量", "使用故障", "其他原因")
        val reasons = arrayOf("not_needed", "quality", "technical", "other")
        var selected = 0
        AlertDialog.Builder(this).setTitle("申请全额退款 ${MemberRules.price(order.cents)}")
            .setSingleChoiceItems(labels, 0) { _, index -> selected = index }
            .setNegativeButton("返回", null).setPositiveButton("提交申请") { _, _ -> work {
                val client = ManagedServiceClient(settings); client.refund(order.id, reasons[selected]); detail = client.order(order.id); message = "退款申请已提交，等待后台审核。"
            } }.show()
    }
    private fun open(url: String) { DeviceChecks.open(this, Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    private fun date(value: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(value * 1000))
    private fun showOrder(value: OrderDetail) {
        detail = value
        if(!value.order.pending && pending()?.optString("order") == value.order.id) settings.pendingCheckout = ""
    }
    private fun work(action: () -> Unit) = work(action, {})
    private fun work(action: () -> Unit, after: () -> Unit) {
        if(busy) return
        busy = true; message = ""; render()
        worker.execute {
            var failure: String? = null
            try { action() } catch(e: Exception) { failure = (e as? ReplyFailure)?.message ?: "网络未确认结果，请先刷新订单，避免重复操作。" }
            runOnUiThread {
                if(!alive) return@runOnUiThread
                busy = false; if(failure != null) message = failure!!
                render(); if(failure == null && resumed) after()
            }
        }
    }
    override fun onDestroy() { alive = false; worker.shutdownNow(); super.onDestroy() }
}
