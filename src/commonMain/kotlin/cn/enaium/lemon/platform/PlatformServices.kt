package cn.enaium.lemon.platform

import cn.enaium.compencil.thorvg.HarfBuzzTextEngine

enum class LemonPlatform(val displayName: String) {
    MacOS("macOS"),
    Linux("Linux"),
    Windows("Windows"),
}

data class DiskUsage(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
}

data class PathStat(
    val isDirectory: Boolean,
    val isRegularFile: Boolean,
    val isSymbolicLink: Boolean,
    val size: Long,
)

data class DirEntryInfo(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val isRegularFile: Boolean,
    val isSymbolicLink: Boolean,
    val size: Long,
    /** Physical/allocated bytes used on disk (sparse/compressed safe). Defaults to logical size. */
    val diskSize: Long = size,
)

/** Single lstat/GetFileAttributesEx call used by the hot scanning paths. */
expect fun statPath(path: String): PathStat?

/** One opendir/readdir or FindFirstFile pass with metadata for every child. */
expect fun listDirectoryEntries(path: String): List<DirEntryInfo>?

/**
 * Disk-analysis fast path: one directory pass that accumulates regular-file
 * bytes without allocating a DirEntryInfo per file, and returns only child
 * directories that still need to be traversed.
 */
data class DiskDirSummary(
    val fileBytes: Long,
    val fileCount: Int,
    val lastFilePath: String,
    val childDirs: List<String>,
)

expect fun scanDirectoryForDisk(path: String): DiskDirSummary?

expect fun currentPlatform(): LemonPlatform

expect fun currentArch(): String

expect fun homeDirectory(): String

expect fun tempDirectory(): String

expect fun userName(): String

expect fun cpuCount(): Int

expect fun diskUsage(path: String): DiskUsage?

expect fun isSymbolicLinkPath(path: String): Boolean

/** Moves one path to the platform recycle bin/trash without permanent deletion. */
expect fun movePathToTrash(path: String): Boolean

/** Resizes the host application window if the platform exposes a way to do so. */
expect fun resizeAppWindow(width: Int, height: Int): Boolean

/** Loads the platform text engine with CJK-capable system fonts when available. */
expect fun loadPlatformTextEngine(): HarfBuzzTextEngine?
