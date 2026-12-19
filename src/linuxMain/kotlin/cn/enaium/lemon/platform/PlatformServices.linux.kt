package cn.enaium.lemon.platform

import kotlinx.cinterop.*
import platform.posix.dlsym
import platform.posix.fgets
import platform.posix.pclose
import platform.posix.popen

@OptIn(ExperimentalForeignApi::class)
actual fun diskUsage(path: String): DiskUsage? {
    if (path.isBlank()) return null
    val escaped = path.replace("'", "'\\''")
    val stream = popen("df -Pk -- '$escaped' 2>/dev/null", "r") ?: return null
    try {
        return memScoped {
            val line = allocArray<ByteVar>(1024)
            var header = true
            while (fgets(line, 1024, stream) != null) {
                val text = line.toKString().trim()
                if (header) {
                    header = false
                    continue
                }
                if (text.isEmpty()) continue
                val parts = text.split(Regex("\\s+"))
                if (parts.size < 4) continue
                val totalBlocks = parts[1].toLongOrNull() ?: continue
                val availableBlocks = parts[3].toLongOrNull() ?: continue
                val total = totalBlocks * 1024L
                if (total <= 0L) continue
                val free = availableBlocks * 1024L
                return@memScoped DiskUsage(totalBytes = total, freeBytes = free.coerceIn(0L, total))
            }
            null
        }
    } finally {
        pclose(stream)
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun resizeAppWindow(width: Int, height: Int): Boolean {
    val focusSymbol = dlsym(null, "SDL_GetKeyboardFocus") ?: return false
    val resizeSymbol = dlsym(null, "SDL_SetWindowSize") ?: return false
    val getFocus = focusSymbol.reinterpret<CFunction<() -> COpaquePointer?>>()
    val setSize = resizeSymbol.reinterpret<CFunction<(COpaquePointer?, Int, Int) -> Unit>>()
    val window = getFocus() ?: return false
    setSize(window, width, height)
    return true
}
