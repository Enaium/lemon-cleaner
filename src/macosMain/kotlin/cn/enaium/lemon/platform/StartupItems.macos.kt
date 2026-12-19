package cn.enaium.lemon.platform

import cn.enaium.lemon.engine.FileOps

actual suspend fun scanStartupItems(): StartupScanResult {
    val home = homeDirectory().trimEnd('/')
    val userAgents = FileOps.join(home, "Library/LaunchAgents")
    val systemAgents = "/Library/LaunchAgents"
    val systemDaemons = "/Library/LaunchDaemons"
    val items = ArrayList<StartupItem>()
    items += scanStartupFiles(userAgents, StartupItemKind.Service, StartupItemScope.User, writable = true)
    items += scanStartupFiles(systemAgents, StartupItemKind.Service, StartupItemScope.System, writable = false)
    items += scanStartupFiles(systemDaemons, StartupItemKind.Service, StartupItemScope.System, writable = false)

    // The modern login-item database is binary and managed by LaunchServices. Keep its
    // presence visible while avoiding unsafe plist rewriting or undocumented APIs.
    val loginItems = FileOps.join(home, "Library/Preferences/com.apple.loginitems.plist")
    if (FileOps.exists(loginItems)) {
        items += StartupItem(
            id = FileOps.canonicalize(loginItems),
            name = "macOS 登录项数据库",
            path = loginItems,
            kind = StartupItemKind.LoginItem,
            scope = StartupItemScope.User,
            enabled = true,
            canDisable = false,
            canRemove = false,
            detail = "由 macOS LaunchServices 管理，当前版本仅提供只读检查",
        )
    }
    return StartupScanResult(
        items = items.distinctBy { it.id }.sortedBy { it.name.lowercase() },
        warnings = listOf(
            "macOS LaunchAgents 可通过将 plist 改名为 .disabled 来停用；系统 LaunchAgents 与 LaunchDaemons 保持只读。",
            "macOS 登录项数据库由 LaunchServices 管理，当前版本仅显示其存在，不直接修改系统登录项。",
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
        writableRoots = listOf(FileOps.join(home, "Library/LaunchAgents")),
    )
}
