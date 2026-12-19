package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.LazyColumn
import cn.enaium.compencil.foundation.horizontalScroll
import cn.enaium.compencil.foundation.rememberScrollState
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Insets
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.Checkbox
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedButton
import cn.enaium.compencil.material3.TextButton
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.Spacer
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.weight
import cn.enaium.compencil.ui.width
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.util.formatBytes
import cn.enaium.lemon.util.quickDirectories

@Composable
fun BigFilesPage(platform: LemonPlatform, home: String, tempDir: String, controller: BigFilesController) {
    val state = controller.state.value
    val results = state.results.orEmpty()
    val selectedEntries = results.filter { it.path in state.selected }
    val selectedSize = selectedEntries.sumOf { it.size }
    val quickDirs = remember { quickDirectories(home) }
    val busy = state.scanning || state.cleaning || state.moving

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
        ) {
            item(key = "header") {
                PageHeader(
                    title = "大文件清理",
                    subtitle = "查找指定目录中体积较大的文件，按大小排序后选择性删除",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.cleaning -> OutlinedButton(onClick = { controller.cancelClean() }) { Text("停止清理") }
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) { Text(if (results.isEmpty()) "开始扫描" else "重新扫描") }
                        }
                    },
                )
            }

            item(key = "controls") {
                InfoCard {
                    LabeledPathField(
                        value = state.root,
                        onValueChange = { controller.setRoot(it) },
                        label = "扫描目录",
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Center,
                    ) {
                        Text("常用目录", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        for (dir in quickDirs) {
                            OutlinedButton(
                                onClick = { controller.setRoot(dir.path) },
                                enabled = !busy,
                            ) { Text(dir.label) }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Center,
                    ) {
                        Text("最小文件", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        for (mb in listOf(50, 100, 500)) {
                            if (state.thresholdMb == mb) {
                                Button(elevation = 0.dp, 
                                    onClick = { controller.setThresholdMb(mb) },
                                    enabled = !busy,
                                ) { Text("$mb MB") }
                            } else {
                                OutlinedButton(
                                    onClick = { controller.setThresholdMb(mb) },
                                    enabled = !busy,
                                ) { Text("$mb MB") }
                            }
                        }
                    }
                }
            }

            if (state.scanning) {
                item(key = "scan-progress") {
                    TaskProgressPanel(
                        title = "正在扫描大文件",
                        progress = state.scanProgress,
                        home = home,
                        onCancel = { controller.cancelScan() },
                    )
                }
            }
            if (state.cleaning) {
                item(key = "clean-progress") {
                    TaskProgressPanel(
                        title = "正在删除大文件",
                        progress = state.cleanProgress,
                        home = home,
                        onCancel = { controller.cancelClean() },
                    )
                }
            }
            if (state.moving) {
                item(key = "move-progress") {
                    TaskProgressPanel(
                        title = "正在搬家",
                        progress = state.moveProgress,
                        home = home,
                        onCancel = { controller.cancelMove() },
                    )
                }
            }
            state.error?.let { item(key = "error") { Banner("操作失败", it, BannerTone.Error) } }
            state.info?.let { item(key = "info") { Banner(it, "扫描结果已保留，可随时继续查看。", BannerTone.Info) } }
            state.lastClean?.let { report ->
                val detail = if (report.failures.isEmpty()) {
                    "已释放 ${formatBytes(report.freedBytes)} 磁盘空间。"
                } else {
                    report.failures.take(3).joinToString("\n") { "· ${it.path}（${it.reason}）" }
                }
                item(key = "last-clean") {
                    Banner(
                        "已删除 ${report.removedCount} 个文件，释放 ${formatBytes(report.freedBytes)}",
                        detail,
                        if (report.failures.isEmpty()) BannerTone.Success else BannerTone.Info,
                    )
                }
            }

            if (results.isEmpty() && !busy) {
                item(key = "empty") {
                    if (state.results == null) {
                        EmptyPanel("尚未扫描", "填写扫描目录并选择最小文件大小，然后点击“开始扫描”。")
                    } else {
                        EmptyPanel("没有找到大文件", "目录中没有超过 ${state.thresholdMb} MB 的文件，可降低阈值重试。")
                    }
                }
            }
            if (results.isNotEmpty()) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard("找到文件", "${results.size} 个", "阈值 ${state.thresholdMb} MB", modifier = Modifier.weight(1f))
                        StatCard(
                            "文件总大小",
                            formatBytes(results.sumOf { it.size }),
                            "按体积从大到小排列",
                            accent = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            "已选大小",
                            formatBytes(selectedSize),
                            "已选 ${selectedEntries.size} 个文件",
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
                            "默认未勾选，请确认文件不再需要后再删除",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy) {
                            val allSelected = results.isNotEmpty() && state.selected.size == results.size
                            TextButton(
                                onClick = { if (allSelected) controller.clearSelection() else controller.selectAll() },
                            ) { Text(if (allSelected) "取消全选" else "全选") }
                        }
                        Button(elevation = 0.dp,
                            onClick = { controller.requestDelete() },
                            enabled = selectedSize > 0L && !busy,
                        ) { Text("移入废纸篓 (${formatBytes(selectedSize)})") }
                    }
                }
                item(key = "move") {
                    InfoCard {
                        LabeledPathField(
                            value = state.moveDestination,
                            onValueChange = { controller.setMoveDestination(it) },
                            label = "搬家目标目录",
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Center,
                            horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "移动成功后才会移除源文件，可用于外置磁盘或其他目录。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = { controller.requestMove() },
                                enabled = selectedSize > 0L && state.moveDestination.isNotBlank() && !busy,
                            ) { Text("搬家选中") }
                        }
                    }
                }
                items(results.size, key = { index -> results[index].path }) { index ->
                    val entry = results[index]
                    val checked = entry.path in state.selected
                    LemonCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectableRow(
                            checked = checked,
                            onCheckedChange = { next -> controller.toggleSelected(entry.path, next) },
                            enabled = !busy,
                            label = "选择文件 ${entry.path}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { next -> controller.toggleSelected(entry.path, next) },
                                enabled = !busy,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                Text(FileOps.basename(entry.path), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    FileOps.displayPath(entry.path, home),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(formatBytes(entry.size), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        if (state.showConfirm) {
            ConfirmDialog(
                title = "确认移入废纸篓",
                message = "将选中的 ${selectedEntries.size} 个文件移入系统废纸篓，释放约 ${formatBytes(selectedSize)}。\n是否继续？",
                confirmLabel = "移入废纸篓",
                onConfirm = { controller.confirmDelete() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
        if (state.showMoveConfirm) {
            val destination = FileOps.expandTilde(state.moveDestination.trim(), home)
            ConfirmDialog(
                title = "确认搬家",
                message = "将移动选中的 ${selectedEntries.size} 个文件到：\n$destination\n源文件只有在移动成功后才会移除，是否继续？",
                confirmLabel = "开始搬家",
                danger = false,
                onConfirm = { controller.confirmMove() },
                onDismiss = { controller.dismissMoveConfirm() },
            )
        }
    }
}
