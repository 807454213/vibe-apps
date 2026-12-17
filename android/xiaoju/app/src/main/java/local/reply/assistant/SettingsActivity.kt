package local.reply.assistant

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import local.reply.assistant.Ui.add
import okhttp3.Call
import java.util.concurrent.Executors

class SettingsActivity : Activity() {
    private lateinit var settings: AppSettings
    private lateinit var model: EditText
    private lateinit var key: EditText
    private lateinit var status: TextView
    private lateinit var test: Button
    private val worker = Executors.newSingleThreadExecutor()
    private val gate = RequestGate()
    private var call: Call? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        settings = AppSettings(this)
        val body = Ui.screen(this, "模型设置", "连接你的豆包，为每段对话找到合适的接法。")
        val privacy = Ui.card(this).apply { background = Ui.shape(Ui.soft, 20, context = context) }
        privacy.add(Ui.text(this, "你的凭证，只留在你的手机", 15f, Ui.orange, true))
        privacy.add(Ui.text(this, "这是个人模型高级选项。凭证加密保存在本机，仅在你主动生成或测试连接时使用。保存后切换为个人模型。", 13f, Ui.muted), 8)
        body.add(privacy, 18)
        val card = Ui.card(this)
        card.add(Ui.section(this, "个人模型连接", if (settings.personalModelConfigured) "已配置" else "待配置"))
        card.add(Ui.text(this, "模型／接入点 ID", 13f, Ui.muted), 22)
        model = Ui.field(this, "支持图片输入的模型 ID 或 ep-…").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(settings.modelId)
        }
        card.add(model, 10)
        card.add(Ui.text(this, "API Key", 13f, Ui.muted), 22)
        key = Ui.field(this, if (settings.hasKey) "已加密保存；留空可保留原密钥" else "粘贴你的 API Key").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        card.add(key, 10)
        card.add(Ui.text(this, "在火山方舟开通支持图片理解的豆包模型，并创建同一项目下的 API Key。模型 ID 请复制控制台里可调用的值。", 13f, Ui.muted), 12)
        test = Ui.button(this, "保存并测试连接") { testConnection() }
        card.add(test, 22)
        card.add(Ui.button(this, "保存设置", false) { if (save()) { key.setText(""); toast("已保存。"); finish() } }, 8)
        status = Ui.text(this, "测试只发送内置模拟聊天图片，会产生一次模型调用，不会读取微信。", 13f, Ui.muted)
        body.add(card, 16)
        val connection = Ui.card(this)
        connection.add(Ui.section(this, "连接状态"))
        connection.add(status, 12)
        body.add(connection, 16)
        body.add(Ui.button(this, "删除已保存的密钥", false) {
            AlertDialog.Builder(this).setTitle("删除模型密钥？").setMessage("这会同时暂停助手。需要时可以重新填写。")
                .setNegativeButton("保留", null).setPositiveButton("删除") { _, _ ->
                    cancelTest(); settings.clearKey(); key.setText(""); key.hint = "粘贴你的 API Key"
                    ReplyAccessibilityService.refresh(); status.text = "密钥已删除，助手已暂停。"
                }.show()
        }, 18)
        body.add(Ui.button(this, "返回", false) { finish() }, 10)
    }
    private fun save(): Boolean = try {
        settings.save(model.text.toString().trim(), key.text.toString().trim())
        settings.usesManagedService = false
        ReplyAccessibilityService.refresh(); true
    } catch (_: Exception) { toast("保存失败。请检查模型 ID 和密钥，确保没有换行或空格。"); false }
    private fun testConnection() {
        if (gate.busy()) { cancelTest(); status.text = "测试已取消。"; return }
        if (!save()) return
        val token = gate.begin() ?: return
        key.setText("")
        status.text = "正在发送内置模拟截图，测试三条回复…"
        test.text = "取消测试"
        worker.execute {
            try {
                val provider = DoubaoProvider()
                val nextCall = provider.newCall(settings.modelConfig(), Ui.syntheticScreenshot())
                synchronized(this) { if (!gate.current(token)) { nextCall.cancel(); return@execute }; call = nextCall }
                val replies = provider.execute(nextCall)
                runOnUiThread {
                    if (gate.finish(token) && !isFinishing) {
                        test.text = "保存并测试连接"
                        status.text = getString(R.string.connection_ok, replies.joinToString("\n\n") { "${it.topic}：${it.text}" })
                    }
                }
            } catch (error: Exception) {
                val message = (error as? ReplyFailure)?.message ?: FailureKind.CONFIG.message
                runOnUiThread { if (gate.finish(token) && !isFinishing) { test.text = "保存并测试连接"; status.text = message } }
            }
        }
    }
    private fun cancelTest() { gate.cancel(); synchronized(this) { call?.cancel(); call = null }; if (::test.isInitialized) test.text = "保存并测试连接" }
    override fun onStop() {
        val wasTesting = gate.busy()
        cancelTest()
        if (wasTesting) status.text = "测试已取消，可重新测试。"
        super.onStop()
    }
    override fun onDestroy() { cancelTest(); worker.shutdownNow(); super.onDestroy() }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
}
