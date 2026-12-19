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
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.util.formatBytes

@Composable
fun UninstallerPage(platform: LemonPlatform, home: String, controller: UninstallerController) {
    val state = controller.state.value
    val apps = state.apps.orEmpty()
    val selectedApps = apps.filter { it.appPath in state.selected }
    val selectedLeftovers = selectedApps.sumOf { app -> app.leftovers.size }
    val selectedSize = selectedApps.sumOf { it.totalSize }
    val selectedRegistryCount = selectedApps.count { it.registryKeyPath != null || it.additionalRegistryEntries.isNotEmpty() }
    val busy = state.scanning || state.cleaning
    val trashName = if (platform == LemonPlatform.Windows) "系统回收站" else "系统废纸篓"
    val sourceDescription = if (platform == LemonPlatform.Windows) "来自应用目录与卸载注册表" else "来自系统常用应用目录"

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
        ) {
            item(key = "header") {
                PageHeader(
                    title = "应用卸载",
                    subtitle = "卸载应用并一并清理其配置、缓存与残留文件",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.cleaning -> OutlinedButton(onClick = { controller.cancelClean() }) { Text("停止卸载") }
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) { Text(if (apps.isEmpty()) "扫描应用" else "重新扫描") }
                        }
                    },
                )
            }

            if (state.scanning) {
                item(key = "scan-progress") {
                    TaskProgressPanel(
                        title = "正在扫描已安装的应用",
                        progress = state.scanProgress,
                        home = home,
                        onCancel = { controller.cancelScan() },
                    )
                }
            }
            if (state.cleaning) {
                item(key = "clean-progress") {
                    TaskProgressPanel(
                        title = "正在卸载应用",
                        progress = state.cleanProgress,
                        home = home,
                        onCancel = { controller.cancelClean() },
                    )
                }
            }
            state.error?.let { item(key = "error") { Banner("操作失败", it, BannerTone.Error) } }
            state.info?.let { item(key = "info") { Banner(it, "扫描结果已保留，可随时继续查看。", BannerTone.Info) } }
            state.lastClean?.let { report ->
                val detail = if (report.failures.isEmpty()) {
                    val doneLabel = if (platform == LemonPlatform.Windows) {
                        "应用文件与卸载注册信息已处理"
                    } else {
                        "应用及其残留文件已删除"
                    }
                    "$doneLabel，共释放 ${formatBytes(report.freedBytes)}。"
                } else {
                    "释放 ${formatBytes(report.freedBytes)}，以下路径需要管理员权限或无法删除：\n" +
                        report.failures.take(3).joinToString("\n") { "· ${it.path}（${it.reason}）" }
                }
                item(key = "last-clean") {
                    Banner(
                        "已移除 ${report.removedCount} 项目标",
                        detail,
                        if (report.failures.isEmpty()) BannerTone.Success else BannerTone.Info,
                    )
                }
            }

            if (apps.isEmpty() && !busy) {
                item(key = "empty") {
                    if (state.apps == null) {
                        EmptyPanel("尚未扫描", "点击“扫描应用”，查找${platform.displayName}上已安装的应用及其残留文件。")
                    } else {
                        EmptyPanel(
                            "没有找到已安装的应用",
                            if (platform == LemonPlatform.Windows) {
                                "常见应用目录和卸载注册表中没有发现可卸载的应用程序。"
                            } else {
                                "常见应用目录下没有发现可卸载的应用程序。"
                            },
                        )
                    }
                }
            }
            if (apps.isNotEmpty()) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard("已安装应用", "${apps.size} 个", sourceDescription, modifier = Modifier.weight(1f))
                        StatCard(
                            "已选应用",
                            "${selectedApps.size} 个",
                            "附带 $selectedLeftovers 个残留文件",
                            accent = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            "预计释放",
                            formatBytes(selectedSize),
                            "包含应用本体与残留数据",
                            accent = LemonPositive,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                item(key = "actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Center,
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "默认未勾选，请确认后再卸载应用及其残留文件",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy) {
                            val allSelected = apps.isNotEmpty() && apps.all { it.appPath in state.selected }
                            TextButton(
                                onClick = { if (allSelected) controller.clearSelection() else controller.selectAll() },
                            ) { Text(if (allSelected) "取消全选" else "全选") }
                        }
                        Button(elevation = 0.dp,
                            onClick = { controller.requestUninstall() },
                            enabled = selectedApps.isNotEmpty() && !busy,
                        ) { Text("卸载选中 (${formatBytes(selectedSize)})") }
                    }
                }
                items(apps.size, key = { index -> apps[index].appPath }) { index ->
                    val app = apps[index]
                    val checked = app.appPath in state.selected
                    LemonCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectableRow(
                            checked = checked,
                            onCheckedChange = { next -> controller.toggleSelected(app.appPath, next) },
                            enabled = !busy,
                            label = "选择应用 ${app.name}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { next -> controller.toggleSelected(app.appPath, next) },
                                enabled = !busy,
                            )
                            Column(modifier = Modifier.weight(1f).padding(start = 8.dp), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                Text(app.name, style = MaterialTheme.typography.titleSmall)
                                if (app.publisher.isNotBlank() || app.version.isNotBlank() || app.isMsi) {
                                    val meta = listOfNotNull(
                                        app.publisher.takeIf { it.isNotBlank() },
                                        app.version.takeIf { it.isNotBlank() }?.let { "v$it" },
                                        "MSI".takeIf { app.isMsi },
                                    ).joinToString(" · ")
                                    Text(
                                        meta,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                Text(
                                    if (app.isRegistryOnly && app.registryKeyPath != null) {
                                        "卸载注册表项 · ${app.registryKeyPath}"
                                    } else {
                                        FileOps.displayPath(app.appPath, home)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                if (app.leftovers.isNotEmpty()) {
                                    Text(
                                        "残留文件 ${app.leftovers.size} 项 · ${formatBytes(app.leftovers.sumOf { it.size })}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    for (leftover in app.leftovers.take(2)) {
                                        Text(
                                            FileOps.displayPath(leftover.path, home),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    if (app.leftovers.size > 2) {
                                        Text(
                                            "… 另有 ${app.leftovers.size - 2} 个残留位置",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    Text(
                                        if (app.isRegistryOnly) "未发现关联的残留文件，将仅清理卸载注册信息" else "未发现残留文件",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Text(formatBytes(app.totalSize), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        if (state.showConfirm) {
            val registryHint = if (selectedRegistryCount > 0) "，并清理 $selectedRegistryCount 项卸载注册信息" else ""
            ConfirmDialog(
                title = "确认卸载应用",
                message = "将卸载 ${selectedApps.size} 个应用，并把应用本体及 $selectedLeftovers 个残留文件移入$trashName（约 ${formatBytes(selectedSize)}）$registryHint。\n系统目录可能需要管理员权限，是否继续？",
                confirmLabel = "卸载",
                onConfirm = { controller.confirmUninstall() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
    }
}
