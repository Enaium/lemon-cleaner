package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.LazyColumn
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Insets
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.Checkbox
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedButton
import cn.enaium.compencil.material3.TextButton
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.mutableStateOf
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.weight
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.platform.StartupItem
import cn.enaium.lemon.platform.StartupItemAction
import cn.enaium.lemon.platform.StartupItemKind
import cn.enaium.lemon.platform.StartupItemScope
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.platform.StartupOperationResult
import cn.enaium.lemon.platform.changeStartupItems
import cn.enaium.lemon.platform.scanStartupItems
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

data class StartupItemsState(
    val items: List<StartupItem>? = null,
    val selected: Set<String> = emptySet(),
    val scanning: Boolean = false,
    val applying: Boolean = false,
    val progress: ProgressState = ProgressState(),
    val error: String? = null,
    val info: String? = null,
    val warnings: List<String> = emptyList(),
    val showConfirm: Boolean = false,
    val pendingAction: StartupItemAction? = null,
    val lastResult: StartupOperationResult? = null,
)

class StartupItemsController(
    val platform: LemonPlatform,
    val home: String,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(StartupItemsState())
    private var cancelScanRequested = false

    fun scan() {
        if (state.value.scanning || state.value.applying) return
        cancelScanRequested = false
        state.value = state.value.copy(
            scanning = true,
            progress = ProgressState(active = true, label = "正在检查启动项", detail = "读取用户启动应用与服务"),
            selected = emptySet(),
            error = null,
            info = null,
            lastResult = null,
        )
        scope.launch {
            try {
                val result = scanStartupItems()
                state.value = state.value.copy(
                    items = result.items,
                    selected = emptySet(),
                    scanning = false,
                    progress = ProgressState(),
                    warnings = result.warnings,
                    info = if (cancelScanRequested) "扫描已停止，显示已读取的结果" else null,
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    progress = ProgressState(),
                    error = t.messageOr("启动项扫描失败"),
                )
            }
        }
    }

    fun cancelScan() {
        if (state.value.scanning) cancelScanRequested = true
    }

    fun toggleSelected(id: String, selected: Boolean) {
        if (state.value.scanning || state.value.applying) return
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + id else state.value.selected - id,
            error = null,
        )
    }

    fun selectAll() {
        state.value = state.value.copy(
            selected = state.value.items.orEmpty().filter { it.supports(StartupItemAction.Disable) || it.supports(StartupItemAction.Enable) || it.supports(StartupItemAction.Remove) }.map { it.id }.toSet(),
            error = null,
        )
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet(), error = null)
    }

    fun requestDisable() = requestAction(StartupItemAction.Disable)

    fun requestEnable() = requestAction(StartupItemAction.Enable)

    fun requestRemove() = requestAction(StartupItemAction.Remove)

    fun disableSelected() = requestDisable()

    fun enableSelected() = requestEnable()

    fun removeSelected() = requestRemove()

    private fun requestAction(action: StartupItemAction) {
        if (state.value.scanning || state.value.applying) return
        val selectedItems = state.value.items.orEmpty().filter { it.id in state.value.selected }
        if (selectedItems.any { it.supports(action) }) {
            state.value = state.value.copy(showConfirm = true, pendingAction = action, error = null)
        }
    }

    fun dismissConfirm() {
        state.value = state.value.copy(showConfirm = false, pendingAction = null)
    }

    fun confirmAction() {
        val action = state.value.pendingAction ?: return dismissConfirm()
        val selectedItems = state.value.items.orEmpty().filter { it.id in state.value.selected }
        val eligible = selectedItems.filter { it.supports(action) }
        if (eligible.isEmpty()) return dismissConfirm()
        state.value = state.value.copy(
            showConfirm = false,
            pendingAction = null,
            applying = true,
            progress = ProgressState(active = true, label = "正在${actionVerb(action)}启动项", detail = "处理 ${eligible.size} 个选中项目"),
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val result = changeStartupItems(eligible, action)
                val refreshed = scanStartupItems()
                val failureText = result.failures.take(3).joinToString("\n") { "· ${it.path}（${it.reason}）" }
                state.value = state.value.copy(
                    items = refreshed.items,
                    selected = emptySet(),
                    applying = false,
                    progress = ProgressState(),
                    warnings = refreshed.warnings,
                    lastResult = result,
                    info = if (result.failures.isEmpty()) {
                        "已${actionVerb(action)} ${result.changed.size} 个启动项"
                    } else {
                        "已处理 ${result.changed.size} 个启动项；以下项目未完成：\n$failureText"
                    },
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    applying = false,
                    progress = ProgressState(),
                    error = t.messageOr("启动项操作失败"),
                )
            }
        }
    }
}

private fun StartupItem.supports(action: StartupItemAction): Boolean = when (action) {
    StartupItemAction.Disable -> canDisable && enabled
    StartupItemAction.Enable -> canEnable && !enabled
    StartupItemAction.Remove -> canRemove
}

private fun actionVerb(action: StartupItemAction): String = when (action) {
    StartupItemAction.Disable -> "停用"
    StartupItemAction.Enable -> "启用"
    StartupItemAction.Remove -> "移除"
}

private fun Throwable.messageOr(fallback: String): String = message?.takeIf { it.isNotBlank() } ?: fallback

@Composable
fun StartupItemsPage(platform: LemonPlatform, home: String, controller: StartupItemsController) {
    StartupItemsPage(home, controller)
}

@Composable
fun StartupItemsPage(home: String, controller: StartupItemsController) {
    val state = controller.state.value
    val items = state.items.orEmpty()
    val selected = items.filter { it.id in state.selected }
    val enabledCount = items.count { it.enabled }
    val busy = state.scanning || state.applying
    val pending = state.pendingAction

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
        ) {
            item(key = "header") {
                PageHeader(
                    title = "启动项管理",
                    subtitle = "查看登录时启动的应用与服务，安全停用或移除用户启动项",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.applying -> Text("正在处理", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) {
                                Text(if (state.items == null) "扫描启动项" else "重新扫描")
                            }
                        }
                    },
                )
            }
            if (busy) {
                item(key = "progress") {
                    TaskProgressPanel(
                        title = if (state.scanning) "正在扫描启动项" else "正在处理启动项",
                        progress = state.progress,
                        home = home,
                    )
                }
            }
            state.error?.let { item(key = "error") { Banner("操作失败", it, BannerTone.Error) } }
            state.info?.let { item(key = "info") { Banner("启动项操作结果", it, BannerTone.Info) } }
            for ((index, warning) in state.warnings.withIndex()) {
                item(key = "warning-$index") { Banner("平台说明", warning, BannerTone.Info) }
            }
            if (items.isEmpty() && !busy) {
                item(key = "empty") {
                    if (state.items == null) {
                        EmptyPanel("尚未扫描", "点击“扫描启动项”，检查本机用户启动应用与服务。")
                    } else {
                        EmptyPanel("没有发现可列出的启动项", "当前平台的启动目录中没有可读取的应用或服务配置。")
                    }
                }
            }
            if (items.isNotEmpty()) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard("启动项", items.size.toString(), "用户与系统位置", modifier = Modifier.weight(1f))
                        StatCard("当前启用", enabledCount.toString(), "扫描到的启用项目", accent = LemonPositive, modifier = Modifier.weight(1f))
                        StatCard("已选项目", selected.size.toString(), "默认未勾选", accent = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(1f))
                    }
                }
                item(key = "actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Center,
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "停用会保留配置并改名为 .disabled 或移动到备份位置；只读系统项目仅可查看",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy) {
                            val allSelected = selected.isNotEmpty() && items.filter { it.canDisable || it.canEnable || it.canRemove }.all { it.id in state.selected }
                            TextButton(onClick = { if (allSelected) controller.clearSelection() else controller.selectAll() }) {
                                Text(if (allSelected) "取消全选" else "全选可操作项")
                            }
                        }
                        Button(
                            elevation = 0.dp,
                            onClick = { controller.requestEnable() },
                            enabled = selected.any { it.canEnable && !it.enabled } && !busy,
                        ) { Text("启用") }
                        Button(
                            elevation = 0.dp,
                            onClick = { controller.requestDisable() },
                            enabled = selected.any { it.canDisable && it.enabled } && !busy,
                        ) { Text("停用") }
                        Button(
                            elevation = 0.dp,
                            onClick = { controller.requestRemove() },
                            enabled = selected.any { it.canRemove } && !busy,
                        ) { Text("移除") }
                    }
                }
                items(items.size, key = { index -> items[index].id }) { index ->
                    val item = items[index]
                    val checked = item.id in state.selected
                    LemonCard(modifier = Modifier.fillMaxWidth()) {
                        SelectableRow(
                            checked = checked,
                            onCheckedChange = { next -> controller.toggleSelected(item.id, next) },
                            enabled = !busy,
                            label = "选择启动项 ${item.name}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { next -> controller.toggleSelected(item.id, next) },
                                enabled = !busy,
                            )
                            Column(modifier = Modifier.weight(1f).padding(start = 8.dp), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                                    Text(item.name, style = MaterialTheme.typography.titleSmall)
                                    Tag(if (item.enabled) "已启用" else "已停用", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                                    Tag(scopeLabel(item.scope), MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (!item.canDisable && !item.canEnable && !item.canRemove) {
                                        Tag("只读", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text(
                                    FileOps.displayPath(item.path, home),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                if (item.detail.isNotBlank()) {
                                    Text(item.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                            Text(kindLabel(item.kind), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        if (state.showConfirm && pending != null) {
            val eligible = selected.count { it.supports(pending) }
            ConfirmDialog(
                title = "确认${actionVerb(pending)}启动项",
                message = when (pending) {
                    StartupItemAction.Disable ->
                        "将停用 $eligible 个启动项，配置文件会保留并改名为 .disabled 或移动到备份位置，是否继续？"
                    StartupItemAction.Enable ->
                        "将启用 $eligible 个启动项，恢复原文件名或注册表 Run 位置，是否继续？"
                    StartupItemAction.Remove ->
                        "将移除 $eligible 个启动项：启动配置文件移入系统废纸篓，注册表项会被删除，是否继续？"
                },
                confirmLabel = actionVerb(pending),
                onConfirm = { controller.confirmAction() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
    }
}

private fun scopeLabel(scope: StartupItemScope): String = when (scope) {
    StartupItemScope.User -> "用户"
    StartupItemScope.System -> "系统"
    StartupItemScope.Registry -> "注册表"
}

private fun kindLabel(kind: StartupItemKind): String = when (kind) {
    StartupItemKind.Application -> "应用"
    StartupItemKind.Service -> "服务"
    StartupItemKind.LoginItem -> "登录项"
}
