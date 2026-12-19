package cn.enaium.lemon.util

import cn.enaium.lemon.engine.FileOps
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.documentsDir
import io.github.vinceglb.filekit.downloadsDir
import io.github.vinceglb.filekit.path
import io.github.vinceglb.filekit.picturesDir

data class QuickDir(val label: String, val path: String)

fun quickDirectories(home: String): List<QuickDir> {
    val normalizedHome = FileOps.normalizePath(home)
    fun resolve(block: () -> String, fallback: String): String =
        runCatching { FileOps.normalizePath(block()) }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
    return listOf(
        QuickDir("主目录", normalizedHome),
        QuickDir("下载", resolve({ FileKit.downloadsDir.path }, "$normalizedHome/Downloads")),
        QuickDir("文档", resolve({ FileKit.documentsDir.path }, "$normalizedHome/Documents")),
        QuickDir("图片", resolve({ FileKit.picturesDir.path }, "$normalizedHome/Pictures")),
    )
}
