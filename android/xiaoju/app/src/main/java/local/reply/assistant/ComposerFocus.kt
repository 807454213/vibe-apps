package local.reply.assistant

/** A tap may only target the measured inner part of WeChat's text composer. */
object ComposerFocus {
    data class Point(val x: Float, val y: Float)
    fun point(app: ChatApp, scene: DetectedChat?, window: Box, keyboardTop: Int?, density: Float): Point? {
        if (app != ChatApp.WECHAT || keyboardTop != null || scene?.method != "local_vision" || scene.contactKey.isNullOrBlank()) return null
        val area = scene.composer ?: return null
        val crop = scene.crop ?: return null
        if (!window.contains(area) || !window.contains(crop) || area.top < crop.bottom ||
            area.top < window.top + window.height * .5 || area.height < 18 * density || area.height > 80 * density ||
            area.left < window.left + window.width * .15 || area.right > window.left + window.width * .72 ||
            area.width < window.width * .25) return null
        return Point((area.left + area.right) / 2f, (area.top + area.bottom) / 2f)
    }
}
