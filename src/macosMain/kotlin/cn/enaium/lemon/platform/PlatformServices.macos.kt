package cn.enaium.lemon.platform

import cn.enaium.compencil.thorvg.HarfBuzzTextEngine
import cn.enaium.compencil.thorvg.loadDesktopTextEngine

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSApplication
import platform.AppKit.NSWindow
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSFileSystemSize
import platform.Foundation.NSNumber

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun diskUsage(path: String): DiskUsage? {
    val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(path, error = null) ?: return null
    val total = (attributes[NSFileSystemSize] as? NSNumber)?.longLongValue ?: return null
    val free = (attributes[NSFileSystemFreeSize] as? NSNumber)?.longLongValue ?: return null
    if (total <= 0L) return null
    return DiskUsage(totalBytes = total, freeBytes = free)
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun resizeAppWindow(width: Int, height: Int): Boolean {
    val application = NSApplication.sharedApplication
    val windows = application.windows.filterIsInstance<NSWindow>()
    val window = windows.firstOrNull { it.title == "Lemon Cleaner" }
        ?: application.keyWindow
        ?: application.mainWindow
        ?: windows.firstOrNull()
        ?: return false
    window.setContentSize(CGSizeMake(width.toDouble(), height.toDouble()))
    return true
}

actual fun loadPlatformTextEngine(): HarfBuzzTextEngine? = loadDesktopTextEngine()
