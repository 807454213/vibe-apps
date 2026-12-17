package local.reply.assistant

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.content.res.ColorStateList
import android.graphics.Color
import android.widget.ImageView
import android.widget.Switch
import android.widget.EditText
import android.widget.LinearLayout
import local.reply.assistant.Ui.add

/** Explicit per-application opt-in. No all-app background recognition. */
class AppManagementActivity : Activity() {
    private lateinit var settings: AppSettings
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings(this)
        val screen = Ui.screen(this, "应用管理", "选好需要的应用，其余时间，把安静留给你。")
        val notice = Ui.card(this).apply { background = Ui.shape(Ui.soft, 20, context = context) }
        notice.add(Ui.text(this, "只在你选中的应用里出现", 15f, Ui.orange, true))
        notice.add(Ui.text(this, "开关即时保存。微信、QQ 支持聊天页识别，其他应用提供手动入口。", 13f, Ui.muted), 8)
        screen.add(notice, 18)
        val search = Ui.field(this, "搜索应用名称").apply {
            val glyph = GlyphDrawable("search", Ui.muted).apply { setBounds(0, 0, Ui.dp(context, 19), Ui.dp(context, 19)) }
            setCompoundDrawables(glyph, null, null, null); compoundDrawablePadding = Ui.dp(context, 10)
        }
        screen.add(search, 16)
        val count = Ui.text(this, "", 13f, Ui.muted)
        screen.add(count, 12)
        val list = Ui.card(this).apply { setPadding(0, 0, 0, 0); clipToOutline = true }
        screen.add(list, 8)
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val excluded = setOf(packageName, "android", "com.android.systemui", "com.android.settings", "com.miui.home")
        val apps = packageManager.queryIntentActivities(launch, PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.packageName }.distinct().filter { it !in excluded }
            .map { name ->
                val label = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, PackageManager.ApplicationInfoFlags.of(0))).toString() }
                    catch (_: Exception) { name }
                ChatApp(name, label)
            }.sortedWith(compareBy<ChatApp>({ it.packageName !in settings.enabledChatPackages }, { it.label }))
        fun render(query: String) {
            list.removeAllViews()
            count.text = "已启用 ${settings.enabledChatPackages.size} 个应用"
            val visible = apps.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
            if (visible.isEmpty()) list.add(Ui.text(this, "没有找到匹配的应用。", 14f, Ui.muted), 16)
            visible.forEachIndexed { index, app ->
                if (index > 0) list.addView(Ui.divider(this))
                val row = Ui.row(this).apply {
                    minimumHeight = Ui.dp(context, 86)
                    setPadding(Ui.dp(context, 16), Ui.dp(context, 16), Ui.dp(context, 16), Ui.dp(context, 16))
                    background = Ui.ripple(context)
                }
                val appIcon = ImageView(this).apply {
                    try { setImageDrawable(packageManager.getApplicationIcon(app.packageName)) } catch (_: Exception) { setImageDrawable(GlyphDrawable("chat", Ui.orange)) }
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                row.addView(appIcon, LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)))
                val label = Ui.column(this).apply {
                    add(Ui.text(context, app.label, 16f, bold = true))
                    add(Ui.text(context, if (ChatApp.fromPackage(app.packageName) != null) "已适配 · 聊天页识别" else "通用 · 手动入口", 12f, Ui.muted), 6)
                }
                row.addView(label, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@AppManagementActivity, 13); rightMargin = Ui.dp(this@AppManagementActivity, 8) })
                val toggle = Switch(this).apply {
                    showText = false; minimumHeight = Ui.dp(context, 48); minimumWidth = Ui.dp(context, 48)
                    thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Ui.orange, Color.WHITE))
                    trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Ui.orange, Color.rgb(215, 223, 214)))
                    isChecked = app.packageName in settings.enabledChatPackages
                    contentDescription = "${app.label}小句开关"
                    setOnCheckedChangeListener { _, checked ->
                        val selected = settings.enabledChatPackages.toMutableSet()
                        if (checked) selected.add(app.packageName) else selected.remove(app.packageName)
                        settings.enabledChatPackages = selected
                        count.text = "已启用 ${selected.size} 个应用"
                        ReplyAccessibilityService.refresh()
                    }
                }
                row.addView(toggle)
                row.setOnClickListener { toggle.toggle() }
                list.add(row)
            }
        }
        render("")
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { render(s?.toString().orEmpty().trim()) }
            override fun afterTextChanged(s: Editable?) { }
        })
    }
}
