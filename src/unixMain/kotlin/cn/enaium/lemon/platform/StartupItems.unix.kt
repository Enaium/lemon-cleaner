package cn.enaium.lemon.platform

import cn.enaium.lemon.engine.FileOps
import platform.posix.rename

/** Shared filesystem implementation for the Unix startup registries. */
internal suspend fun scanStartupFiles(
    directory: String,
    kind: StartupItemKind,
    scope: StartupItemScope,
    writable: Boolean,
): List<StartupItem> {
    val entries = FileOps.listEntries(directory)
        .filter { it.isRegularFile && !it.isSymbolicLink }
        .filter { entry ->
            val name = entry.name.lowercase()
            name.endsWith(".plist") || name.endsWith(".desktop") ||
                name.endsWith(".service") || name.endsWith(".timer") || name.endsWith(".socket") ||
                name.endsWith(".path") || name.endsWith(".target") || name.endsWith(".plist.disabled") ||
                name.endsWith(".desktop.disabled") || name.endsWith(".service.disabled") ||
                name.endsWith(".timer.disabled") || name.endsWith(".socket.disabled") ||
                name.endsWith(".path.disabled") || name.endsWith(".target.disabled")
        }
    val items = ArrayList<StartupItem>(entries.size)
    for (entry in entries) {
            val text = FileOps.readText(entry.path).getOrNull().orEmpty()
            val suffixDisabled = entry.name.lowercase().endsWith(".disabled")
            val desktopDisabled = kind == StartupItemKind.Application &&
                (property(text, "Hidden").equals("true", ignoreCase = true) ||
                    property(text, "X-GNOME-Autostart-enabled").equals("false", ignoreCase = true))
            val plistDisabled = property(text, "Disabled").equals("true", ignoreCase = true)
            val enabled = !suffixDisabled && !desktopDisabled && !plistDisabled
            val displayName = when (kind) {
                StartupItemKind.Application -> property(text, "Name")
                StartupItemKind.Service, StartupItemKind.LoginItem ->
                    property(text, "Label").ifBlank { property(text, "Description") }
            }.takeIf { it.isNotBlank() } ?: entry.name.removeSuffix(".disabled")
            val command = when (kind) {
                StartupItemKind.Application -> property(text, "Exec")
                StartupItemKind.Service -> property(text, "ExecStart").ifBlank { property(text, "Program") }
                StartupItemKind.LoginItem -> ""
            }
            items += StartupItem(
                id = FileOps.canonicalize(entry.path),
                name = displayName,
                path = entry.path,
                kind = kind,
                scope = scope,
                enabled = enabled,
                canDisable = writable && enabled,
                canRemove = writable,
                detail = command.ifBlank { directory },
                canEnable = writable && suffixDisabled,
            )
    }
    return items.sortedBy { it.name.lowercase() }
}

private fun property(text: String, key: String): String {
    if (text.isBlank()) return ""
    val desktop = Regex("(?m)^\\s*${Regex.escape(key)}\\s*=\\s*(.*?)\\s*$")
        .find(text)?.groupValues?.getOrNull(1)?.trim()
    if (!desktop.isNullOrBlank()) return desktop
    val xml = Regex(
        "<key>\\s*${Regex.escape(key)}\\s*</key>\\s*<(?:string|true|false)>(.*?)</(?:string|true|false)>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    ).find(text)?.groupValues?.getOrNull(1)?.trim()
    if (!xml.isNullOrBlank()) return xml
    return if (Regex(
            "<key>\\s*${Regex.escape(key)}\\s*</key>\\s*<(true|false)\\s*/>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(text)?.groupValues?.getOrNull(1)?.equals("true", ignoreCase = true) == true
    ) "true" else ""
}

private fun isStartupConfigPath(path: String): Boolean {
    val name = FileOps.basename(path).lowercase()
    return name.endsWith(".plist") || name.endsWith(".plist.disabled") ||
        name.endsWith(".desktop") || name.endsWith(".desktop.disabled") ||
        name.endsWith(".service") || name.endsWith(".service.disabled") ||
        name.endsWith(".timer") || name.endsWith(".timer.disabled") ||
        name.endsWith(".socket") || name.endsWith(".socket.disabled") ||
        name.endsWith(".path") || name.endsWith(".path.disabled") ||
        name.endsWith(".target") || name.endsWith(".target.disabled")
}

internal suspend fun applyUnixStartupItems(
    items: List<StartupItem>,
    action: StartupItemAction,
    writableRoots: List<String>,
): StartupOperationResult {
    val changed = ArrayList<String>()
    val failures = ArrayList<StartupOperationFailure>()
    val roots = writableRoots.map(FileOps::canonicalize).filter { root ->
        root.isNotBlank() && FileOps.stat(root)?.let { it.isDirectory && !it.isSymbolicLink } == true
    }

    for (item in items) {
        val canonical = FileOps.canonicalize(item.path)
        val allowed = roots.any { canonical == it || canonical.startsWith("$it/") }
        val stat = FileOps.stat(item.path)
        if (!allowed || !isStartupConfigPath(canonical) || stat == null || !stat.isRegularFile || stat.isSymbolicLink) {
            failures += StartupOperationFailure(item.id, item.path, "仅允许操作受支持启动配置目录中的普通文件")
            continue
        }
        when (action) {
            StartupItemAction.Disable -> {
                if (!item.canDisable || !item.enabled) {
                    failures += StartupOperationFailure(item.id, item.path, "此启动项为只读或已经停用")
                    continue
                }
                val destination = "$canonical.disabled"
                if (FileOps.exists(destination)) {
                    failures += StartupOperationFailure(item.id, item.path, "停用目标文件已存在")
                    continue
                }
                if (rename(item.path, destination) == 0) changed += item.id
                else failures += StartupOperationFailure(item.id, item.path, "无法停用启动项，可能需要文件权限")
            }
            StartupItemAction.Enable -> {
                if (!item.canEnable || item.enabled) {
                    failures += StartupOperationFailure(item.id, item.path, "此启动项为只读或已经启用")
                    continue
                }
                if (!canonical.lowercase().endsWith(".disabled")) {
                    failures += StartupOperationFailure(item.id, item.path, "此启动项未通过 .disabled 后缀停用")
                    continue
                }
                val destination = canonical.dropLast(".disabled".length)
                val destinationAllowed = roots.any { destination == it || destination.startsWith("$it/") }
                if (!destinationAllowed || destination.isEmpty() || !isStartupConfigPath(destination)) {
                    failures += StartupOperationFailure(item.id, item.path, "启用目标不在受支持的启动配置目录中")
                    continue
                }
                if (FileOps.exists(destination)) {
                    failures += StartupOperationFailure(item.id, item.path, "启用目标文件已存在")
                    continue
                }
                if (rename(item.path, destination) == 0) changed += item.id
                else failures += StartupOperationFailure(item.id, item.path, "无法启用启动项，可能需要文件权限")
            }
            StartupItemAction.Remove -> {
                if (!item.canRemove) {
                    failures += StartupOperationFailure(item.id, item.path, "此启动项位置为只读")
                    continue
                }
                val result = FileOps.deletePath(item.path)
                if (result.isSuccess) changed += item.id
                else failures += StartupOperationFailure(
                    item.id,
                    item.path,
                    result.exceptionOrNull()?.message ?: "无法移除启动项",
                )
            }
        }
    }
    return StartupOperationResult(changed = changed, failures = failures)
}
