package local.reply.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

class ScreenshotSelectionView(context: Context, private val bitmap: Bitmap) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var moved = false
    var selection: Box = Box(0, 0, bitmap.width, bitmap.height)
        set(value) { field = value; invalidate() }
    init { isClickable = true; contentDescription = "截图选区预览，点按放大或还原，放大后可拖动查看；用下方滑块调整选区；此时还未上传" }
    override fun performClick(): Boolean {
        super.performClick(); zoom = if (zoom == 1f) 3f else 1f; offsetX = 0f; offsetY = 0f; invalidate(); return true
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; startX = event.x; startY = event.y; moved = false; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX; val dy = event.y - downY
                if (abs(event.x - startX) + abs(event.y - startY) > ViewConfiguration.get(context).scaledTouchSlop) moved = true
                if (zoom > 1f) {
                    val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height) * zoom
                    val maximumX = ((bitmap.width * scale - width) / 2).coerceAtLeast(0f)
                    val maximumY = ((bitmap.height * scale - height) / 2).coerceAtLeast(0f)
                    offsetX = (offsetX + dx).coerceIn(-maximumX, maximumX)
                    offsetY = (offsetY + dy).coerceIn(-maximumY, maximumY)
                    invalidate()
                }
                downX = event.x; downY = event.y
            }
            MotionEvent.ACTION_UP -> { parent.requestDisallowInterceptTouchEvent(false); if (!moved) performClick() }
            MotionEvent.ACTION_CANCEL -> parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bitmap.isRecycled) return
        val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height) * zoom
        val left = (width - bitmap.width * scale) / 2 + offsetX
        val top = (height - bitmap.height * scale) / 2 + offsetY
        val right = left + bitmap.width * scale
        val bottom = top + bitmap.height * scale
        paint.color = Color.WHITE; paint.style = Paint.Style.FILL
        destination.set(left, top, right, bottom)
        canvas.drawBitmap(bitmap, null, destination, paint)
        paint.color = Color.argb(170, 0, 0, 0)
        val start = top + selection.top * scale
        val end = top + selection.bottom * scale
        canvas.drawRect(left, top, right, start, paint)
        canvas.drawRect(left, end, right, bottom, paint)
        paint.color = Ui.orange; paint.style = Paint.Style.STROKE; paint.strokeWidth = Ui.dp(context, 2).toFloat()
        canvas.drawRect(left, start, right, end, paint)
        paint.style = Paint.Style.FILL
    }
}
