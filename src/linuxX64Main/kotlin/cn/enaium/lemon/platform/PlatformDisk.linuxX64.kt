package cn.enaium.lemon.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.closedir
import platform.posix.lstat
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.stat

private const val DT_UNKNOWN = 0
private const val DT_DIR = 4
private const val DT_REG = 8
private const val DT_LNK = 10

@OptIn(ExperimentalForeignApi::class)
actual fun scanDirectoryForDisk(path: String): DiskDirSummary? = memScoped {
    val dir = opendir(path) ?: return null
    val prefix = if (path.endsWith("/")) path else "$path/"
    try {
        var fileBytes = 0L
        var fileCount = 0
        var lastFile = ""
        val childDirs = ArrayList<String>()
        val stats = alloc<stat>()
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue
            val fullPath = prefix + name
            val dType = entry.pointed.d_type.toInt()
            if (dType == DT_LNK) continue
            if (dType == DT_DIR) {
                childDirs.add(fullPath)
                continue
            }
            if (dType != DT_UNKNOWN && dType != DT_REG) continue
            if (lstat(fullPath, stats.ptr) != 0) continue
            val type = stats.st_mode.toInt() and S_IFMT
            when (type) {
                S_IFDIR -> childDirs.add(fullPath)
                S_IFREG -> {
                    val logical = stats.st_size.toLong().coerceAtLeast(0L)
                    val allocated = (stats.st_blocks.toLong() * 512L).coerceAtLeast(0L)
                    fileBytes += minOf(logical, allocated)
                    fileCount++
                    lastFile = fullPath
                }
            }
        }
        DiskDirSummary(
            fileBytes = fileBytes,
            fileCount = fileCount,
            lastFilePath = lastFile,
            childDirs = childDirs,
        )
    } finally {
        closedir(dir)
    }
}
