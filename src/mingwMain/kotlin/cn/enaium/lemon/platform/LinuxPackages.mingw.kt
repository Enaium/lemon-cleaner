package cn.enaium.lemon.platform

actual fun uninstallLinuxPackage(kind: String, id: String, system: Boolean): LinuxPackageActionResult =
    LinuxPackageActionResult(false, "当前平台不支持 Linux 包卸载")
