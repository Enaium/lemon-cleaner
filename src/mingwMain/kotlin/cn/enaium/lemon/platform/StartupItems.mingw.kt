@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.lemon.platform

import cn.enaium.lemon.engine.Disposition
import cn.enaium.lemon.engine.FileOps
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.windows.CloseHandle
import platform.windows.CreateFileA
import platform.windows.ERROR_MORE_DATA
import platform.windows.ERROR_NO_MORE_ITEMS
import platform.windows.ERROR_SUCCESS
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_ATTRIBUTE_READONLY
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.GENERIC_WRITE
import platform.windows.GetEnvironmentVariableA
import platform.windows.GetFileAttributesA
import platform.windows.HKEY
import platform.windows.HKEY_CURRENT_USER
import platform.windows.HKEY_LOCAL_MACHINE
import platform.windows.INVALID_FILE_ATTRIBUTES
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.KEY_WOW64_32KEY
import platform.windows.KEY_WOW64_64KEY
import platform.windows.MoveFileExA
import platform.windows.OPEN_EXISTING
import platform.windows.REG_EXPAND_SZ
import platform.windows.REG_SZ
import platform.windows.RegCloseKey
import platform.windows.RegCreateKeyExA
import platform.windows.RegDeleteValueA
import platform.windows.RegEnumValueA
import platform.windows.RegOpenKeyExA
import platform.windows.RegQueryValueExA
import platform.windows.RegSetValueExA

private const val KEY_READ: UInt = 0x20019u
private const val KEY_WRITE: UInt = 0x20006u
private const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
private const val RUN_DISABLED_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\RunDisabled"
private const val BACKUP_PREFIX = "lemon-backup"
private const val MAX_REGISTRY_VALUE_CHARS = 16385

private enum class RegistryHive {
    CurrentUser,
    LocalMachine,
}

private fun RegistryHive.handle(): HKEY = when (this) {
    RegistryHive.CurrentUser -> HKEY_CURRENT_USER!!
    RegistryHive.LocalMachine -> HKEY_LOCAL_MACHINE!!
}

private enum class RegistryView(val wowFlag: UInt) {
    Default(0u),
    View64(KEY_WOW64_64KEY.toUInt()),
    View32(KEY_WOW64_32KEY.toUInt()),
}

private data class RegistryKeyRef(
    val hive: RegistryHive,
    val view: RegistryView,
    val isDisabled: Boolean,
    val keyName: String,
    val displayPath: String,
)

private data class RegistryEntryRef(
    val key: RegistryKeyRef,
    val valueName: String,
)

private data class RegistryValue(
    val value: String,
    val type: UInt,
)

private data class StartupFolder(
    val directory: String,
    val scope: StartupItemScope,
)

private data class StartupFileMatch(
    val folder: StartupFolder,
    val canonicalPath: String,
)

private fun displayRegistryKeyPath(hive: RegistryHive, view: RegistryView, keyName: String): String {
    val prefix = when {
        // HKCU\Software is shared between WOW64 views, so it is scanned once without a view flag.
        hive == RegistryHive.CurrentUser -> ""
        view == RegistryView.View64 -> "HKLM"
        else -> "HKLM32"
    }
    return if (prefix.isEmpty()) keyName else "$prefix\\$keyName"
}

private fun registryKeyRef(hive: RegistryHive, view: RegistryView, disabled: Boolean): RegistryKeyRef {
    val keyName = if (disabled) RUN_DISABLED_KEY else RUN_KEY
    return RegistryKeyRef(
        hive = hive,
        view = view,
        isDisabled = disabled,
        keyName = keyName,
        displayPath = displayRegistryKeyPath(hive, view, keyName),
    )
}

private val registryKeyRefs: List<RegistryKeyRef> = listOf(
    registryKeyRef(RegistryHive.CurrentUser, RegistryView.Default, disabled = false),
    registryKeyRef(RegistryHive.CurrentUser, RegistryView.Default, disabled = true),
    registryKeyRef(RegistryHive.LocalMachine, RegistryView.View64, disabled = false),
    registryKeyRef(RegistryHive.LocalMachine, RegistryView.View64, disabled = true),
    registryKeyRef(RegistryHive.LocalMachine, RegistryView.View32, disabled = false),
    registryKeyRef(RegistryHive.LocalMachine, RegistryView.View32, disabled = true),
)

private fun parseRegistryPath(path: String): RegistryEntryRef? {
    if (path.isBlank() || path.contains('\u0000')) return null
    for (ref in registryKeyRefs) {
        val prefix = "${ref.displayPath}\\"
        if (!path.startsWith(prefix)) continue
        val valueName = path.substring(prefix.length)
        if (valueName.isBlank()) return null
        return RegistryEntryRef(ref, valueName)
    }
    return null
}

private fun openRegistryKey(
    hive: RegistryHive,
    subKey: String,
    access: UInt,
    view: RegistryView,
): HKEY? = memScoped {
    val result = alloc<COpaquePointerVar>()
    val status = RegOpenKeyExA(
        hive.handle(),
        subKey,
        0u,
        access or view.wowFlag,
        result.ptr.reinterpret(),
    )
    if (status == ERROR_SUCCESS) result.value?.reinterpret() else null
}

private fun openOrCreateRegistryKey(
    hive: RegistryHive,
    subKey: String,
    access: UInt,
    view: RegistryView,
): HKEY? = memScoped {
    val result = alloc<COpaquePointerVar>()
    val status = RegCreateKeyExA(
        hive.handle(),
        subKey,
        0u,
        null,
        0u,
        access or view.wowFlag,
        null,
        result.ptr.reinterpret(),
        null,
    )
    if (status == ERROR_SUCCESS) result.value?.reinterpret() else null
}

private fun queryRegistryValue(key: HKEY, valueName: String): RegistryValue? = memScoped {
    val type = alloc<UIntVar>()
    val size = alloc<UIntVar>()
    size.value = 0u
    var status = RegQueryValueExA(key, valueName, null, type.ptr, null, size.ptr)
    if (status != ERROR_SUCCESS && status != ERROR_MORE_DATA) return@memScoped null
    val reportedSize = size.value.toLong()
    if (reportedSize < 0L || reportedSize > 8L * 1024L * 1024L) return@memScoped null
    val capacity = maxOf(reportedSize.toInt(), 2)
    val data = allocArray<ByteVar>(capacity + 2)
    data[capacity] = 0
    data[capacity + 1] = 0
    size.value = capacity.toUInt()
    status = RegQueryValueExA(key, valueName, null, type.ptr, data.reinterpret<UByteVar>(), size.ptr)
    if (status != ERROR_SUCCESS) return@memScoped null
    RegistryValue(data.toKString(), type.value)
}

private fun readRegistryValue(
    hive: RegistryHive,
    keyName: String,
    view: RegistryView,
    valueName: String,
): RegistryValue? {
    val key = openRegistryKey(hive, keyName, KEY_READ, view) ?: return null
    try {
        return queryRegistryValue(key, valueName)
    } finally {
        RegCloseKey(key)
    }
}

private fun writeRegistryValue(
    hive: RegistryHive,
    keyName: String,
    view: RegistryView,
    valueName: String,
    value: String,
    type: UInt,
): Boolean {
    val key = openOrCreateRegistryKey(hive, keyName, KEY_WRITE, view) ?: return false
    try {
        val bytes = (value + "\u0000").encodeToByteArray()
        return bytes.usePinned { pinned ->
            RegSetValueExA(
                key,
                valueName,
                0u,
                type,
                pinned.addressOf(0).reinterpret(),
                bytes.size.toUInt(),
            ) == ERROR_SUCCESS
        }
    } finally {
        RegCloseKey(key)
    }
}

private fun deleteRegistryValue(
    hive: RegistryHive,
    keyName: String,
    view: RegistryView,
    valueName: String,
): Boolean {
    val key = openRegistryKey(hive, keyName, KEY_WRITE, view) ?: return false
    try {
        return RegDeleteValueA(key, valueName) == ERROR_SUCCESS
    } finally {
        RegCloseKey(key)
    }
}

private fun isRegistryKeyWritable(hive: RegistryHive, keyName: String, view: RegistryView): Boolean {
    val key = openRegistryKey(hive, keyName, KEY_WRITE, view) ?: return false
    RegCloseKey(key)
    return true
}

private fun isRegistryStringType(type: UInt): Boolean =
    type == REG_SZ.toUInt() || type == REG_EXPAND_SZ.toUInt()

private fun readRegistryValues(key: HKEY, ref: RegistryKeyRef, writable: Boolean): List<StartupItem> = memScoped {
    val items = ArrayList<StartupItem>()
    val nameBuffer = allocArray<ByteVar>(MAX_REGISTRY_VALUE_CHARS)
    nameBuffer[MAX_REGISTRY_VALUE_CHARS - 1] = 0
    val nameLength = alloc<UIntVar>()
    val type = alloc<UIntVar>()
    val dataLength = alloc<UIntVar>()
    var index = 0u
    while (true) {
        nameLength.value = MAX_REGISTRY_VALUE_CHARS.toUInt()
        type.value = 0u
        dataLength.value = 0u
        val status = RegEnumValueA(
            key,
            index,
            nameBuffer,
            nameLength.ptr,
            null,
            type.ptr,
            null,
            dataLength.ptr,
        )
        if (status == ERROR_NO_MORE_ITEMS) break
        if (status != ERROR_SUCCESS && status != ERROR_MORE_DATA) break
        val valueName = nameBuffer.toKString()
        index++
        if (valueName.isBlank()) continue
        val value = queryRegistryValue(key, valueName) ?: continue
        if (!isRegistryStringType(value.type)) continue
        val displayPath = "${ref.displayPath}\\$valueName"
        if (ref.isDisabled) {
            val friendly = valueName.removePrefix("$BACKUP_PREFIX|").ifBlank { valueName }
            val originalPath = "${displayRegistryKeyPath(ref.hive, ref.view, RUN_KEY)}\\$friendly"
            items += StartupItem(
                id = "${ref.displayPath}|$valueName",
                name = friendly,
                path = displayPath,
                kind = StartupItemKind.LoginItem,
                scope = StartupItemScope.Registry,
                enabled = false,
                canDisable = false,
                canRemove = writable,
                detail = value.value,
                originalPath = originalPath,
                canEnable = writable,
            )
        } else {
            items += StartupItem(
                id = "${ref.displayPath}|$valueName",
                name = valueName,
                path = displayPath,
                kind = StartupItemKind.LoginItem,
                scope = StartupItemScope.Registry,
                enabled = true,
                canDisable = writable,
                canRemove = writable,
                detail = value.value,
                originalPath = displayPath,
                canEnable = false,
            )
        }
    }
    items
}

private fun environment(name: String): String? = memScoped {
    val needed = GetEnvironmentVariableA(name, null, 0u)
    if (needed == 0u) return@memScoped null
    val buffer = allocArray<ByteVar>(needed.toInt())
    val written = GetEnvironmentVariableA(name, buffer, needed)
    if (written == 0u) null else buffer.toKString().takeIf { it.isNotBlank() }
}

private fun startupFolders(): List<StartupFolder> {
    val folders = ArrayList<StartupFolder>(2)
    val appData = environment("APPDATA")
    val userBase = appData ?: FileOps.join(homeDirectory(), "AppData/Roaming")
    if (userBase.isNotBlank()) {
        folders += StartupFolder(
            directory = FileOps.canonicalize(
                FileOps.join(userBase, "Microsoft/Windows/Start Menu/Programs/Startup"),
            ),
            scope = StartupItemScope.User,
        )
    }
    val programData = environment("ProgramData") ?: environment("ALLUSERSPROFILE")
    if (!programData.isNullOrBlank()) {
        folders += StartupFolder(
            directory = FileOps.canonicalize(
                FileOps.join(programData, "Microsoft/Windows/Start Menu/Programs/Startup"),
            ),
            scope = StartupItemScope.System,
        )
    }
    return folders
}

private fun toWindowsPath(path: String): String = path.replace('/', '\\')

private fun isFileWritable(path: String): Boolean {
    val stat = FileOps.stat(path) ?: return false
    if (!stat.isRegularFile || stat.isSymbolicLink) return false
    val windowsPath = toWindowsPath(path)
    val attributes = GetFileAttributesA(windowsPath)
    if (attributes == INVALID_FILE_ATTRIBUTES) return false
    if ((attributes.toUInt() and FILE_ATTRIBUTE_READONLY.toUInt()) != 0u) return false
    val handle = CreateFileA(
        windowsPath,
        GENERIC_WRITE.toUInt(),
        (FILE_SHARE_READ or FILE_SHARE_WRITE or FILE_SHARE_DELETE).toUInt(),
        null,
        OPEN_EXISTING.toUInt(),
        FILE_ATTRIBUTE_NORMAL.toUInt(),
        null,
    )
    if (handle == null || handle == INVALID_HANDLE_VALUE) return false
    CloseHandle(handle)
    return true
}

private fun scanStartupFolder(folder: StartupFolder): List<StartupItem> {
    val directoryStat = FileOps.stat(folder.directory)
    if (directoryStat == null || !directoryStat.isDirectory || directoryStat.isSymbolicLink) return emptyList()
    val entries = FileOps.listEntries(folder.directory)
        .filter { it.isRegularFile && !it.isSymbolicLink }
    val items = ArrayList<StartupItem>(entries.size)
    for (entry in entries) {
        val lowerName = entry.name.lowercase()
        val suffixDisabled = lowerName.endsWith(".disabled")
        val baseName = if (suffixDisabled) entry.name.dropLast(".disabled".length) else entry.name
        if (baseName.isBlank() || baseName == "." || baseName == "..") continue
        if (baseName.equals("desktop.ini", ignoreCase = true)) continue
        val writable = isFileWritable(entry.path)
        val canonicalPath = FileOps.canonicalize(entry.path)
        val displayName = when {
            baseName.lowercase().endsWith(".lnk") -> baseName.dropLast(4)
            baseName.lowercase().endsWith(".url") -> baseName.dropLast(4)
            else -> baseName
        }.ifBlank { baseName }
        items += StartupItem(
            id = canonicalPath,
            name = displayName,
            path = entry.path,
            kind = StartupItemKind.Application,
            scope = folder.scope,
            enabled = !suffixDisabled,
            canDisable = writable && !suffixDisabled,
            canRemove = writable,
            detail = folder.directory,
            originalPath = if (suffixDisabled) canonicalPath.dropLast(".disabled".length) else null,
            canEnable = writable && suffixDisabled,
        )
    }
    return items
}

actual suspend fun scanStartupItems(): StartupScanResult {
    val items = ArrayList<StartupItem>()
    for (ref in registryKeyRefs) {
        val key = openRegistryKey(ref.hive, ref.keyName, KEY_READ, ref.view) ?: continue
        val writable = isRegistryKeyWritable(ref.hive, ref.keyName, ref.view)
        try {
            items += readRegistryValues(key, ref, writable)
        } finally {
            RegCloseKey(key)
        }
    }
    for (folder in startupFolders()) {
        items += scanStartupFolder(folder)
    }
    return StartupScanResult(
        items = items.distinctBy { it.id }.sortedBy { it.name.lowercase() },
        warnings = listOf(
            "Windows 启动项扫描 HKCU/HKLM 的 Run（64 位与 32 位视图）以及用户、公共启动文件夹；任务计划、服务等其他自启位置不在本页处理。",
            "停用 Run 项会将其以 lemon-backup 前缀移动到同视图的 RunDisabled，停用启动文件夹项会在原位置重命名并追加 .disabled；使用“启用”可恢复原位置或文件名。",
            "HKLM 注册表与公共启动文件夹在无写入权限时显示为只读，操作失败时会说明原因。",
        ),
    )
}

private fun applyRegistryItem(
    item: StartupItem,
    entry: RegistryEntryRef,
    action: StartupItemAction,
    changed: MutableList<String>,
    failures: MutableList<StartupOperationFailure>,
) {
    val ref = entry.key
    val valueName = entry.valueName
    val hive = ref.hive
    val view = ref.view
    when (action) {
        StartupItemAction.Disable -> {
            if (ref.keyName != RUN_KEY || !item.enabled) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项已停用或不在可停用位置")
                return
            }
            if (!item.canDisable) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项为只读")
                return
            }
            val current = readRegistryValue(hive, RUN_KEY, view, valueName)
            if (current == null || !isRegistryStringType(current.type)) {
                failures += StartupOperationFailure(item.id, item.path, "无法读取启动项内容")
                return
            }
            val backupName = "$BACKUP_PREFIX|$valueName"
            if (readRegistryValue(hive, RUN_DISABLED_KEY, view, backupName) != null) {
                failures += StartupOperationFailure(item.id, item.path, "RunDisabled 中已存在同名备份")
                return
            }
            if (!writeRegistryValue(hive, RUN_DISABLED_KEY, view, backupName, current.value, current.type)) {
                failures += StartupOperationFailure(item.id, item.path, "无法写入 RunDisabled 备份，可能需要权限")
                return
            }
            if (!deleteRegistryValue(hive, RUN_KEY, view, valueName)) {
                deleteRegistryValue(hive, RUN_DISABLED_KEY, view, backupName)
                failures += StartupOperationFailure(item.id, item.path, "无法从 Run 中移除启动项")
                return
            }
            changed += item.id
        }
        StartupItemAction.Enable -> {
            if (ref.keyName != RUN_DISABLED_KEY || item.enabled) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项未处于停用状态")
                return
            }
            if (!item.canEnable) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项为只读")
                return
            }
            val backup = readRegistryValue(hive, RUN_DISABLED_KEY, view, valueName)
            if (backup == null || !isRegistryStringType(backup.type)) {
                failures += StartupOperationFailure(item.id, item.path, "无法读取停用备份")
                return
            }
            val originalName = valueName.removePrefix("$BACKUP_PREFIX|")
            if (originalName.isBlank()) {
                failures += StartupOperationFailure(item.id, item.path, "启动项名称无效")
                return
            }
            if (readRegistryValue(hive, RUN_KEY, view, originalName) != null) {
                failures += StartupOperationFailure(item.id, item.path, "Run 中已存在同名启动项")
                return
            }
            if (!writeRegistryValue(hive, RUN_KEY, view, originalName, backup.value, backup.type)) {
                failures += StartupOperationFailure(item.id, item.path, "无法写入 Run 启动项，可能需要权限")
                return
            }
            if (!deleteRegistryValue(hive, RUN_DISABLED_KEY, view, valueName)) {
                deleteRegistryValue(hive, RUN_KEY, view, originalName)
                failures += StartupOperationFailure(item.id, item.path, "无法删除 RunDisabled 备份")
                return
            }
            changed += item.id
        }
        StartupItemAction.Remove -> {
            if (!item.canRemove) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项为只读")
                return
            }
            if (deleteRegistryValue(hive, ref.keyName, view, valueName)) changed += item.id
            else failures += StartupOperationFailure(item.id, item.path, "无法删除注册表启动项")
        }
    }
}

private fun resolveStartupFile(path: String, folders: List<StartupFolder>): StartupFileMatch? {
    if (path.isBlank() || path.contains('\u0000')) return null
    val canonical = FileOps.canonicalize(path)
    if (canonical.isBlank()) return null
    for (folder in folders) {
        val root = FileOps.canonicalize(folder.directory)
        if (root.isBlank()) continue
        val prefix = if (root.endsWith("/")) root else "$root/"
        if (!canonical.lowercase().startsWith(prefix.lowercase())) continue
        val relative = canonical.substring(prefix.length)
        if (relative.isEmpty() || relative.contains('/')) continue
        if (relative == "." || relative == "..") continue
        if (relative.equals("desktop.ini", ignoreCase = true)) continue
        val rootStat = FileOps.stat(root)
        if (rootStat == null || !rootStat.isDirectory || rootStat.isSymbolicLink) return null
        return StartupFileMatch(folder, canonical)
    }
    return null
}

private fun moveFile(source: String, destination: String): Boolean =
    MoveFileExA(toWindowsPath(source), toWindowsPath(destination), 0u) != 0

private suspend fun applyStartupFileItem(
    item: StartupItem,
    action: StartupItemAction,
    folders: List<StartupFolder>,
    changed: MutableList<String>,
    failures: MutableList<StartupOperationFailure>,
) {
    val match = resolveStartupFile(item.path, folders)
    if (match == null) {
        failures += StartupOperationFailure(item.id, item.path, "仅允许操作 Windows 启动文件夹中的普通文件")
        return
    }
    val canonical = match.canonicalPath
    val stat = FileOps.stat(canonical)
    if (stat == null || !stat.isRegularFile || stat.isSymbolicLink) {
        failures += StartupOperationFailure(item.id, item.path, "仅允许操作 Windows 启动文件夹中的普通文件")
        return
    }
    val sourceName = FileOps.basename(canonical)
    val lowerName = sourceName.lowercase()
    when (action) {
        StartupItemAction.Disable -> {
            if (!item.canDisable || !item.enabled) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项为只读或已经停用")
                return
            }
            if (lowerName.endsWith(".disabled")) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项已经停用")
                return
            }
            val destination = "$canonical.disabled"
            if (FileOps.exists(destination)) {
                failures += StartupOperationFailure(item.id, item.path, "停用目标文件已存在")
                return
            }
            if (moveFile(canonical, destination)) changed += item.id
            else failures += StartupOperationFailure(item.id, item.path, "无法重命名启动项文件，可能需要权限")
        }
        StartupItemAction.Enable -> {
            if (!item.canEnable || item.enabled) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项为只读或已经启用")
                return
            }
            if (!lowerName.endsWith(".disabled")) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项未通过 .disabled 后缀停用")
                return
            }
            val originalName = sourceName.dropLast(".disabled".length)
            if (originalName.isBlank() || originalName == "." || originalName == ".." || originalName.equals("desktop.ini", ignoreCase = true)) {
                failures += StartupOperationFailure(item.id, item.path, "原启动文件名无效")
                return
            }
            val destination = canonical.dropLast(".disabled".length)
            if (resolveStartupFile(destination, listOf(match.folder)) == null) {
                failures += StartupOperationFailure(item.id, item.path, "启用目标不在 Windows 启动文件夹中")
                return
            }
            if (FileOps.exists(destination)) {
                failures += StartupOperationFailure(item.id, item.path, "启用目标文件已存在")
                return
            }
            if (moveFile(canonical, destination)) changed += item.id
            else failures += StartupOperationFailure(item.id, item.path, "无法恢复启动项文件名，可能需要权限")
        }
        StartupItemAction.Remove -> {
            if (!item.canRemove) {
                failures += StartupOperationFailure(item.id, item.path, "此启动项为只读")
                return
            }
            val trashed = FileOps.deletePath(canonical)
            val removed = if (trashed.isSuccess) trashed else FileOps.deletePath(canonical, Disposition.PERMANENT)
            if (removed.isSuccess) changed += item.id
            else failures += StartupOperationFailure(
                item.id,
                item.path,
                removed.exceptionOrNull()?.message ?: "无法移除启动项文件",
            )
        }
    }
}

actual suspend fun changeStartupItems(
    items: List<StartupItem>,
    action: StartupItemAction,
): StartupOperationResult {
    val changed = ArrayList<String>()
    val failures = ArrayList<StartupOperationFailure>()
    val folders = startupFolders()
    for (item in items) {
        val registryEntry = parseRegistryPath(item.path)
        if (registryEntry != null) {
            applyRegistryItem(item, registryEntry, action, changed, failures)
        } else {
            applyStartupFileItem(item, action, folders, changed, failures)
        }
    }
    return StartupOperationResult(changed = changed, failures = failures)
}
