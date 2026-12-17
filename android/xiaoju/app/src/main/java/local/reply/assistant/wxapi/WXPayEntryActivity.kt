package local.reply.assistant.wxapi

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.tencent.mm.opensdk.modelbase.BaseReq
import com.tencent.mm.opensdk.modelbase.BaseResp
import com.tencent.mm.opensdk.openapi.IWXAPIEventHandler
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import local.reply.assistant.*

class WXPayEntryActivity : Activity(), IWXAPIEventHandler {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); receive(intent) }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent) }
    private fun receive(value: Intent) {
        if (!WechatPayment.configured || !AppSettings(this).serviceConsent) { finish(); return }
        WechatPayment.privateLogging()
        val api = WXAPIFactory.createWXAPI(this, BuildConfig.WECHAT_APP_ID, true)
        try { if (!api.handleIntent(value, this)) finish() } catch (_: Exception) { finish() } finally { api.detach() }
    }
    override fun onReq(request: BaseReq) { finish() }
    override fun onResp(response: BaseResp) {
        // SDK return codes do not establish payment. The private screen queries its own saved order.
        startActivity(Intent(this, MembershipActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
