package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.SeekBar
import local.reply.assistant.Ui.add
import kotlin.math.abs

class ReplyOverlay(
    private val service: AccessibilityService,
    private val settings: AppSettings,
    private val onGenerate: () -> Unit,
    private val onClose: () -> Unit,
    private val onChoose: (ReplySuggestion) -> Unit,
    private val onCopy: (ReplySuggestion) -> Unit,
    private val onDismissBubble: () -> Unit,
    private val onRefine: () -> Unit
) {
    // This API-34+ app uses framework Activities and widgets, not AppCompat tinting.
    @android.annotation.SuppressLint("AppCompatCustomView")
    private class BubbleView(context: android.content.Context) : TextView(context) {
        override fun performClick(): Boolean { super.performClick(); return true }
    }
    private val manager = service.getSystemService(WindowManager::class.java)
    private var bubble: TextView? = null
    private var panel: LinearLayout? = null
    private var body: LinearLayout? = null
    private var headerTitle: TextView? = null
    private var headerHandle: View? = null
    private var headerGenerate: TextView? = null
    private var headerRefine: TextView? = null
    private var dropTarget: TextView? = null
    private var prompt: LinearLayout? = null
    private var promptInput: EditText? = null
    private var candidateMode = false
    private val candidateBodies = ArrayList<Pair<ScrollView, TextView>>()
    private var changeNotice: LinearLayout? = null
    private var noticePending = false
    private var noticeDismissed = false
    private var noticeIdentity = false
    private var upperPanel = true
    private var bubbleAnimator: ValueAnimator? = null
    private var keyboardTop: Int? = null
    private var maximumFraction = .58f
    val isPanelVisible get() = panel != null
    val isEditingPrompt get() = prompt != null
    private fun dimensions() = manager.currentWindowMetrics.bounds
    private fun area(fraction: Float) = KeyboardLayout.area(dimensions().height(),
        manager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top,
        keyboardTop, service.resources.displayMetrics.density, fraction)
    private fun upperArea() = CandidateLayout.area(dimensions().height(),
        manager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top,
        keyboardTop, service.resources.displayMetrics.density)
    private fun position(params: WindowManager.LayoutParams) {
        params.gravity = if (upperPanel) Gravity.TOP else Gravity.BOTTOM
        params.y = if (upperPanel) upperArea().y else area(maximumFraction).bottomOffset
    }
    fun updateKeyboard() {
        val top = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { Rect().also(it::getBoundsInScreen).top }
        if (top == keyboardTop) return
        keyboardTop = top
        bubble?.let { view ->
            val params = view.layoutParams as WindowManager.LayoutParams
            params.y = (dimensions().height() * settings.bubbleY).toInt().coerceAtMost(bubbleMaximumY(params.height))
            update(view, params)
        }
        panel?.let { root ->
            val params = root.layoutParams as WindowManager.LayoutParams
            position(params); params.height = WindowManager.LayoutParams.WRAP_CONTENT
            root.getChildAt(1).layoutParams = LinearLayout.LayoutParams(-1, -2)
            update(root, params); limitHeight(maximumFraction)
        }
    }
    private fun bubbleMaximumY(size: Int): Int {
        val status = manager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val bottom = area(.58f).keyboardTop ?: (dimensions().height() - Ui.dp(service, 32))
        return (bottom - status - size - Ui.dp(service, 12)).coerceAtLeast(Ui.dp(service, 36))
    }
    fun showBubble() {
        if (bubble != null || panel != null) return
        updateKeyboard()
        val screen = dimensions()
        val size = Ui.dp(service, 48)
        val width = if (settings.bubbleAutoHide) Ui.dp(service, 26) else size
        val params = WindowManager.LayoutParams(width, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (settings.bubbleRight) screen.width() - width else 0
            y = (screen.height() * settings.bubbleY).toInt().coerceAtMost(bubbleMaximumY(size))
        }
        val view = BubbleView(service).apply {
            text = if (settings.bubbleAutoHide) { if (settings.bubbleRight) "‹" else "›" } else "AI"
            textSize = if (settings.bubbleAutoHide) 25f else 17f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER; contentDescription = "小句，点击获取接话建议，拖动可调整位置"
            background = Ui.shape(Color.rgb(104, 110, 116), 24, 0x44FFFFFF, service)
            elevation = Ui.dp(service, 2).toFloat()
        }
        var downX = 0f; var downY = 0f; var originalX = 0; var originalY = 0; var moved = false
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        fun dock(compact: Boolean) {
            if (bubble !== view) return
            bubbleAnimator?.cancel()
            val fromX = params.x; val fromWidth = params.width
            val width = if (compact) Ui.dp(service, 26) else size
            val x = if (settings.bubbleRight) screen.width() - width else 0
            view.text = if (compact) { if (settings.bubbleRight) "‹" else "›" } else "AI"
            view.textSize = if (compact) 25f else 17f
            bubbleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 180
                addUpdateListener {
                    val f = it.animatedValue as Float
                    params.x = (fromX + (x - fromX) * f).toInt()
                    params.width = (fromWidth + (width - fromWidth) * f).toInt()
                    update(view, params)
                }
                start()
            }
        }
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bubbleAnimator?.cancel()
                    downX = event.rawX; downY = event.rawY; originalX = params.x; originalY = params.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX; val dy = event.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true; params.width = size; view.text = "AI"; view.textSize = 17f
                        showDropTarget()
                    }
                    if (!moved) return@setOnTouchListener true
                    params.x = (originalX + dx.toInt()).coerceIn(0, (screen.width() - size).coerceAtLeast(0))
                    params.y = (originalY + dy.toInt()).coerceIn(Ui.dp(service, 36), bubbleMaximumY(size))
                    update(view, params)
                    updateDropTarget(event.rawX, event.rawY); true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        val dismiss = overDropTarget(event.rawX, event.rawY)
                        hideDropTarget()
                        if (dismiss) { onDismissBubble(); return@setOnTouchListener true }
                        settings.bubbleRight = params.x + size / 2 > screen.width() / 2
                        settings.bubbleY = params.y.toFloat() / screen.height()
                        dock(settings.bubbleAutoHide)
                    } else view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { hideDropTarget(); dock(settings.bubbleAutoHide); true }
                else -> false
            }
        }
        view.setOnClickListener { onGenerate() }
        bubble = view
        try { manager.addView(view, params) } catch (_: Exception) { bubble = null }
    }
    fun hideBubble() {
        hideDropTarget()
        bubble?.let { remove(it) }
        bubbleAnimator?.cancel(); bubbleAnimator = null; bubble = null
    }
    fun hidePanel() {
        hidePrompt()
        panel?.let { remove(it) }; panel = null; body = null; headerTitle = null; changeNotice = null
        headerHandle = null; headerGenerate = null; headerRefine = null; candidateMode = false; candidateBodies.clear()
    }
    fun hideAll() { hideBubble(); hidePanel() }
    private fun update(view: View, params: WindowManager.LayoutParams) {
        try { manager.updateViewLayout(view, params) } catch (_: IllegalArgumentException) { }
    }
    private fun remove(view: View) { try { manager.removeViewImmediate(view) } catch (_: IllegalArgumentException) { } }
    private fun showDropTarget() {
        if (dropTarget != null) return
        val screen = dimensions()
        val insets = manager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val width = Ui.dp(service, 176); val height = Ui.dp(service, 64)
        val view = Ui.text(service, "拖到这里关闭悬浮球", 13f).apply {
            gravity = Gravity.CENTER; contentDescription = "拖到这里关闭悬浮球"
            background = Ui.shape(0xFFF0F1F2.toInt(), 32, Ui.line, service)
        }
        val params = WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; x = (screen.width() - width) / 2
            y = ((keyboardTop ?: (screen.height() - insets.bottom)) - insets.top - height - Ui.dp(service, 24)).coerceAtLeast(Ui.dp(service, 36))
        }
        try { manager.addView(view, params); dropTarget = view } catch (_: Exception) { dropTarget = null }
    }
    private fun overDropTarget(x: Float, y: Float): Boolean {
        val view = dropTarget ?: return false
        val at = IntArray(2).also(view::getLocationOnScreen)
        val margin = Ui.dp(service, 12)
        return BubbleDismiss.contains(Box(at[0] - margin, at[1] - margin, at[0] + view.width + margin, at[1] + view.height + margin), x, y)
    }
    private fun updateDropTarget(x: Float, y: Float) {
        val over = overDropTarget(x, y)
        dropTarget?.apply {
            text = if (over) "松手关闭" else "拖到这里关闭悬浮球"
            setTextColor(if (over) Color.WHITE else Ui.ink)
            background = Ui.shape(if (over) 0xFFC35C54.toInt() else 0xFFF0F1F2.toInt(), 32, context = service)
        }
    }
    private fun hideDropTarget() { dropTarget?.let(::remove); dropTarget = null }
    fun showPrompt(initial: String, apply: (String) -> Unit, cancel: () -> Unit) {
        hidePrompt()
        val root = Ui.column(service).apply {
            background = Ui.shape(Color.WHITE, 22, Ui.line, service)
            setPadding(Ui.dp(service, 16), Ui.dp(service, 16), Ui.dp(service, 16), Ui.dp(service, 12))
        }
        root.add(Ui.text(service, "这次想怎么接", 18f, bold = true))
        root.add(Ui.text(service, "仅用于当前会话，提交后发送给模型；关闭候选后清除。", 12f, Ui.muted), 8)
        val input = Ui.field(service, "调整方向输入框").apply {
            hint = "例如：对方是新同事，轻松一点但别太热情；不要替我做承诺。"
            setSingleLine(false); minLines = 3; maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(Refinement.LIMIT))
            setText(initial); setSelection(length())
        }
        root.add(input, 12)
        val actions = Ui.row(service)
        actions.addView(Ui.button(service, "取消调整", false) { hidePrompt(); cancel() }, LinearLayout.LayoutParams(0, Ui.dp(service, 44), 1f))
        actions.addView(Ui.button(service, "应用调整") { val value = input.text.toString(); hidePrompt(); apply(value) }, LinearLayout.LayoutParams(0, Ui.dp(service, 44), 1f))
        root.add(actions, 10)
        val params = WindowManager.LayoutParams(dimensions().width() - Ui.dp(service, 32), -2,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = Ui.dp(service, 16)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        manager.addView(root, params); prompt = root; promptInput = input
        root.post {
            if (prompt !== root) return@post
            input.requestFocus()
            service.getSystemService(InputMethodManager::class.java).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    private fun hidePrompt() {
        val input = promptInput
        val ime = service.getSystemService(InputMethodManager::class.java)
        if (input != null && ime.isActive(input)) ime.hideSoftInputFromWindow(input.windowToken, 0)
        prompt?.let(::remove); prompt = null; promptInput = null
        input?.setText("")
    }
    private fun ensurePanel(): LinearLayout {
        body?.let { return it }
        updateKeyboard()
        hideBubble()
        val root = Ui.column(service).apply {
            background = Ui.shape(Color.WHITE, 28, Ui.line, service)
            elevation = Ui.dp(service, 18).toFloat()
            setPadding(Ui.dp(service, 20), Ui.dp(service, 8), Ui.dp(service, 20), Ui.dp(service, 22))
        }
        val heading = Ui.column(service)
        val handle = View(service).apply { background = Ui.shape(Color.rgb(220, 225, 218), 3, context = service) }
        headerHandle = handle
        heading.addView(handle, LinearLayout.LayoutParams(Ui.dp(service, 34), Ui.dp(service, 4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = Ui.dp(service, 2); bottomMargin = Ui.dp(service, 12) })
        val header = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(Ui.icon(service, "spark", Ui.orange, 22), LinearLayout.LayoutParams(Ui.dp(service, 22), Ui.dp(service, 22)).apply { rightMargin = Ui.dp(service, 9) })
        headerTitle = Ui.text(service, "给你三个接话思路", 19f, bold = true)
        header.addView(headerTitle, LinearLayout.LayoutParams(0, -2, 1f))
        headerRefine = Ui.button(service, "调整方向", false) { onRefine() }.apply {
            textSize = 12f; minHeight = 0; minimumHeight = 0
            setPadding(Ui.dp(service, 4), 0, Ui.dp(service, 4), 0); visibility = View.GONE
        }
        header.addView(headerRefine, LinearLayout.LayoutParams(Ui.dp(service, 64), Ui.dp(service, 44)))
        headerGenerate = Ui.button(service, "换一批", false) { onGenerate() }.apply {
            textSize = 12f; minHeight = 0; minimumHeight = 0
            setPadding(Ui.dp(service, 6), 0, Ui.dp(service, 6), 0); visibility = View.GONE
        }
        header.addView(headerGenerate, LinearLayout.LayoutParams(Ui.dp(service, 64), Ui.dp(service, 44)))
        val close = Ui.icon(service, "close", Ui.muted, 44).apply {
            setPadding(Ui.dp(service, 12), Ui.dp(service, 12), Ui.dp(service, 12), Ui.dp(service, 12))
            background = Ui.ripple(service, Ui.background, 16)
            contentDescription = "关闭推荐并取消请求"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; setOnClickListener { onClose() }
        }
        header.addView(close, LinearLayout.LayoutParams(Ui.dp(service, 44), Ui.dp(service, 44)))
        heading.add(header)
        changeNotice = Ui.row(service).apply {
            background = Ui.shape(0xFFFFF5E8.toInt(), 12, context = service)
            setPadding(Ui.dp(service, 8), Ui.dp(service, 4), Ui.dp(service, 8), Ui.dp(service, 4))
            addView(Ui.text(service, "聊天有更新", 12f, Ui.ink), LinearLayout.LayoutParams(0, -2, 1f))
            fun action(label: String, width: Int, click: () -> Unit) {
                val button = Ui.button(service, label, false, click).apply {
                    textSize = 12f; minHeight = 0; minimumHeight = 0
                    setPadding(Ui.dp(service, 4), 0, Ui.dp(service, 4), 0)
                }
                addView(button, LinearLayout.LayoutParams(Ui.dp(service, width), Ui.dp(service, 36)))
            }
            action("重新生成", 72) { onGenerate() }
            action("暂时保留", 72) { noticeDismissed = true; renderNotice() }
        }
        heading.add(changeNotice!!, 4); renderNotice(); root.add(heading)
        val scroll = ScrollView(service)
        val content = Ui.column(service)
        scroll.addView(content)
        root.add(scroll, 8)
        panel = root; body = content
        val params = WindowManager.LayoutParams(-1, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT).apply {
                width = dimensions().width(); position(this)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
        try { manager.addView(root, params) }
        catch (_: Exception) { panel = null; body = null; throw ReplyFailure(FailureKind.CAPTURE) }
        return content
    }
    private fun clean(upper: Boolean = true): LinearLayout {
        candidateMode = false; candidateBodies.clear()
        upperPanel = upper; maximumFraction = .58f
        return ensurePanel().apply {
            removeAllViews()
            headerTitle?.text = "给你三个接话思路"
            headerTitle?.textSize = 19f; headerHandle?.visibility = View.VISIBLE; headerGenerate?.visibility = View.GONE; headerRefine?.visibility = View.GONE
            panel?.let { root ->
                root.setPadding(Ui.dp(service, 20), Ui.dp(service, 8), Ui.dp(service, 20), Ui.dp(service, 22))
                val params = root.layoutParams as WindowManager.LayoutParams
                position(params); params.height = WindowManager.LayoutParams.WRAP_CONTENT; update(root, params)
                root.getChildAt(1).layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(service, 8) }
            }
        }
    }
    fun contextChanged(identityChanged: Boolean = false) {
        noticePending = true; noticeDismissed = false; noticeIdentity = identityChanged; renderNotice()
    }
    fun contextReconfirmed() { noticeIdentity = false; renderNotice() }
    fun clearNotice() { noticePending = false; noticeDismissed = false; noticeIdentity = false; renderNotice() }
    private fun renderNotice() {
        (changeNotice?.getChildAt(0) as? TextView)?.text = if (noticeIdentity)
            "会话待核对" else "聊天有更新"
        changeNotice?.contentDescription = if (noticeIdentity) "当前会话暂未核对，建议已保留。重新生成后可继续填入。"
            else "聊天内容有更新，当前建议仍保留。要重新生成吗？"
        changeNotice?.visibility = if (noticePending && !noticeDismissed) View.VISIBLE else View.GONE
        if (panel != null) limitHeight(maximumFraction)
    }
    fun loading() {
        clean().apply {
            val loading = Ui.row(service).apply { setPadding(0, Ui.dp(service, 18), 0, Ui.dp(service, 18)) }
            val progress = android.widget.ProgressBar(service).apply { indeterminateTintList = ColorStateList.valueOf(Ui.orange) }
            loading.addView(progress, LinearLayout.LayoutParams(Ui.dp(service, 26), Ui.dp(service, 26)))
            loading.addView(Ui.text(service, "正在想三个合适的接法…", 16f), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(service, 14) })
            add(loading)
            add(Ui.text(service, "只参考本次画面，点右上角可随时取消。", 12f, Ui.muted), 4)
        }
        limitHeight()
    }
    fun status(title: String, detail: String) {
        clean().apply { add(Ui.text(service, title, 16f), 12); add(Ui.text(service, detail, 12f, Ui.muted), 12) }
        limitHeight()
    }
    fun replies(replies: List<ReplySuggestion>) {
        clean().apply {
            candidateMode = true
            headerHandle?.visibility = View.GONE; headerGenerate?.visibility = View.VISIBLE; headerRefine?.visibility = View.VISIBLE
            headerTitle?.text = "AI 生成建议"; headerTitle?.textSize = 17f
            panel?.setPadding(Ui.dp(service, 16), Ui.dp(service, 6), Ui.dp(service, 16), Ui.dp(service, 8))
            replies.forEachIndexed { index, reply ->
                val fill = !settings.compatibilityMode || settings.directFill
                val card = Ui.suggestion(service, reply, index, { onChoose(reply) }, { onCopy(reply) }, fill, compact = true).apply {
                    contentDescription = "${reply.topic}：${reply.text}。${if (fill) "点选填入，长按复制" else "点选复制"}。"
                }
                val words = card.getChildAt(1) as ScrollView
                candidateBodies.add(words to (words.getChildAt(0) as TextView))
                add(card, if (index == 0) 0 else 6)
            }
        }
        limitHeight()
    }
    fun error(message: String, retryLabel: String = "重新读取并生成", onKeep: (() -> Unit)? = null) {
        clean().apply {
            add(Ui.text(service, message, 15f), 8)
            add(Ui.button(service, retryLabel) { onGenerate() }, 18)
            if (onKeep != null) add(Ui.button(service, "保留原候选", false, onKeep), 10)
        }
        limitHeight()
    }
    fun confirmDraft(onReplace: () -> Unit, onKeep: () -> Unit) {
        clean().apply {
            add(Ui.text(service, "输入框已有草稿", 18f, bold = true), 8)
            add(Ui.text(service, "要用这条建议替换吗？保留草稿将返回候选列表。", 14f, Ui.muted), 10)
            add(Ui.button(service, "替换草稿") { onReplace() }, 18)
            add(Ui.button(service, "保留草稿", false) { onKeep() }, 10)
        }
        limitHeight()
    }
    fun copyFallback(reply: ReplySuggestion, onBack: () -> Unit) {
        clean().apply {
            add(Ui.text(service, FailureKind.FILL.message, 15f), 8)
            add(Ui.text(service, reply.text, 16f), 16)
            add(Ui.button(service, "复制这条回复") { onCopy(reply) }, 16)
            add(Ui.button(service, "返回候选", false) { onBack() }, 10)
        }
        limitHeight()
    }
    fun preview(bitmap: Bitmap, initial: Box, onConfirm: (Box) -> Unit, onSettings: () -> Unit) {
        val content = clean(upper = false)
        headerTitle?.text = "确认本次截图选区"
        val image = ScreenshotSelectionView(service, bitmap).apply { selection = initial }
        content.add(Ui.text(service, "请确认当前是你要回复的文字聊天。只上传橙框内区域；请排除标题、草稿和键盘。", 13f, Ui.muted))
        val imageHeight = if (area(.92f).keyboardTop != null) (area(.92f).maximum * .33f).toInt().coerceAtLeast(Ui.dp(service, 90)) else Ui.dp(service, 250)
        content.addView(image, LinearLayout.LayoutParams(-1, imageHeight).apply { topMargin = Ui.dp(service, 8) })
        content.add(Ui.text(service, "点预览放大／还原，放大后可拖动查看。", 12f, Ui.muted), 4)
        val topLabel = Ui.text(service, "选区上边界", 13f)
        val bottomLabel = Ui.text(service, "选区下边界", 13f)
        val first = SeekBar(service).apply { max = 1000; progress = (initial.top * 1000f / bitmap.height).toInt(); contentDescription = "选区上边界" }
        val last = SeekBar(service).apply { max = 1000; progress = (initial.bottom * 1000f / bitmap.height).toInt(); contentDescription = "选区下边界" }
        for (slider in listOf(first, last)) {
            slider.progressTintList = ColorStateList.valueOf(Ui.orange)
            slider.thumbTintList = ColorStateList.valueOf(Ui.orange)
            slider.progressBackgroundTintList = ColorStateList.valueOf(Ui.line)
        }
        val gap = kotlin.math.ceil(100000.0 / bitmap.height).toInt().coerceAtLeast(1)
        var updating = false
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) { }
            override fun onStopTrackingTouch(seekBar: SeekBar) { }
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (updating) return
                updating = true
                if (seekBar === first) first.progress = progress.coerceAtMost((last.progress - gap).coerceAtLeast(0))
                else last.progress = progress.coerceAtLeast((first.progress + gap).coerceAtMost(1000))
                image.selection = CompatibilityCrop.selected(bitmap.width, bitmap.height, first.progress / 1000f, last.progress / 1000f)
                topLabel.text = "选区上边界 · ${first.progress / 10}%"
                bottomLabel.text = "选区下边界 · ${last.progress / 10}%"
                updating = false
            }
        }
        first.setOnSeekBarChangeListener(listener); last.setOnSeekBarChangeListener(listener)
        content.add(topLabel, 8); content.add(first); content.add(bottomLabel, 4); content.add(last)
        content.add(Ui.button(service, "确认选区并生成") { onConfirm(image.selection) }, 12)
        if (!settings.configured) {
            content.add(Ui.text(service, "尚未配置模型。当前预览只在本机显示，不会上传。", 12f, Ui.muted), 8)
            content.add(Ui.button(service, "模型设置", false) { onSettings() }, 8)
        }
        limitHeight(.92f)
    }
    private fun limitHeight(fraction: Float = .58f) {
        maximumFraction = fraction
        val root = panel ?: return
        root.post {
            if (panel !== root) return@post
            val maximum = if (upperPanel) upperArea().maximum else area(fraction).maximum
            if (candidateMode && candidateBodies.size == 3) { fitCandidates(root, maximum); return@post }
            if (root.height > maximum) {
                val params = root.layoutParams as WindowManager.LayoutParams
                params.height = maximum; update(root, params)
                val scroll = root.getChildAt(1)
                scroll.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = Ui.dp(service, 8) }
            }
        }
    }
    private fun fitCandidates(root: LinearLayout, maximum: Int) {
        val viewport = root.getChildAt(1)
        viewport.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(service, 4) }
        candidateBodies.forEach { (scroll, words) ->
            scroll.layoutParams = scroll.layoutParams.apply { height = WindowManager.LayoutParams.WRAP_CONTENT }
            words.textSize = 15f
        }
        fun measure() = root.measure(View.MeasureSpec.makeMeasureSpec(dimensions().width(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        measure()
        if (root.measuredHeight > maximum) {
            candidateBodies.forEach { (_, words) -> words.textSize = 14f }
            measure()
        }
        if (root.measuredHeight > maximum) {
            val natural = candidateBodies.map { it.first.measuredHeight }
            var remaining = (maximum - root.measuredHeight + natural.sum()).coerceAtLeast(0)
            val pending = natural.indices.toMutableList()
            val heights = IntArray(natural.size)
            while (pending.isNotEmpty()) {
                val share = remaining / pending.size
                val short = pending.filter { natural[it] <= share }
                if (short.isEmpty()) {
                    pending.forEachIndexed { index, card -> heights[card] = share + if (index < remaining % pending.size) 1 else 0 }
                    break
                }
                short.forEach { card -> heights[card] = natural[card]; remaining -= natural[card]; pending.remove(card) }
            }
            candidateBodies.forEachIndexed { index, (scroll, _) -> scroll.layoutParams = scroll.layoutParams.apply { height = heights[index] } }
            measure()
        }
        val params = root.layoutParams as WindowManager.LayoutParams
        params.height = root.measuredHeight.coerceAtMost(maximum).coerceAtLeast(1)
        update(root, params)
    }
}
