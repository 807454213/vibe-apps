package local.reply.assistant

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream

object Ui {
    val orange = Color.rgb(196, 78, 43)
    val ink = Color.rgb(34, 42, 39)
    val muted = Color.rgb(113, 124, 118)
    val background = Color.rgb(247, 248, 245)
    val soft = Color.rgb(255, 240, 230)
    val line = Color.rgb(232, 236, 230)
    val green = Color.rgb(50, 116, 87)
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun shape(color: Int = Color.WHITE, radius: Int = 22, stroke: Int? = null, context: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(context, radius).toFloat()
            if (stroke != null) setStroke(dp(context, 1), stroke)
        }
    fun gradient(context: Context, start: Int = Color.rgb(255, 243, 232), end: Int = Color.rgb(255, 230, 213), radius: Int = 26) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start, end)).apply { cornerRadius = dp(context, radius).toFloat() }
    fun ripple(context: Context, color: Int = Color.WHITE, radius: Int = 20) =
        RippleDrawable(ColorStateList.valueOf(0x12222A27), shape(color, radius, context = context), shape(radius = radius, context = context))
    fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun text(context: Context, value: String, size: Float = 15f, color: Int = ink, bold: Boolean = false) =
        TextView(context).apply {
            text = value; textSize = size; setTextColor(color); includeFontPadding = false
            setLineSpacing(dp(context, 4).toFloat(), 1f)
            typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        }
    fun LinearLayout.add(view: View, margin: Int = 0) {
        addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, margin) })
    }
    fun icon(context: Context, name: String, color: Int = orange, size: Int = 22) = ImageView(context).apply {
        setImageDrawable(GlyphDrawable(name, color)); layoutParams = LinearLayout.LayoutParams(dp(context, size), dp(context, size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun screen(activity: Activity, title: String, subtitle: String): LinearLayout {
        val root = column(activity).apply { setBackgroundColor(Ui.background) }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
        val toolbar = row(activity).apply { setPadding(dp(context, 20), dp(context, 10), dp(context, 20), dp(context, 10)); minimumHeight = dp(context, 64) }
        if (activity is MainActivity) {
            val mark = icon(activity, "brand", Color.WHITE, 38).apply { background = gradient(activity, orange, Color.rgb(223, 126, 83), 13); setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8)) }
            toolbar.addView(mark)
            toolbar.addView(text(activity, title, 21f, bold = true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(activity, 10) })
            toolbar.addView(pill(activity, "你的接话搭子", false))
        } else {
            val back = icon(activity, "back", ink, 44).apply { setPadding(dp(context, 11), dp(context, 11), dp(context, 11), dp(context, 11)); background = ripple(context, Ui.background, 16); contentDescription = "返回"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; setOnClickListener { activity.finish() } }
            toolbar.addView(back)
            toolbar.addView(text(activity, title, 21f, bold = true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(activity, 6) })
        }
        root.add(toolbar)
        val scroll = ScrollView(activity).apply { isFillViewport = true; clipToPadding = false; isVerticalScrollBarEnabled = false }
        val content = column(activity).apply { setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 28)) }
        if (subtitle.isNotBlank()) content.add(text(activity, subtitle, 13f, muted), 2)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        activity.setContentView(root)
        activity.window.insetsController?.setSystemBarsAppearance(
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        root.requestApplyInsets()
        return content
    }
    fun card(context: Context) = column(context).apply {
        background = shape(stroke = line, context = context)
        setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
    }
    fun section(context: Context, title: String, detail: String? = null): LinearLayout = row(context).apply {
        addView(text(context, title, 15f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        if (detail != null) addView(text(context, detail, 12f, muted))
    }
    fun pill(context: Context, value: String, good: Boolean = true): TextView = text(context, value, 11f, if (good) green else muted, true).apply {
        background = shape(if (good) Color.rgb(233, 245, 236) else Color.rgb(237, 240, 234), 20, context = context)
        setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
    }
    fun button(context: Context, value: String, primary: Boolean = true, action: () -> Unit): Button =
        Button(context).apply {
            text = value; contentDescription = value; isAllCaps = false; textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minHeight = dp(context, 50); minimumHeight = dp(context, 50); stateListAnimator = null
            setTextColor(if (primary) Color.WHITE else ink)
            background = ripple(context, if (primary) orange else Color.WHITE, 16)
            setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            setOnClickListener { action() }
        }
    fun field(context: Context, label: String) = EditText(context).apply {
        hint = label; contentDescription = label; textSize = 15f; setTextColor(ink); setHintTextColor(muted)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Color.WHITE, 15, orange, context))
            addState(intArrayOf(), shape(Color.rgb(249, 250, 247), 15, line, context))
        }
        setPadding(dp(context, 15), dp(context, 15), dp(context, 15), dp(context, 15))
        setSingleLine(true); minimumHeight = dp(context, 54)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }
    fun nav(context: Context, title: String, detail: String, glyph: String, action: () -> Unit): LinearLayout = row(context).apply {
        minimumHeight = dp(context, 80); background = ripple(context)
        setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
        val mark = icon(context, glyph, orange, 42).apply { background = shape(soft, 14, context = context); setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10)) }
        addView(mark)
        val copy = column(context).apply { add(text(context, title, 16f, bold = true)); add(text(context, detail, 12f, muted), 5) }
        addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(context, 13); rightMargin = dp(context, 8) })
        addView(icon(context, "chevron", muted, 18))
        contentDescription = "$title，$detail"; isFocusable = true; setOnClickListener { action() }
    }
    fun divider(context: Context) = View(context).apply { setBackgroundColor(line); layoutParams = LinearLayout.LayoutParams(-1, dp(context, 1)) }
    fun suggestion(context: Context, reply: ReplySuggestion, index: Int, onChoose: () -> Unit, onCopy: () -> Unit,
                   fill: Boolean = false, compact: Boolean = false): LinearLayout = card(context).apply {
        background = RippleDrawable(ColorStateList.valueOf(0x12C44E2B), shape(Color.rgb(255, 252, 248), 20, line, context), shape(radius = 20, context = context))
        if (compact) setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 4))
        val heading = row(context)
        heading.addView(text(context, "0${index + 1}", if (compact) 11f else 12f, orange, true).apply {
            background = shape(soft, 8, context = context)
            setPadding(dp(context, 7), dp(context, if (compact) 1 else 4), dp(context, 7), dp(context, if (compact) 1 else 4))
        })
        heading.addView(text(context, reply.topic, if (compact) 12f else 13f, orange, true), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(context, 8) })
        heading.addView(icon(context, if (fill) "check" else "copy", muted, 17))
        add(heading)
        if (compact) {
            val words = text(context, reply.text, 15f).apply {
                setLineSpacing(dp(context, 1).toFloat(), 1f)
                setOnClickListener { onChoose() }; setOnLongClickListener { onCopy(); true }
            }
            // Normally wraps all text. Only unusually long content scrolls inside its own card.
            add(ScrollView(context).apply { addView(words); tag = "replyBody" }, 4)
        } else add(text(context, reply.text, 16f), 11)
        tag = "候选${index + 1}"
        contentDescription = "${reply.topic}，${reply.text}，点选使用，长按复制"
        setOnClickListener { onChoose() }; setOnLongClickListener { onCopy(); true }
    }
    fun sampleReplies() = listOf(
        ReplySuggestion("放慢节奏", "那就找个安静的地方散散步，别安排太满。"),
        ReplySuggestion("聊聊去处", "想放空一下的话，公园或者河边都挺合适，你更想去哪种？"),
        ReplySuggestion("周末放空", "这周末的任务就定为：给自己充充电，行程别太努力。")
    )
    fun syntheticScreenshot(): ByteArray {
        val bitmap = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(242, 242, 242))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val bubbles = listOf(Triple(false, 120f, "周末想出去走走"), Triple(false, 190f, "有什么轻松点的地方吗？"),
            Triple(true, 370f, "想去户外还是室内呀？"), Triple(false, 610f, "户外吧，最近有点累"), Triple(false, 680f, "想找个地方放空一下"))
        bubbles.forEach { (mine, y, line) ->
            val left = if (mine) 300f else 60f
            paint.color = if (mine) Color.rgb(169, 232, 119) else Color.WHITE
            canvas.drawRoundRect(left, y, left + 540, y + 64, 12f, 12f, paint)
            paint.color = Color.rgb(28, 28, 28); paint.textSize = 32f
            canvas.drawText(line, left + 20, y + 43, paint)
        }
        return ByteArrayOutputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, stream)
            bitmap.recycle(); stream.toByteArray()
        }
    }
}
