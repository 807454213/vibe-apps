package local.reply.assistant

import android.content.Context
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import org.json.JSONObject
import java.io.File

/** DUMP-protected debug fixture: generated sample only; never a device screenshot. */
object BetaOcrProbe {
    fun run(context: Context, finished: () -> Unit) {
        val report = JSONObject().put("createdAtMillis", System.currentTimeMillis())
        fun complete(state: String) {
            report.put("state", state)
            try { File(context.cacheDir, "ocr-fixture.json").writeText(report.toString()) } finally { finished() }
        }
        val settings = AppSettings(context)
        if (!settings.consent || !settings.localVisionConsent) { complete("requires_existing_consent"); return }
        try {
            val runtime = LocalWechatVision.Companion
            runtime.javaClass.getDeclaredMethod("initializeRuntime", Context::class.java).apply { isAccessible = true }.invoke(runtime, context)
            val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            val bytes = Ui.syntheticScreenshot()
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            bytes.fill(0)
            try {
                recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener(context.mainExecutor) { task ->
                    try {
                        report.put("recognizedSyntheticPhrase", task.isSuccessful && task.result.text.contains("周末"))
                        complete(if (task.isSuccessful) "completed" else "recognition_failed")
                    } finally { bitmap.recycle(); recognizer.close() }
                }
            } catch (_: Exception) { bitmap.recycle(); recognizer.close(); complete("process_failed") }
        } catch (_: Exception) { complete("initialization_failed") }
    }
}
