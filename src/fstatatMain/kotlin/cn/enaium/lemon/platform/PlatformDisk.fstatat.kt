package cn.enaium.lemon.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.AT_SYMLINK_NOFOLLOW
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.closedir
import platform.posix.dirfd
import platform.posix.fstatat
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
        val dirFd = dirfd(dir)
        var fileBytes = 0L
        var fileCount = 0
        var lastFileName = ""
        val childDirs = ArrayList<String>()
        val stats = alloc<stat>()
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue
            val dType = entry.pointed.d_type.toInt()
            if (dType == DT_LNK) continue
            if (dType == DT_DIR) {
                childDirs.add(prefix + name)
                continue
            }
            if (dType != DT_UNKNOWN && dType != DT_REG) continue
            if (fstatat(dirFd, name, stats.ptr, AT_SYMLINK_NOFOLLOW) != 0) continue
            val type = stats.st_mode.toInt() and S_IFMT
            when (type) {
                S_IFDIR -> childDirs.add(prefix + name)
                S_IFREG -> {
                    val logical = stats.st_size.toLong().coerceAtLeast(0L)
                    val allocated = (stats.st_blocks.toLong() * 512L).coerceAtLeast(0L)
                    fileBytes += minOf(logical, allocated)
                    fileCount++
                    lastFileName = name
                }
            }
        }
        DiskDirSummary(
            fileBytes = fileBytes,
            fileCount = fileCount,
            lastFilePath = if (lastFileName.isEmpty()) "" else prefix + lastFileName,
            childDirs = childDirs,
        )
    } finally {
        closedir(dir)
    }
}
