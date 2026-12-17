package local.reply.assistant

import android.content.Context
import com.tencent.mm.opensdk.modelpay.PayReq
import com.tencent.mm.opensdk.openapi.WXAPIFactory

object WechatPayment {
    val configured: Boolean get() = Regex("wx[a-fA-F0-9]{16}").matches(BuildConfig.WECHAT_APP_ID)
    const val PRIVACY_URL = "https://support.weixin.qq.com/cgi-bin/mmsupportacctnodeweb-bin/pages/RYiYJkLOrQwu0nb8"
    fun privateLogging() {
        com.tencent.mm.opensdk.utils.Log.setLogImpl(object : com.tencent.mm.opensdk.utils.ILog {
            override fun v(tag: String?, message: String?) {}
            override fun d(tag: String?, message: String?) {}
            override fun i(tag: String?, message: String?) {}
            override fun w(tag: String?, message: String?) {}
            override fun e(tag: String?, message: String?) {}
        })
    }
    fun launch(context: Context, arguments: WechatArguments) {
        if (!configured || arguments.appId != BuildConfig.WECHAT_APP_ID || !AppSettings(context).serviceConsent) throw ReplyFailure(FailureKind.SERVICE_PAYMENT)
        privateLogging()
        val api = WXAPIFactory.createWXAPI(context, BuildConfig.WECHAT_APP_ID, true)
        try {
            if (!api.registerApp(BuildConfig.WECHAT_APP_ID) || !api.isWXAppInstalled) throw ReplyFailure(FailureKind.SERVICE_PAYMENT)
            val request = PayReq().apply {
                appId = arguments.appId; partnerId = arguments.partnerId; prepayId = arguments.prepayId
                packageValue = "Sign=WXPay"; nonceStr = arguments.nonce; timeStamp = arguments.timestamp; sign = arguments.sign
            }
            if (!api.sendReq(request)) throw ReplyFailure(FailureKind.SERVICE_PAYMENT)
        } finally { api.detach() }
    }
}
