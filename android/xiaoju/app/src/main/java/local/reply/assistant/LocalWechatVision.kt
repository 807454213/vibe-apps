package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.Executors

/** Window screenshots and OCR remain in phone memory and never enter DoubaoProvider. */
class LocalWechatVision(private val service: AccessibilityService, private val main: Handler, private val changed: () -> Unit) {
    companion object {
        private var runtimeInitialized = false
        @Synchronized private fun initializeRuntime(context: Context) {
            if (!runtimeInitialized) { MlKit.initialize(context.applicationContext); runtimeInitialized = true }
        }
    }
    private data class Target(val id: Int, val bounds: Box, val keyboardTop: Int?)
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var recognizer: TextRecognizer? = null
    private var target: Target? = null
    @Volatile private var generation = 0L
    private var busy = false
    @Volatile private var closed = false
    val engineInitialized: Boolean get() = recognizer != null
    @Volatile private var sampledAt = 0L
    @Volatile private var detected: DetectedChat? = null
    private var sampleStarted = 0L
    var lastScreenshotAt = 0L; private set
    // Only categorical diagnostics, never OCR text or screenshots.
    var state = "idle"; private set
    var composerFound = false; private set
    var headerLines = 0; private set
    var footerLines = 0; private set
    var headerHasOverlay = false; private set
    var headerShapes = emptyList<List<Int>>(); private set
    var geometry = emptyList<Int>(); private set
    private var blockUntil = 0L
    private val awaitingCapture = Runnable { if (!closed && target != null) changed() }
    fun available(): Boolean = service.getSystemService(PowerManager::class.java).isInteractive &&
        !service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    fun deferCapture(until: Long) { blockUntil = maxOf(blockUntil, until) }
    fun recent(key: String?) = key != null && detected?.contactKey == key && SystemClock.elapsedRealtime() - sampledAt < 1500
    /** A write needs a frame captured after the user tapped, not the periodic cached verdict. */
    fun verify(key: String?, result: (Boolean) -> Unit) {
        val expected = target
        val version = generation
        val started = SystemClock.elapsedRealtime()
        if (key == null || expected == null) { result(false); return }
        main.post(object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                if (closed || !available() || version != generation || target != expected || now - started > 4500) { result(false); return }
                if (sampleStarted >= started && sampledAt >= sampleStarted) { result(recent(key)); return }
                if (!busy && now >= blockUntil && now - lastScreenshotAt >= 450) capture(expected, version)
                main.postDelayed(this, 60)
            }
        })
    }
    fun observe(window: AccessibilityWindowInfo, bounds: Box, keyboardTop: Int?): DetectedChat? {
        if (closed) return null
        // Called by the controller only after foreground, enabled and consent checks.
        if (recognizer == null) {
            recognizer = try {
                initializeRuntime(service)
                TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            }
            catch (_: Exception) { state = "ocr_unavailable"; return null }
        }
        val next = Target(window.id, bounds, keyboardTop)
        if (target != next) {
            generation++; target = next; detected = null; sampledAt = 0; state = "waiting"
            main.removeCallbacks(awaitingCapture)
        }
        val now = SystemClock.elapsedRealtime()
        if (!closed && !busy) {
            val delay = RecognitionTiming.delay(now, lastScreenshotAt, blockUntil, sampledAt == 0L)
            main.removeCallbacks(awaitingCapture)
            if (delay == 0L) capture(next, generation)
            // Re-enter through the controller, so consent and current foreground are checked again.
            else if (sampledAt == 0L) main.postDelayed(awaitingCapture, delay)
        }
        return detected.takeIf { now - sampledAt < 7000 }
    }
    fun stop() {
        main.removeCallbacks(awaitingCapture)
        if (target != null) generation++
        target = null; detected = null; sampledAt = 0; state = "idle"
    }
    fun close() { if (closed) return; closed = true; stop(); recognizer?.close(); recognizer = null; executor.shutdown() }
    private fun capture(request: Target, token: Long) {
        busy = true; state = "capturing"; lastScreenshotAt = SystemClock.elapsedRealtime()
        try {
            service.takeScreenshotOfWindow(request.id, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    if (closed || token != generation || !available()) { result.hardwareBuffer.close(); complete(token, null, "discarded"); return }
                    val bitmap = try {
                        val wrapped = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        try { wrapped?.copy(Bitmap.Config.ARGB_8888, false) } finally { wrapped?.recycle() }
                    } catch (_: Exception) { null } finally { result.hardwareBuffer.close() }
                    if (bitmap == null) { complete(token, null, "capture_error"); return }
                    executor.execute { analyze(bitmap, request, token) }
                }
                override fun onFailure(errorCode: Int) { complete(token, null, "capture_error_$errorCode") }
            })
        } catch (_: Exception) { complete(token, null, "capture_error") }
    }
    private fun analyze(bitmap: Bitmap, request: Target, token: Long) {
        var sheet: Bitmap? = null
        try {
            val engine = recognizer
            if (closed || token != generation || engine == null) { complete(token, null, "discarded"); return }
            val scale = bitmap.height.toFloat() / request.bounds.height
            val density = service.resources.displayMetrics.density * scale
            val insets = service.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
            val status = ((insets.top - request.bounds.top).coerceAtLeast(0) * scale).toInt()
            val headerBottom = (status + 56 * density).toInt().coerceIn(1, bitmap.height)
            val keyboardY = request.keyboardTop?.let { ((it - request.bounds.top) * scale).toInt() }
            val footerBottom = (keyboardY ?: (bitmap.height - insets.bottom * scale).toInt()).coerceIn(headerBottom + 1, bitmap.height)
            val footerTop = (footerBottom - 64 * density).toInt().coerceAtLeast(headerBottom)
            val footerHeight = footerBottom - footerTop
            val pixels = IntArray(bitmap.width * footerHeight)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, footerTop, bitmap.width, footerHeight)
            val band = WechatVisualRules.composerBand(pixels, bitmap.width, footerHeight, density)
            pixels.fill(0)
            val sizes = listOf(bitmap.width, bitmap.height, request.bounds.width, request.bounds.height,
                (density * 100).toInt(), status, headerBottom, footerTop, footerBottom, band?.first ?: -1, band?.last ?: -1)
            main.post { if (token == generation) geometry = sizes }
            val headerHeight = headerBottom - status
            sheet = Bitmap.createBitmap(bitmap.width, headerHeight + footerHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet)
            canvas.drawColor(Color.WHITE)
            // Header and footer only. Message body is excluded from OCR.
            canvas.drawBitmap(bitmap, android.graphics.Rect((bitmap.width * .13).toInt(), status, (bitmap.width * .86).toInt(), headerBottom),
                android.graphics.Rect((bitmap.width * .13).toInt(), 0, (bitmap.width * .86).toInt(), headerHeight), null)
            canvas.drawBitmap(bitmap, android.graphics.Rect(0, footerTop, bitmap.width, footerBottom),
                android.graphics.Rect(0, headerHeight, bitmap.width, headerHeight + footerHeight), null)
            if (band != null) {
                // Mask input pixels before OCR, preserving only the composer shape signal.
                canvas.drawRect(0f, headerHeight.toFloat(), bitmap.width.toFloat(), (headerHeight + footerHeight).toFloat(),
                    Paint().apply { color = Color.WHITE })
            }
            val bodyTop = (headerBottom + 6 * density).toInt().coerceAtMost(bitmap.height)
            val bodyBottom = (if (band != null) footerTop + band.first - 8 * density else footerTop.toFloat()).toInt()
                .coerceIn(bodyTop, bitmap.height)
            // Tiny luminance summary, no body OCR, image persistence, or network request.
            val contentKey = ContentSignature.visual(bitmap.width, bodyBottom - bodyTop) { x, y ->
                val color = bitmap.getPixel(x, bodyTop + y)
                (Color.red(color) * 3 + Color.green(color) * 6 + Color.blue(color)) / 10
            }
            bitmap.recycle()
            val input = sheet
            if (closed || token != generation) { complete(token, null, "discarded"); return }
            val recognition = engine.process(InputImage.fromBitmap(input, 0))
            sheet = null
            recognition
                .addOnCompleteListener(service.mainExecutor) { task ->
                    try {
                        if (closed || token != generation) { complete(token, null, "discarded"); return@addOnCompleteListener }
                        if (!task.isSuccessful) { complete(token, null, "ocr_error"); return@addOnCompleteListener }
                        val lines = task.result.textBlocks.flatMap { it.lines }
                        val headerRows = lines.filter { (it.boundingBox?.centerY() ?: Int.MAX_VALUE) < headerHeight }
                        headerShapes = headerRows.mapNotNull { row -> row.boundingBox?.let { listOf(it.left, it.top, it.right, it.bottom) } }
                        val title = HeaderTitle.select(headerRows.mapNotNull { row -> row.boundingBox?.let {
                            HeaderTitle.Line(row.text, Box(it.left, it.top, it.right, it.bottom)) } })
                        val header = headerRows.map { it.text }
                        val footer = lines.filter { (it.boundingBox?.centerY() ?: -1) >= headerHeight }.map { it.text }
                        headerHasOverlay = header.any { it.contains("接话思路") || it.contains("AI 生成建议") || it.contains("确认本次截图") || it.contains("正在核对") }
                        val verdict = WechatVisualRules.classify(header, footer, band != null, primaryTitle = title)
                        val cropBottom = if (band != null) footerTop + band.first - (8 * density).toInt() else footerTop
                        val cropTop = headerBottom + (6 * density).toInt()
                        val crop = if (cropBottom - cropTop > 100) Box(request.bounds.left,
                            request.bounds.top + (cropTop / scale).toInt(), request.bounds.right,
                            request.bounds.top + (cropBottom / scale).toInt()) else null
                        val composer = band?.let { Box(request.bounds.left + (request.bounds.width * .20).toInt(),
                            request.bounds.top + ((footerTop + it.first) / scale).toInt(),
                            request.bounds.left + (request.bounds.width * .68).toInt(),
                            request.bounds.top + ((footerTop + it.last + 1) / scale).toInt()) }
                        val scene = if (verdict.chat) DetectedChat(crop, verdict.contactKey, "local_vision", composer, contentKey, lastScreenshotAt, verdict.kind) else null
                        main.post { if (token == generation) { composerFound = band != null; headerLines = headerRows.size; footerLines = footer.size } }
                        complete(token, scene, if (verdict.chat) "chat" else if (verdict.nonChat) "non_chat" else "uncertain")
                    } finally { input.recycle() }
                }
        } catch (_: Exception) { complete(token, null, "analysis_error") }
        finally { if (!bitmap.isRecycled) bitmap.recycle(); sheet?.recycle() }
    }
    private fun complete(token: Long, scene: DetectedChat?, nextState: String) {
        main.post {
            busy = false
            if (closed) return@post
            if (token != generation) { if (target != null) changed(); return@post }
            val different = detected?.contactKey != scene?.contactKey || (detected == null) != (scene == null)
            detected = scene; sampledAt = SystemClock.elapsedRealtime(); state = nextState
            sampleStarted = lastScreenshotAt
            if (different) changed()
        }
    }
}
