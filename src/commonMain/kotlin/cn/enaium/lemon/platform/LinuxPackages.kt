package cn.enaium.lemon.platform

data class LinuxPackageActionResult(
    val success: Boolean,
    val message: String = "",
)

/**
 * Runs the distribution-appropriate uninstaller for user-installable Linux
 * package formats (Flatpak / Snap). Native distro packages are intentionally
 * not handled here because removing them requires administrator policy tools.
 */
expect fun uninstallLinuxPackage(kind: String, id: String, system: Boolean): LinuxPackageActionResult
