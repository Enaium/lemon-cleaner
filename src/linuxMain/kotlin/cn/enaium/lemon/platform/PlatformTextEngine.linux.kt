package cn.enaium.lemon.platform

import cn.enaium.compencil.thorvg.HarfBuzzTextEngine
import cn.enaium.compencil.thorvg.loadDesktopTextEngine
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import platform.posix.fgets
import platform.posix.pclose
import platform.posix.popen

private val linuxCjkFontCandidates = listOf(
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/google-noto-sans-cjk-fonts/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJKsc-Regular.otf",
    "/usr/share/fonts/google-droid-sans-fonts/DroidSansFallbackFull.ttf",
    "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
    "/usr/share/fonts/wenquanyi/wqy-zenhei/wqy-zenhei.ttc",
    "/usr/share/fonts/google-noto-sans-cjk-vf-fonts/NotoSansCJK-VF.ttc",
)

private val linuxLatinFontCandidates = listOf(
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans.ttf",
    "/usr/share/fonts/TTF/DejaVuSans.ttf",
    "/usr/share/fonts/google-droid-sans-fonts/DroidSans.ttf",
    "/usr/share/fonts/truetype/droid/DroidSans.ttf",
    "/usr/share/fonts/truetype/liberation2/LiberationSans-Regular.ttf",
)

private val linuxColorEmojiPaths = listOf(
    "/usr/share/fonts/truetype/noto/NotoColorEmoji.ttf",
    "/usr/share/fonts/noto/NotoColorEmoji.ttf",
    "/usr/share/fonts/truetype/noto-emoji/NotoColorEmoji.ttf",
    "/usr/share/fonts/google-noto-color-emoji-fonts/NotoColorEmoji.ttf",
)

@OptIn(ExperimentalForeignApi::class)
private fun fontconfigMatch(pattern: String): String? {
    val escaped = pattern.replace("'", "'\\''")
    val stream = popen("fc-match -f '%{file}\\n' '$escaped' 2>/dev/null", "r") ?: return null
    try {
        return memScoped {
            val line = allocArray<ByteVar>(1024)
            if (fgets(line, 1024, stream) == null) {
                null
            } else {
                line.toKString().trim().takeIf { it.startsWith("/") }
            }
        }
    } finally {
        pclose(stream)
    }
}

private fun readFontBytes(path: String): ByteArray? = runCatching {
    val file = Path(path)
    if (!SystemFileSystem.exists(file)) return@runCatching null
    SystemFileSystem.source(file).buffered().use { it.readByteArray() }.takeIf { it.isNotEmpty() }
}.getOrNull()

private fun firstReadableFont(candidates: List<String>, excludePath: String? = null): Pair<String, ByteArray>? {
    for (path in candidates) {
        if (path == excludePath) continue
        val bytes = readFontBytes(path) ?: continue
        return path to bytes
    }
    return null
}

actual fun loadPlatformTextEngine(): HarfBuzzTextEngine? {
    val cjkCandidates = LinkedHashSet<String>()
    cjkCandidates.addAll(linuxCjkFontCandidates)
    fontconfigMatch("sans-serif:lang=zh-cn")?.let { cjkCandidates.add(it) }
    fontconfigMatch("sans-serif:lang=zh")?.let { cjkCandidates.add(it) }

    val latinCandidates = LinkedHashSet<String>()
    latinCandidates.addAll(linuxLatinFontCandidates)
    fontconfigMatch("sans-serif:lang=en")?.let { latinCandidates.add(it) }
    fontconfigMatch("sans-serif")?.let { latinCandidates.add(it) }

    val primary = firstReadableFont(cjkCandidates.toList()) ?: return loadDesktopTextEngine()
    val fallbacks = ArrayList<ByteArray>()
    firstReadableFont(latinCandidates.toList(), excludePath = primary.first)?.let { fallbacks.add(it.second) }
    val colorFont = linuxColorEmojiPaths.firstOrNull { SystemFileSystem.exists(Path(it)) }
    return runCatching {
        HarfBuzzTextEngine(primary.second, fallbacks, colorFontPath = colorFont)
    }.getOrNull() ?: loadDesktopTextEngine()
}
