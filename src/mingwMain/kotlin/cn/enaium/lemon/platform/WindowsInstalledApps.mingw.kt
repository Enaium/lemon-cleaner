@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.lemon.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.windows.ExpandEnvironmentStringsA
import platform.windows.HKEY
import platform.windows.HKEY_CURRENT_USER
import platform.windows.HKEY_LOCAL_MACHINE
import platform.windows.KEY_WOW64_32KEY
import platform.windows.KEY_WOW64_64KEY
import platform.windows.RegCloseKey
import platform.windows.RegDeleteTreeA
import platform.windows.RegEnumKeyExA
import platform.windows.RegOpenKeyExA
import platform.windows.RegQueryValueExA

private const val KEY_READ: UInt = 0x20019u
private const val KEY_ALL_ACCESS: UInt = 0xF003Fu
private const val ERROR_SUCCESS: Int = 0
private const val ERROR_MORE_DATA: Int = 234
private const val REG_SZ: UInt = 1u
private const val REG_EXPAND_SZ: UInt = 2u
private const val REG_DWORD: UInt = 4u
private const val UNINSTALL_SUBKEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall"
private const val UNINSTALL_PREFIX = "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\"
private const val MSI_PRODUCT_CODE_PATTERN =
    "^\\{[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}\\}$"
private val msiProductCodeRegex = Regex(MSI_PRODUCT_CODE_PATTERN)

private val userHive: HKEY get() = HKEY_CURRENT_USER!!
private val machineHive: HKEY get() = HKEY_LOCAL_MACHINE!!

private fun viewFlagFor(view: WindowsRegistryView): UInt = when (view) {
    WindowsRegistryView.Default -> 0u
    WindowsRegistryView.Registry64 -> KEY_WOW64_64KEY.toUInt()
    WindowsRegistryView.Registry32 -> KEY_WOW64_32KEY.toUInt()
}

private fun openRegistryKey(
    hive: HKEY,
    subKey: String,
    access: UInt,
    viewFlag: UInt,
): HKEY? = memScoped {
    val result = alloc<COpaquePointerVar>()
    val status = RegOpenKeyExA(hive, subKey, 0u, access or viewFlag, result.ptr.reinterpret())
    if (status == ERROR_SUCCESS) result.value?.reinterpret() else null
}

private fun expandEnvironmentVariables(value: String): String {
    if (!value.contains('%')) return value
    return memScoped {
        val needed = ExpandEnvironmentStringsA(value, null, 0u)
        if (needed == 0u || needed > 32768u) return@memScoped value
        val buffer = allocArray<ByteVar>(needed.toInt())
        val written = ExpandEnvironmentStringsA(value, buffer, needed)
        if (written == 0u || written > needed) value else buffer.toKString()
    }
}

private fun readStringValue(key: HKEY, valueName: String): String = memScoped {
    val type = alloc<UIntVar>()
    val size = alloc<UIntVar>()
    var status = RegQueryValueExA(key, valueName, null, type.ptr, null, size.ptr)
    if (status != ERROR_SUCCESS && status != ERROR_MORE_DATA) return@memScoped ""
    if (type.value != REG_SZ && type.value != REG_EXPAND_SZ) return@memScoped ""
    val bytes = maxOf(size.value.toInt(), 2)
    if (bytes > 65536) return@memScoped ""
    val data = allocArray<ByteVar>(bytes + 2)
    size.value = bytes.toUInt()
    status = RegQueryValueExA(key, valueName, null, type.ptr, data.reinterpret<UByteVar>(), size.ptr)
    if (status != ERROR_SUCCESS) return@memScoped ""
    val raw = data.toKString().trim('\u0000').trim()
    if (type.value == REG_EXPAND_SZ) expandEnvironmentVariables(raw) else raw
}

private fun readDwordValue(key: HKEY, valueName: String): Long? = memScoped {
    val type = alloc<UIntVar>()
    val size = alloc<UIntVar>()
    val data = alloc<UIntVar>()
    size.value = 4u
    val status = RegQueryValueExA(key, valueName, null, type.ptr, data.ptr.reinterpret<UByteVar>(), size.ptr)
    if (status == ERROR_SUCCESS && type.value == REG_DWORD && size.value >= 4u) data.value.toLong() else null
}

private fun readFlagValue(key: HKEY, valueName: String): Boolean {
    val dword = readDwordValue(key, valueName)
    if (dword != null) return dword != 0L
    val text = readStringValue(key, valueName)
    return text == "1" || text.equals("true", ignoreCase = true) || text.equals("yes", ignoreCase = true)
}

private fun enumSubKeyName(key: HKEY, index: UInt): String? = memScoped {
    val buffer = allocArray<ByteVar>(512)
    val length = alloc<UIntVar>()
    length.value = 512u
    val status = RegEnumKeyExA(key, index, buffer, length.ptr, null, null, null, null)
    if (status == ERROR_SUCCESS) buffer.toKString().trim() else null
}

private fun isMsiProductCode(value: String): Boolean = msiProductCodeRegex.matches(value)

private fun isUpdateReleaseType(releaseType: String): Boolean {
    if (releaseType.isBlank()) return false
    val lower = releaseType.lowercase()
    return "update" in lower || "hotfix" in lower || "security" in lower ||
        lower == "service pack" || lower == "servicepack"
}

private fun readEntry(
    hiveName: String,
    subKey: String,
    leaf: String,
    view: WindowsRegistryView,
    key: HKEY,
): WindowsUninstallEntry? {
    val displayName = readStringValue(key, "DisplayName").trim()
    if (displayName.isEmpty()) return null
    if (readFlagValue(key, "SystemComponent")) return null
    if (readStringValue(key, "ParentKeyName").isNotBlank()) return null
    val releaseType = readStringValue(key, "ReleaseType").trim()
    if (isUpdateReleaseType(releaseType)) return null
    val windowsInstaller = readFlagValue(key, "WindowsInstaller")
    val msiProductCode = isMsiProductCode(leaf)
    val estimatedSizeKb = (readDwordValue(key, "EstimatedSize")
        ?: readStringValue(key, "EstimatedSize").trim().toLongOrNull())?.coerceAtLeast(0L) ?: 0L
    val estimatedSizeBytes = if (estimatedSizeKb > Long.MAX_VALUE / 1024L) Long.MAX_VALUE else estimatedSizeKb * 1024L
    return WindowsUninstallEntry(
        displayName = displayName,
        installLocation = readStringValue(key, "InstallLocation").trim(),
        displayIcon = readStringValue(key, "DisplayIcon").trim(),
        uninstallString = readStringValue(key, "UninstallString").trim(),
        quietUninstallString = readStringValue(key, "QuietUninstallString").trim(),
        estimatedSizeBytes = estimatedSizeBytes,
        registryKeyPath = "$hiveName\\$subKey",
        productCode = leaf.takeIf { windowsInstaller || msiProductCode },
        isMsi = windowsInstaller || msiProductCode,
        publisher = readStringValue(key, "Publisher").trim(),
        displayVersion = readStringValue(key, "DisplayVersion").trim(),
        releaseType = releaseType,
        registryView = view,
    )
}

private fun scanUninstallView(
    hiveName: String,
    hive: HKEY,
    view: WindowsRegistryView,
    viewFlag: UInt,
): List<WindowsUninstallEntry> {
    val root = openRegistryKey(hive, UNINSTALL_SUBKEY, KEY_READ, viewFlag) ?: return emptyList()
    val results = ArrayList<WindowsUninstallEntry>()
    try {
        var index = 0u
        while (true) {
            val leaf = enumSubKeyName(root, index) ?: break
            if (leaf.isNotEmpty()) {
                val subKey = "$UNINSTALL_SUBKEY\\$leaf"
                val key = openRegistryKey(hive, subKey, KEY_READ, viewFlag)
                if (key != null) {
                    try {
                        readEntry(hiveName, subKey, leaf, view, key)?.let(results::add)
                    } finally {
                        RegCloseKey(key)
                    }
                }
            }
            index++
        }
    } finally {
        RegCloseKey(root)
    }
    return results
}

actual suspend fun scanWindowsUninstallEntries(): List<WindowsUninstallEntry> {
    val entries = ArrayList<WindowsUninstallEntry>()
    val seen = HashSet<String>()
    val views = listOf(
        WindowsRegistryView.Registry64 to viewFlagFor(WindowsRegistryView.Registry64),
        WindowsRegistryView.Registry32 to viewFlagFor(WindowsRegistryView.Registry32),
    )
    for ((hiveName, hive) in listOf("HKCU" to userHive, "HKLM" to machineHive)) {
        for ((view, viewFlag) in views) {
            for (entry in scanUninstallView(hiveName, hive, view, viewFlag)) {
                // HKCU\Software\...\Uninstall is shared between WOW64 views on 64-bit
                // Windows, so the second view would report the same physical key.
                val identity = if (hiveName == "HKCU") {
                    entry.registryKeyPath
                } else {
                    "${entry.registryKeyPath}|${entry.registryView}"
                }
                if (seen.add(identity)) entries += entry
            }
        }
    }
    return entries
}

private fun isSafeUninstallSubKey(subKey: String): Boolean {
    val normalized = subKey.trim('\\')
    if (!normalized.startsWith(UNINSTALL_PREFIX, ignoreCase = true)) return false
    val remainder = normalized.substring(UNINSTALL_PREFIX.length)
    if (remainder.isEmpty()) return false
    return remainder.split('\\').none { it.isEmpty() || it == "." || it == ".." }
}

private fun parseRegistryKeyPath(path: String): Pair<HKEY, String>? {
    val normalized = path.replace('/', '\\').trim('\\')
    val separator = normalized.indexOf('\\')
    if (separator <= 0) return null
    val hive = when (normalized.substring(0, separator).uppercase()) {
        "HKCU", "HKEY_CURRENT_USER" -> userHive
        "HKLM", "HKEY_LOCAL_MACHINE" -> machineHive
        else -> return null
    }
    val subKey = normalized.substring(separator + 1)
    if (!isSafeUninstallSubKey(subKey)) return null
    return hive to subKey
}

actual fun removeWindowsUninstallRegistration(entry: WindowsUninstallEntry): Boolean {
    val (hive, subKey) = parseRegistryKeyPath(entry.registryKeyPath) ?: return false
    val separator = subKey.lastIndexOf('\\')
    if (separator <= 0 || separator == subKey.lastIndex) return false
    val parentPath = subKey.substring(0, separator)
    val leaf = subKey.substring(separator + 1)
    val viewFlag = viewFlagFor(entry.registryView)
    val parent = openRegistryKey(hive, parentPath, KEY_ALL_ACCESS, viewFlag) ?: return false
    return try {
        RegDeleteTreeA(parent, leaf) == ERROR_SUCCESS
    } finally {
        RegCloseKey(parent)
    }
}
