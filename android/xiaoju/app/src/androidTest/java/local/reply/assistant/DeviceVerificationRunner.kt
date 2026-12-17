package local.reply.assistant

import android.app.Activity
import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** On-device synthetic account flow. Refuses the real package, real model, or non-loopback URL. */
class DeviceVerificationRunner : Instrumentation() {
    private val result = Bundle()
    @Volatile private var stage = "scope"
        set(value) {
            field = value
            sendStatus(0, Bundle().apply { putString("qa_stage", value) })
        }
    private var activity: Activity? = null
    private lateinit var settings: AppSettings
    private val suffix = UUID.randomUUID().toString().replace("-", "").take(14)
    private val username = "device_qa_$suffix"
    private val oldPassword = "QaOld_$suffix"
    private val newPassword = "QaNew_$suffix"
    private val codePattern = Regex("[a-f0-9]{8}(?:-[a-f0-9]{8}){7}")

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        var success = false
        try {
            stage = "scope"
            check(targetContext.packageName == "local.reply.assistant.qa")
            check(!targetContext.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            check(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID == targetContext.packageName)
            check(BuildConfig.SERVICE_BASE_URL == "http://127.0.0.1:8765" && BuildConfig.WECHAT_APP_ID.isEmpty())
            stage = "settings_init"
            settings = AppSettings(targetContext)
            check(settings.usesManagedService && !settings.serviceConsent)
            stage = "foreground_entry"
            val automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(
                "am start -n local.reply.assistant.qa/local.reply.assistant.MainActivity"
            )).use { check(it.bufferedReader().readText().contains("Starting:")) }
            await { onUi { roots().isNotEmpty() } }
            stage = "launch_account"
            launch(AccountActivity::class.java)
            stage = "guest_consent"
            click("开始免费体验"); click("同意并继续")
            await { onUi { settings.serviceSession().accountJson.isNotBlank() } }
            val client = ManagedServiceClient(settings)
            val guest = client.account()
            check(guest.mock && guest.username == null && guest.trial == 10)
            result.putBoolean("fresh_guest_no_model_configuration", true)

            stage = "register_ui"
            click("保存试用账号")
            field(R.id.account_username, username); field(R.id.account_password, oldPassword)
            check(secureWindowContaining(R.id.account_password))
            result.putBoolean("credentials_dialog_secure", true)
            click("保存")
            val originalCode = awaitCode()
            check(secureCodeWindow(originalCode))
            result.putBoolean("registration_recovery_dialog_secure", true)
            click("关闭")
            val registered = client.account()
            check(registered.username == username && registered.trial == 10)

            stage = "synthetic_generation"
            val image = Ui.syntheticScreenshot()
            try {
                val provider = GenerationProvider(settings)
                check(provider.execute(provider.newCall(image, emptyList(), "other", ChatKind.UNKNOWN, "隔离真机验证：虚构内容", null)).size == 3)
            } finally { image.fill(0) }
            check(client.account().trial == 9)
            val oldToken = settings.serviceSession().token
            result.putBoolean("mock_generation_deducted_once", true)

            stage = "recover_ui"
            launch(RecoveryActivity::class.java)
            field(R.id.recovery_username, username); field(R.id.recovery_code_input, originalCode)
            field(R.id.recovery_password, newPassword); field(R.id.recovery_password_confirm, newPassword)
            click("重设密码并登录")
            val newCode = awaitCode()
            check(newCode != originalCode && secureCodeWindow(newCode))
            check(onUi { (findId(R.id.recovery_code_input) as EditText).text.isEmpty() })
            result.putBoolean("recovery_code_rotated_and_field_cleared", true)
            result.putBoolean("recovered_dialog_secure", true)

            stage = "clipboard_metadata"
            val clipboard = targetContext.getSystemService(ClipboardManager::class.java)
            // Do not read or replace a pre-existing clipboard belonging to the user.
            if (onUi { clipboard.hasPrimaryClip() }) {
                result.putBoolean("clipboard_skipped_existing_content", true)
            } else {
                click("复制恢复码")
                onUi {
                    val clip = clipboard.primaryClip ?: error("Missing synthetic clip")
                    check(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
                    check(clip.getItemAt(0).text?.toString() == newCode)
                    clipboard.clearPrimaryClip()
                }
                result.putBoolean("clipboard_sensitive_and_cleared", true)
            }
            click("关闭")

            stage = "session_and_balance"
            val restored = client.account()
            check(restored.id == registered.id && restored.username == username && restored.trial == 9)
            OkHttpClient().newCall(Request.Builder().url(BuildConfig.SERVICE_BASE_URL + "/v1/account")
                .header("Authorization", "Bearer $oldToken").build()).execute().use { check(it.code == 401) }
            check((runCatching { client.login(username, oldPassword) }.exceptionOrNull() as? ReplyFailure)?.kind == FailureKind.SERVICE_LOGIN)
            check(client.login(username, newPassword).trial == 9)
            check((runCatching { client.recover(username, originalCode, "Unused_$suffix") }.exceptionOrNull() as? ReplyFailure)?.kind == FailureKind.SERVICE_RECOVERY)
            check(client.account().trial == 9)
            result.putBoolean("old_session_password_code_invalid", true)
            result.putBoolean("new_login_preserves_original_account_and_nine_credits", true)
            stage = "delete_dialog_privacy"
            launch(AccountActivity::class.java)
            click("注销当前服务账号")
            check(onUi { roots().any { root ->
                children(root).filterIsInstance<EditText>().any { it.hint?.toString() == "请输入账号密码确认注销" } &&
                    ((root.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0
            } })
            result.putBoolean("delete_dialog_secure", true)
            click("取消")
            stage = "complete"
            success = true
        } catch (failure: Throwable) {
            result.putString("failed_stage", stage)
            result.putString("failure_type", failure.javaClass.simpleName)
        } finally {
            if (::settings.isInitialized && targetContext.packageName == "local.reply.assistant.qa") {
                try {
                    val client = ManagedServiceClient(settings)
                    var account = runCatching { client.account() }.getOrNull()
                    if (account?.username != username) {
                        account = runCatching { client.login(username, newPassword) }.getOrNull()
                            ?: runCatching { client.login(username, oldPassword) }.getOrNull()
                    }
                    if (account?.username == username && account.mock) {
                        runCatching { client.delete(newPassword) }.getOrElse { client.delete(oldPassword) }
                        result.putBoolean("synthetic_account_deleted", true)
                    }
                } catch (_: Throwable) { result.putBoolean("synthetic_account_deleted", false) }
                onUi { activity?.finish() }
            }
        }
        result.putString("status", if (success) "passed" else "failed")
        result.putString("scope", "isolated_qa_package_and_local_mock")
        finish(if (success) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    override fun callActivityOnCreate(activity: Activity, state: Bundle?) {
        if (activity.packageName == "local.reply.assistant.qa") activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.callActivityOnCreate(activity, state)
    }

    private fun launch(type: Class<out Activity>) {
        val previous = activity
        activity = startActivitySync(Intent(targetContext, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        onUi { previous?.finish() }
    }
    private fun <T> onUi(block: () -> T): T {
        val answer = AtomicReference<Result<T>>()
        runOnMainSync { answer.set(runCatching(block)) }
        return answer.get().getOrThrow()
    }
    private fun roots() = WindowInspector.getGlobalWindowViews().filter { it.isAttachedToWindow && it.isShown }
    private fun children(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(children(view.getChildAt(index)))
    }
    private fun findId(id: Int): View = roots().asReversed().firstNotNullOfOrNull { it.findViewById<View>(id) } ?: error("Missing field")
    private fun field(id: Int, value: String) = onUi { (findId(id) as EditText).setText(value) }
    private fun click(label: String) = await {
        onUi {
            var view: View? = roots().asReversed().asSequence().flatMap(::children)
                .filterIsInstance<TextView>().firstOrNull { it.text.toString() == label && it.isEnabled }
            while (view != null && !view.isClickable) view = view.parent as? View
            view?.takeIf { it.isEnabled }?.performClick() == true
        }
    }
    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            SystemClock.sleep(100)
        }
        error("Timed out in synthetic flow")
    }
    private fun awaitCode(): String {
        var code: String? = null
        await {
            code = onUi { roots().asReversed().asSequence().flatMap(::children).filterIsInstance<TextView>()
                .mapNotNull { codePattern.find(it.text.toString())?.value?.replace("-", "") }.firstOrNull() }
            code != null
        }
        return code!!
    }
    private fun secureCodeWindow(code: String) = onUi {
        roots().any { root -> children(root).filterIsInstance<TextView>().any {
            it.text.toString().replace("-", "").contains(code)
        } && ((root.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0 }
    }
    private fun secureWindowContaining(id: Int) = onUi {
        roots().any { root -> root.findViewById<View>(id) != null &&
            ((root.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0 }
    }
}
