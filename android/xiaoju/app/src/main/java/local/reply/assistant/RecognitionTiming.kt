package local.reply.assistant

/** Screen transitions and idle recognition have different latency budgets. */
object RecognitionTiming {
    fun delay(now: Long, lastCapture: Long, blockedUntil: Long, needsFirstFrame: Boolean): Long =
        (maxOf(blockedUntil, lastCapture + if (needsFirstFrame) 450 else 1900) - now).coerceAtLeast(0)

    fun refreshAt(now: Long, pendingAt: Long, delay: Long): Long =
        if (pendingAt > 0) minOf(pendingAt, now + delay) else now + delay
}
