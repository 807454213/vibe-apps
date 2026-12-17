package local.reply.assistant

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** Small, resolution-independent interface icons, drawn with one consistent stroke. */
class GlyphDrawable(private val name: String, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.7f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    override fun draw(canvas: Canvas) {
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        fun line(vararg xy: Float) {
            val path = Path().apply { moveTo(xy[0], xy[1]); for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1]) }
            canvas.drawPath(path, paint)
        }
        when (name) {
            "person" -> { canvas.drawCircle(12f, 7.5f, 4f, paint); canvas.drawArc(RectF(4f, 13f, 20f, 29f), 180f, 180f, false, paint) }
            "grid" -> for (x in listOf(4f, 14f)) for (y in listOf(4f, 14f)) canvas.drawRoundRect(x, y, x + 6, y + 6, 1.5f, 1.5f, paint)
            "spark" -> line(12f, 3f, 14.5f, 9.5f, 21f, 12f, 14.5f, 14.5f, 12f, 21f, 9.5f, 14.5f, 3f, 12f, 9.5f, 9.5f, 12f, 3f)
            "shield" -> { line(12f, 3f, 20f, 6f, 19f, 14f, 16f, 19f, 12f, 22f, 8f, 19f, 5f, 14f, 4f, 6f, 12f, 3f); line(8f, 12f, 11f, 15f, 16f, 9f) }
            "chat", "brand" -> { canvas.drawRoundRect(3f, 4f, 21f, 17f, 5f, 5f, paint); line(7f, 17f, 6f, 21f, 12f, 17f); line(8f, 9f, 16f, 9f); line(8f, 12.5f, 13f, 12.5f) }
            "chevron" -> line(9f, 6f, 15f, 12f, 9f, 18f)
            "back" -> line(15f, 5f, 8f, 12f, 15f, 19f)
            "close" -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            "search" -> { canvas.drawCircle(10.5f, 10.5f, 6.5f, paint); line(15.5f, 15.5f, 21f, 21f) }
            "copy" -> { canvas.drawRoundRect(8f, 8f, 20f, 21f, 2f, 2f, paint); line(15f, 4f, 4f, 4f, 4f, 16f) }
            "sliders" -> { line(4f, 7f, 20f, 7f); line(4f, 17f, 20f, 17f); canvas.drawCircle(9f, 7f, 2.5f, paint); canvas.drawCircle(15f, 17f, 2.5f, paint) }
            "book" -> { line(12f, 6f, 7f, 4f, 3f, 5f, 3f, 20f, 7f, 19f, 12f, 21f, 17f, 19f, 21f, 20f, 21f, 5f, 17f, 4f, 12f, 6f, 12f, 21f) }
            "refresh" -> { canvas.drawArc(RectF(4f, 4f, 20f, 20f), 45f, 290f, false, paint); line(20f, 4f, 20f, 10f, 14f, 10f) }
            "check" -> line(5f, 12f, 10f, 17f, 20f, 6f)
        }
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
