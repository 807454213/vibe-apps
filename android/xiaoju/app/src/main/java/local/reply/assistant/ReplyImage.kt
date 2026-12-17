package local.reply.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** Adds a trusted side key to the user-requested crop without covering any chat pixels. */
object ReplyImage {
    fun label(source: Bitmap, packageName: String?, kind: ChatKind = ChatKind.PRIVATE): Bitmap {
        if (!SpeakerGuide.sided(packageName)) return source
        val height = (source.width * .065f).toInt().coerceAtLeast(42)
        val result = Bitmap.createBitmap(source.width, source.height + height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.rgb(238, 241, 244))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 48, 55); textSize = height * .43f }
        val baseline = height / 2f - (paint.ascent() + paint.descent()) / 2
        canvas.drawText(when (kind) { ChatKind.GROUP -> "左侧 · 群成员发言"; ChatKind.UNKNOWN -> "左侧 · 他人发言"; else -> "左侧 · 对方发言" }, source.width * .035f, baseline, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("右侧 · 我已说过", source.width * .965f, baseline, paint)
        canvas.drawBitmap(source, 0f, height.toFloat(), null)
        return result
    }
}
