package cn.enaium.lemon.platform

enum class StartupItemKind {
    Application,
    Service,
    LoginItem,
}

enum class StartupItemScope {
    User,
    System,
    Registry,
}

data class StartupItem(
    val id: String,
    val name: String,
    val path: String,
    val kind: StartupItemKind,
    val scope: StartupItemScope,
    val enabled: Boolean,
    val canDisable: Boolean,
    val canRemove: Boolean,
    val detail: String = "",
    val originalPath: String? = null,
    val canEnable: Boolean = false,
)

data class StartupScanResult(
    val items: List<StartupItem>,
    val warnings: List<String> = emptyList(),
)

enum class StartupItemAction {
    Disable,
    Enable,
    Remove,
}

data class StartupOperationFailure(
    val id: String,
    val path: String,
    val reason: String,
)

data class StartupOperationResult(
    val changed: List<String> = emptyList(),
    val failures: List<StartupOperationFailure> = emptyList(),
)

expect suspend fun scanStartupItems(): StartupScanResult

expect suspend fun changeStartupItems(
    items: List<StartupItem>,
    action: StartupItemAction,
): StartupOperationResult
