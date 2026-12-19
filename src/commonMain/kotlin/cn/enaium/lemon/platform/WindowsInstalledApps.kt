package cn.enaium.lemon.platform

enum class WindowsRegistryView {
    Default,
    Registry64,
    Registry32,
}

data class WindowsUninstallEntry(
    val displayName: String,
    val installLocation: String = "",
    val displayIcon: String = "",
    val uninstallString: String = "",
    val quietUninstallString: String = "",
    val estimatedSizeBytes: Long = 0L,
    val registryKeyPath: String = "",
    val productCode: String? = null,
    val isMsi: Boolean = false,
    val publisher: String = "",
    val displayVersion: String = "",
    val releaseType: String = "",
    val registryView: WindowsRegistryView = WindowsRegistryView.Default,
)

expect suspend fun scanWindowsUninstallEntries(): List<WindowsUninstallEntry>

expect fun removeWindowsUninstallRegistration(entry: WindowsUninstallEntry): Boolean
