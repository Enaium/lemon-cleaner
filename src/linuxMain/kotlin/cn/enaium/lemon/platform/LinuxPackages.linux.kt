@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.lemon.platform

import platform.posix.system

actual fun uninstallLinuxPackage(kind: String, id: String, system: Boolean): LinuxPackageActionResult {
    if (!Regex("^[A-Za-z0-9._-]+$").matches(id)) {
        return LinuxPackageActionResult(false, "包标识包含不支持的字符")
    }
    val command = when (kind.lowercase()) {
        "flatpak" -> buildString {
            append("timeout 60s flatpak uninstall --noninteractive -y --delete-data")
            append(if (system) " --system" else " --user")
            append(' ')
            append(id)
        }
        "snap" -> "timeout 60s snap remove $id"
        else -> return LinuxPackageActionResult(false, "不支持的 Linux 包类型：$kind")
    }
    val status = system("$command >/dev/null 2>&1")
    val exitCode = if (status == -1) -1 else (status shr 8) and 0xFF
    return if (exitCode == 0) {
        LinuxPackageActionResult(true)
    } else {
        LinuxPackageActionResult(false, "无法卸载 $kind 应用（退出码 $exitCode），可能需要管理员权限")
    }
}
