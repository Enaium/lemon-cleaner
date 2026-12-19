package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.LazyColumn
import cn.enaium.compencil.foundation.horizontalScroll
import cn.enaium.compencil.foundation.rememberScrollState
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Insets
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.Checkbox
import cn.enaium.compencil.material3.HorizontalDivider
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
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.weight
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.util.formatBytes
import cn.enaium.lemon.util.quickDirectories

@Composable
fun DuplicatesPage(home: String, controller: DuplicatesController) {
    val state = controller.state.value
    val groups = state.groups.orEmpty()
    val selectedTargets = groups.flatMap { group ->
        group.files.filter { it in state.selected }.map { group.size to it }
    }
    val selectedSize = selectedTargets.sumOf { it.first }
    val totalFiles = groups.sumOf { it.files.size }
    val wastedBytes = groups.sumOf { it.wastedBytes }
    val quickDirs = remember { quickDirectories(home) }
    val busy = state.scanning || state.cleaning

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
        ) {
            item(key = "header") {
                PageHeader(
                    title = "重复文件清理",
                    subtitle = "先按文件大小筛选，再逐块比对文件内容，找出完全相同的文件",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.cleaning -> OutlinedButton(onClick = { controller.cancelClean() }) { Text("停止清理") }
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) { Text(if (groups.isEmpty()) "开始扫描" else "重新扫描") }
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
                        for (kb in listOf(1, 64, 1024)) {
                            val label = if (kb >= 1024) "${kb / 1024} MB" else "$kb KB"
                            if (state.minKb == kb) {
                                Button(elevation = 0.dp, 
                                    onClick = { controller.setMinKb(kb) },
                                    enabled = !busy,
                                ) { Text(label) }
                            } else {
                                OutlinedButton(
                                    onClick = { controller.setMinKb(kb) },
                                    enabled = !busy,
                                ) { Text(label) }
                            }
                        }
                    }
                }
            }

            if (state.scanning) {
                item(key = "scan-progress") {
                    TaskProgressPanel(
                        title = "正在扫描重复文件",
                        progress = state.scanProgress,
                        home = home,
                        onCancel = { controller.cancelScan() },
                    )
                }
            }
            if (state.cleaning) {
                item(key = "clean-progress") {
                    TaskProgressPanel(
                        title = "正在删除重复文件",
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
                    "已释放 ${formatBytes(report.freedBytes)} 磁盘空间。"
                } else {
                    report.failures.take(3).joinToString("\n") { "· ${it.path}（${it.reason}）" }
                }
                item(key = "last-clean") {
                    Banner(
                        "已删除 ${report.removedCount} 个重复文件，释放 ${formatBytes(report.freedBytes)}",
                        detail,
                        if (report.failures.isEmpty()) BannerTone.Success else BannerTone.Info,
                    )
                }
            }

            if (state.groups == null && !busy) {
                item(key = "empty") {
                    EmptyPanel("尚未扫描", "选择目录后开始扫描，系统会先按文件大小筛选，再逐块比对文件内容。")
                }
            } else if (groups.isEmpty() && !busy) {
                item(key = "empty") {
                    EmptyPanel("没有找到重复文件", "目录中没有发现内容完全相同且超过最小文件大小的文件。")
                }
            }
            if (groups.isNotEmpty()) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard("重复组", "${groups.size} 组", "共 $totalFiles 个文件", modifier = Modifier.weight(1f))
                        StatCard(
                            "可节省空间",
                            formatBytes(wastedBytes),
                            "每个重复组保留一份时",
                            accent = LemonPositive,
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            "已选删除",
                            formatBytes(selectedSize),
                            "${selectedTargets.size} 个重复副本",
                            accent = MaterialTheme.colorScheme.tertiary,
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
                            "默认未勾选，请确认重复副本后再删除",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy) {
                            val hasSelection = state.selected.isNotEmpty()
                            TextButton(
                                onClick = { if (hasSelection) controller.clearSelection() else controller.selectDuplicates() },
                            ) { Text(if (hasSelection) "取消选择" else "选择重复副本") }
                        }
                        Button(elevation = 0.dp, 
                            onClick = { controller.requestDelete() },
                            enabled = selectedSize > 0L && !busy,
                        ) { Text("移入废纸篓 (${formatBytes(selectedSize)})") }
                    }
                }
                items(groups.size, key = { index -> "group-${groups[index].files.first()}-${groups[index].size}" }) { index ->
                    val group = groups[index]
                    LemonCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = VerticalArrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Center,
                                horizontalArrangement = HorizontalArrangement.spacedBy(10.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                    Text("重复组 · ${group.files.size} 个文件", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "内容完全一致 · 每个 ${formatBytes(group.size)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    "可释放 ${formatBytes(group.wastedBytes)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            HorizontalDivider()
                            for ((fileIndex, path) in group.files.withIndex()) {
                                val checked = path in state.selected
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Center,
                                    horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { next -> controller.toggleSelected(path, next) },
                                        enabled = !busy,
                                    )
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                        Row(verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                                            Text(FileOps.basename(path), style = MaterialTheme.typography.bodyMedium)
                                            if (fileIndex == 0) {
                                                Tag(
                                                    "建议保留",
                                                    MaterialTheme.colorScheme.secondaryContainer,
                                                    MaterialTheme.colorScheme.onSecondaryContainer,
                                                )
                                            }
                                        }
                                        Text(
                                            FileOps.displayPath(path, home),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.showConfirm) {
            ConfirmDialog(
                title = "确认删除重复文件",
                message = "将选中的 ${selectedTargets.size} 个文件移入系统废纸篓，释放约 ${formatBytes(selectedSize)}。\n是否继续？",
                confirmLabel = "删除",
                onConfirm = { controller.confirmDelete() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
    }
}
