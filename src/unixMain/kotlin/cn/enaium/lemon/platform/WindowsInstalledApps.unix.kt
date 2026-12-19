package cn.enaium.lemon.platform

actual suspend fun scanWindowsUninstallEntries(): List<WindowsUninstallEntry> = emptyList()

actual fun removeWindowsUninstallRegistration(entry: WindowsUninstallEntry): Boolean = true
