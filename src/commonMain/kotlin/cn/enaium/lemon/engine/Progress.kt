package cn.enaium.lemon.engine

import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

data class ProgressInfo(
    val progress: Float?,
    val label: String,
    val path: String = "",
    val detail: String = "",
) {
    companion object {
        val Idle = ProgressInfo(progress = null, label = "")
    }
}

/** Throttles progress callbacks so fast directory walks don't flood UI state. */
@OptIn(ExperimentalTime::class)
class ProgressReporter(
    private val onProgress: (ProgressInfo) -> Unit,
    private val minIntervalMs: Long = 80L,
) {
    private val start = TimeSource.Monotonic.markNow()
    private var lastEmitMs = 0L
    private var lastPath = ""

    fun report(
        progress: Float?,
        label: String,
        path: String = "",
        detail: String = "",
        force: Boolean = false,
    ) {
        val now = start.elapsedNow().inWholeMilliseconds
        if (!force && now - lastEmitMs < minIntervalMs) return
        lastEmitMs = now
        if (path.isNotEmpty()) lastPath = path
        onProgress(ProgressInfo(progress, label, lastPath, detail))
    }
}
