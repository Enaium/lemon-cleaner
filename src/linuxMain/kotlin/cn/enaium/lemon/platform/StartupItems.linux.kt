package cn.enaium.lemon.platform

import cn.enaium.lemon.engine.FileOps

actual suspend fun scanStartupItems(): StartupScanResult {
    val home = homeDirectory().trimEnd('/')
    val userAutostart = FileOps.join(home, ".config/autostart")
    val userUnits = FileOps.join(home, ".config/systemd/user")
    val items = ArrayList<StartupItem>()
    items += scanStartupFiles(userAutostart, StartupItemKind.Application, StartupItemScope.User, writable = true)
    items += scanStartupFiles(userUnits, StartupItemKind.Service, StartupItemScope.User, writable = true)

    // System registrations are useful for diagnosis but are intentionally read-only.
    items += scanStartupFiles("/etc/xdg/autostart", StartupItemKind.Application, StartupItemScope.System, writable = false)
    items += scanStartupFiles("/etc/systemd/system", StartupItemKind.Service, StartupItemScope.System, writable = false)
    items += scanStartupFiles("/etc/systemd/user", StartupItemKind.Service, StartupItemScope.System, writable = false)

    return StartupScanResult(
        items = items.distinctBy { it.id }.sortedBy { it.name.lowercase() },
        warnings = listOf(
            "Linux 用户 autostart 与 systemd user 单元可通过将配置文件改名为 .disabled 来停用；系统目录保持只读。",
            "停用 systemd user 单元会保留原文件并阻止后续会话加载，正在运行的服务将在下次会话生效。",
        ),
    )
}

actual suspend fun changeStartupItems(
    items: List<StartupItem>,
    action: StartupItemAction,
): StartupOperationResult {
    val home = homeDirectory().trimEnd('/')
    return applyUnixStartupItems(
        items = items,
        action = action,
        writableRoots = listOf(
            FileOps.join(home, ".config/autostart"),
            FileOps.join(home, ".config/systemd/user"),
        ),
    )
}
