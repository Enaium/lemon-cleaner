package cn.enaium.lemon.util

import kotlin.math.roundToInt

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    if (unit == 0) return "${bytes} B"
    val scaled = (value * 10.0).roundToInt()
    val whole = scaled / 10
    val fraction = scaled % 10
    return if (fraction == 0) "$whole ${units[unit]}" else "$whole.$fraction ${units[unit]}"
}

fun formatPercent(ratio: Float): String {
    val clamped = ratio.coerceIn(0f, 1f)
    return "${(clamped * 1000f).roundToInt() / 10}%"
}


fun middleEllipsis(value: String, maxLength: Int = 64): String {
    if (value.length <= maxLength || maxLength < 5) return value
    val head = (maxLength - 1) / 2
    val tail = maxLength - 1 - head
    return value.take(head) + "…" + value.takeLast(tail)
}
