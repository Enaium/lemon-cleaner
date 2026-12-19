package cn.enaium.lemon.platform

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.S_IFDIR
import platform.posix.S_IFLNK
import platform.posix.S_IFREG
import platform.posix.S_IFMT
import platform.posix._SC_NPROCESSORS_ONLN
import platform.posix.getenv
import platform.posix.getpwuid
import platform.posix.getuid
import platform.posix.closedir
import platform.posix.lstat
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.stat
import platform.posix.sysconf

@OptIn(ExperimentalNativeApi::class)
actual fun currentPlatform(): LemonPlatform = when (Platform.osFamily) {
    OsFamily.MACOSX -> LemonPlatform.MacOS
    else -> LemonPlatform.Linux
}

@OptIn(ExperimentalNativeApi::class)
actual fun currentArch(): String {
    val raw = Platform.cpuArchitecture.name.lowercase()
    return when (Platform.osFamily) {
        OsFamily.LINUX -> when (raw) {
            "arm64" -> "aarch64"
            "x64" -> "x86_64"
            "arm32" -> "armv7"
            else -> raw
        }
        else -> raw
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun passwdHome(): String? = getpwuid(getuid())?.pointed?.pw_dir?.toKString()?.takeIf { it.isNotBlank() }

@OptIn(ExperimentalForeignApi::class)
private fun passwdName(): String? = getpwuid(getuid())?.pointed?.pw_name?.toKString()?.takeIf { it.isNotBlank() }

@OptIn(ExperimentalForeignApi::class)
actual fun homeDirectory(): String =
    getenv("HOME")?.toKString()?.takeIf { it.isNotBlank() } ?: passwdHome() ?: "/"

@OptIn(ExperimentalForeignApi::class)
actual fun tempDirectory(): String =
    (getenv("TMPDIR") ?: getenv("TMP") ?: getenv("TEMP"))
        ?.toKString()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: "/tmp"

@OptIn(ExperimentalForeignApi::class)
actual fun userName(): String =
    getenv("USER")?.toKString()?.takeIf { it.isNotBlank() }
        ?: getenv("LOGNAME")?.toKString()?.takeIf { it.isNotBlank() }
        ?: passwdName()
        ?: "user"

actual fun cpuCount(): Int = sysconf(_SC_NPROCESSORS_ONLN).toInt().coerceAtLeast(1)

@OptIn(ExperimentalForeignApi::class)
actual fun statPath(path: String): PathStat? = memScoped {
    val stats = alloc<stat>()
    if (lstat(path, stats.ptr) != 0) return null
    val type = stats.st_mode.toInt() and S_IFMT
    val isLink = type == S_IFLNK
    val isDir = type == S_IFDIR
    val isRegular = type == S_IFREG
    PathStat(
        isDirectory = isDir,
        isRegularFile = isRegular,
        isSymbolicLink = isLink,
        size = if (isRegular) stats.st_size.toLong() else 0L,
    )
}

@OptIn(ExperimentalForeignApi::class)
actual fun isSymbolicLinkPath(path: String): Boolean = statPath(path)?.isSymbolicLink == true

actual fun movePathToTrash(path: String): Boolean = false

private const val DT_UNKNOWN = 0
private const val DT_DIR = 4
private const val DT_REG = 8
private const val DT_LNK = 10

@OptIn(ExperimentalForeignApi::class)
actual fun listDirectoryEntries(path: String): List<DirEntryInfo>? = memScoped {
    val dir = opendir(path) ?: return null
    try {
        val results = ArrayList<DirEntryInfo>()
        val stats = alloc<stat>()
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue
            val fullPath = if (path.endsWith("/")) path + name else "$path/$name"
            when (entry.pointed.d_type.toInt()) {
                DT_DIR -> {
                    results.add(DirEntryInfo(name, fullPath, isDirectory = true, isRegularFile = false, isSymbolicLink = false, size = 0L))
                    continue
                }
                DT_LNK -> {
                    results.add(DirEntryInfo(name, fullPath, isDirectory = false, isRegularFile = false, isSymbolicLink = true, size = 0L))
                    continue
                }
            }
            if (lstat(fullPath, stats.ptr) != 0) continue
            val type = stats.st_mode.toInt() and S_IFMT
            val isLink = type == S_IFLNK
            val isDir = type == S_IFDIR
            val isRegular = type == S_IFREG
            results.add(
                DirEntryInfo(
                    name = name,
                    path = fullPath,
                    isDirectory = isDir,
                    isRegularFile = isRegular,
                    isSymbolicLink = isLink,
                    size = if (isRegular) stats.st_size.toLong() else 0L,
                    diskSize = if (isRegular) {
                        val logical = stats.st_size.toLong().coerceAtLeast(0L)
                        val allocated = (stats.st_blocks.toLong() * 512L).coerceAtLeast(0L)
                        minOf(logical, allocated)
                    } else 0L,
                ),
            )
        }
        results
    } finally {
        closedir(dir)
    }
}
