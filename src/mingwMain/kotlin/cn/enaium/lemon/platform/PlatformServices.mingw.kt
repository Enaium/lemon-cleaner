package cn.enaium.lemon.platform

import cn.enaium.compencil.thorvg.HarfBuzzTextEngine
import cn.enaium.compencil.thorvg.loadDesktopTextEngine

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_REPARSE_POINT
import platform.windows.FindClose
import platform.windows.CoInitializeEx
import platform.windows.CoUninitialize
import platform.windows.FindFirstFileA
import platform.windows.FindNextFileA
import platform.windows.FindWindowA
import platform.windows.AdjustWindowRectEx
import platform.windows.GetWindowRect
import platform.windows.SystemParametersInfoA
import platform.windows.GetSystemMetrics
import platform.windows.RECT
import platform.windows.GetDC
import platform.windows.GetDeviceCaps
import platform.windows.ReleaseDC
import platform.windows.GetDiskFreeSpaceExA
import platform.windows.GetCompressedFileSizeA
import platform.windows.GetLastError
import platform.windows.SetWindowPos
import platform.windows.SHFILEOPSTRUCTA
import platform.windows.SHFileOperationA
import platform.windows.GetEnvironmentVariableA
import platform.windows.GetFileAttributesA
import platform.windows.GetFileAttributesExA
import platform.windows.GetSystemInfo
import platform.windows.INVALID_FILE_ATTRIBUTES
import platform.windows.SYSTEM_INFO
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.WIN32_FILE_ATTRIBUTE_DATA
import platform.windows.WIN32_FIND_DATAA

actual fun currentPlatform(): LemonPlatform = LemonPlatform.Windows

@OptIn(ExperimentalNativeApi::class)
actual fun currentArch(): String = Platform.cpuArchitecture.name.lowercase()

@OptIn(ExperimentalForeignApi::class)
private fun env(name: String): String? = memScoped {
    val needed = GetEnvironmentVariableA(name, null, 0u)
    if (needed == 0u) return null
    val buffer = allocArray<ByteVar>(needed.toInt())
    val written = GetEnvironmentVariableA(name, buffer, needed)
    if (written == 0u) null else buffer.toKString().takeIf { it.isNotBlank() }
}

actual fun homeDirectory(): String =
    env("USERPROFILE") ?: env("HOME") ?: "C:/"

actual fun tempDirectory(): String =
    (env("TEMP") ?: env("TMP") ?: "C:/Windows/Temp").trimEnd('/', '\\')

actual fun userName(): String = env("USERNAME") ?: env("USER") ?: "user"

@OptIn(ExperimentalForeignApi::class)
actual fun cpuCount(): Int = memScoped {
    val info = alloc<SYSTEM_INFO>()
    GetSystemInfo(info.ptr)
    info.dwNumberOfProcessors.toInt().coerceAtLeast(1)
}

@OptIn(ExperimentalForeignApi::class)
actual fun diskUsage(path: String): DiskUsage? = memScoped {
    val freeAvailable = alloc<ULongVar>()
    val total = alloc<ULongVar>()
    val totalFree = alloc<ULongVar>()
    val ok = GetDiskFreeSpaceExA(
        path,
        freeAvailable.ptr.reinterpret(),
        total.ptr.reinterpret(),
        totalFree.ptr.reinterpret(),
    )
    if (ok == 0) return null
    val totalBytes = total.value.toLong()
    if (totalBytes <= 0L) null else DiskUsage(
        totalBytes = totalBytes,
        freeBytes = freeAvailable.value.toLong(),
    )
}

@OptIn(ExperimentalForeignApi::class)
actual fun isSymbolicLinkPath(path: String): Boolean {
    val attributes = GetFileAttributesA(path)
    if (attributes == INVALID_FILE_ATTRIBUTES) return false
    return (attributes.toUInt() and FILE_ATTRIBUTE_REPARSE_POINT.toUInt()) != 0u
}

@OptIn(ExperimentalForeignApi::class)
actual fun movePathToTrash(path: String): Boolean = memScoped {
    val windowsPath = path.replace('/', '\\')
    val source = (windowsPath + "\u0000\u0000").encodeToByteArray()
    val operation = alloc<SHFILEOPSTRUCTA>()
    operation.hwnd = null
    operation.wFunc = 3u // FO_DELETE
    operation.pTo = null
    operation.fFlags = (0x0040u or 0x0010u).toUShort() // FOF_ALLOWUNDO | FOF_NOCONFIRMATION
    operation.fAnyOperationsAborted = 0
    operation.hNameMappings = null
    operation.lpszProgressTitle = null
    val comResult = CoInitializeEx(null, 0x2u)
    try {
        source.usePinned { pinned ->
            operation.pFrom = pinned.addressOf(0).reinterpret()
            SHFileOperationA(operation.ptr) == 0
        }
    } finally {
        if (comResult == 0 || comResult == 1) CoUninitialize()
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun statPath(path: String): PathStat? = memScoped {
    val data = alloc<WIN32_FILE_ATTRIBUTE_DATA>()
    if (GetFileAttributesExA(path, platform.windows._GET_FILEEX_INFO_LEVELS.GetFileExInfoStandard, data.ptr) == 0) return null
    val attrs = data.dwFileAttributes.toUInt()
    val isDirectory = (attrs and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
    val isLink = (attrs and FILE_ATTRIBUTE_REPARSE_POINT.toUInt()) != 0u
    val size = (data.nFileSizeHigh.toLong() shl 32) or (data.nFileSizeLow.toLong() and 0xFFFFFFFFL)
    val regular = !isDirectory && !isLink
    PathStat(
        isDirectory = isDirectory,
        isRegularFile = regular,
        isSymbolicLink = isLink,
        size = if (regular) size else 0L,
    )
}

@OptIn(ExperimentalForeignApi::class)
actual fun resizeAppWindow(width: Int, height: Int): Boolean {
    val handle = FindWindowA(null, "Lemon Cleaner") ?: return false
    val scale = memScoped {
        val dc = GetDC(null)
        val dpi = if (dc != null) GetDeviceCaps(dc, 88).coerceAtLeast(96) else 96
        if (dc != null) ReleaseDC(null, dc)
        dpi / 96f
    }
    val clientWidth = kotlin.math.round(width * scale.toDouble()).toInt().coerceAtLeast(1)
    val clientHeight = kotlin.math.round(height * scale.toDouble()).toInt().coerceAtLeast(1)
    val style = 0x00CF0000u // WS_OVERLAPPEDWINDOW matches the Win32 host window.
    return memScoped {
        val outerRect = alloc<RECT>()
        outerRect.left = 0
        outerRect.top = 0
        outerRect.right = clientWidth
        outerRect.bottom = clientHeight
        AdjustWindowRectEx(outerRect.ptr, style, 0, 0u)
        val outerWidth = outerRect.right - outerRect.left
        val outerHeight = outerRect.bottom - outerRect.top

        val current = alloc<RECT>()
        GetWindowRect(handle, current.ptr)
        val work = alloc<RECT>()
        val hasWorkArea = SystemParametersInfoA(0x0030u, 0u, work.ptr, 0u) != 0
        val workLeft = if (hasWorkArea) work.left else 0
        val workTop = if (hasWorkArea) work.top else 0
        val workRight = if (hasWorkArea) work.right else GetSystemMetrics(0)
        val workBottom = if (hasWorkArea) work.bottom else GetSystemMetrics(1)
        val maxX = (workRight - outerWidth).coerceAtLeast(workLeft)
        val maxY = (workBottom - outerHeight).coerceAtLeast(workTop)
        val x = current.left.coerceIn(workLeft, maxX)
        val y = current.top.coerceIn(workTop, maxY)

        // SWP_NOZORDER | SWP_NOACTIVATE
        val flags = 0x0004u or 0x0010u
        SetWindowPos(handle, null, x, y, outerWidth, outerHeight, flags) != 0
    }
}


@OptIn(ExperimentalForeignApi::class)
private fun allocatedFileBytes(path: String, logical: Long): Long = memScoped {
    val high = alloc<UIntVar>()
    high.value = 0u
    val low = GetCompressedFileSizeA(path, high.ptr)
    if (low == 0xFFFFFFFFu && GetLastError() != 0u) {
        return@memScoped logical
    }
    val allocated = ((high.value.toLong() shl 32) or (low.toLong() and 0xFFFFFFFFL)).coerceAtLeast(0L)
    minOf(logical.coerceAtLeast(0L), allocated)
}

@OptIn(ExperimentalForeignApi::class)
actual fun listDirectoryEntries(path: String): List<DirEntryInfo>? = memScoped {
    val separator = if (path.endsWith("/") || path.endsWith("\\")) "" else "/"
    val pattern = "$path$separator*"
    val data = alloc<WIN32_FIND_DATAA>()
    val handle = FindFirstFileA(pattern, data.ptr)
    if (handle == INVALID_HANDLE_VALUE) return emptyList()
    try {
        val results = ArrayList<DirEntryInfo>()
        while (true) {
            val name = data.cFileName.toKString()
            if (name != "." && name != "..") {
                val attrs = data.dwFileAttributes.toUInt()
                val isDirectory = (attrs and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
                val isLink = (attrs and FILE_ATTRIBUTE_REPARSE_POINT.toUInt()) != 0u
                val regular = !isDirectory && !isLink
                val size = (data.nFileSizeHigh.toLong() shl 32) or (data.nFileSizeLow.toLong() and 0xFFFFFFFFL)
                val filePath = "$path$separator$name"
                results.add(
                    DirEntryInfo(
                        name = name,
                        path = filePath,
                        isDirectory = isDirectory,
                        isRegularFile = regular,
                        isSymbolicLink = isLink,
                        size = if (regular) size else 0L,
                        diskSize = if (regular) allocatedFileBytes(filePath, size) else 0L,
                    ),
                )
            }
            if (FindNextFileA(handle, data.ptr) == 0) break
        }
        results
    } finally {
        FindClose(handle)
    }
}


@OptIn(ExperimentalForeignApi::class)
actual fun scanDirectoryForDisk(path: String): DiskDirSummary? = memScoped {
    val separator = if (path.endsWith("/") || path.endsWith("\\")) "" else "/"
    val pattern = "$path$separator*"
    val data = alloc<WIN32_FIND_DATAA>()
    val handle = FindFirstFileA(pattern, data.ptr)
    if (handle == INVALID_HANDLE_VALUE) return null
    try {
        var fileBytes = 0L
        var fileCount = 0
        var lastFile = ""
        val childDirs = ArrayList<String>()
        while (true) {
            val name = data.cFileName.toKString()
            if (name != "." && name != "..") {
                val attrs = data.dwFileAttributes.toUInt()
                val isDirectory = (attrs and FILE_ATTRIBUTE_DIRECTORY.toUInt()) != 0u
                val isLink = (attrs and FILE_ATTRIBUTE_REPARSE_POINT.toUInt()) != 0u
                val fullPath = "$path$separator$name"
                if (isLink) {
                    // Skip junctions/symlinks to avoid cycles.
                } else if (isDirectory) {
                    childDirs.add(fullPath)
                } else {
                    val size = (data.nFileSizeHigh.toLong() shl 32) or (data.nFileSizeLow.toLong() and 0xFFFFFFFFL)
                    fileBytes += allocatedFileBytes(fullPath, size)
                    fileCount++
                    lastFile = fullPath
                }
            }
            if (FindNextFileA(handle, data.ptr) == 0) break
        }
        DiskDirSummary(
            fileBytes = fileBytes,
            fileCount = fileCount,
            lastFilePath = lastFile,
            childDirs = childDirs,
        )
    } finally {
        FindClose(handle)
    }
}

actual fun loadPlatformTextEngine(): HarfBuzzTextEngine? = loadDesktopTextEngine()
