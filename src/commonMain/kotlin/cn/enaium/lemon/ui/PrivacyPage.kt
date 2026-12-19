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
import cn.enaium.lemon.util.formatBytes

@Composable
fun PrivacyPage(platform: cn.enaium.lemon.platform.LemonPlatform, home: String, tempDir: String, controller: PrivacyController) {
    val state = controller.state.value
    val entries = state.entries.orEmpty()
    val selectedEntries = entries.filter { it.entry.id in state.selected }
    val selectedTargets = selectedEntries.flatMap { it.targets }
    val selectedSize = selectedTargets.sumOf { it.size }
    val browsers = entries.map { it.entry.browser }.distinct()
    val busy = state.scanning || state.cleaning

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
        ) {
            item(key = "header") {
                PageHeader(
                    title = "隐私清理",
                    subtitle = "清理浏览器缓存、Cookies 与历史记录",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.cleaning -> OutlinedButton(onClick = { controller.cancelClean() }) { Text("停止清理") }
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) { Text(if (entries.isEmpty()) "开始扫描" else "重新扫描") }
                        }
                    },
                )
            }

            if (state.scanning) {
                item(key = "scan-progress") {
                    TaskProgressPanel(
                        title = "正在扫描浏览器痕迹",
                        progress = state.scanProgress,
                        home = home,
                        onCancel = { controller.cancelScan() },
                    )
                }
            }
            if (state.cleaning) {
                item(key = "clean-progress") {
                    TaskProgressPanel(
                        title = "正在清理浏览器痕迹",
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
                        "已清理 ${report.removedCount} 项浏览器痕迹，释放 ${formatBytes(report.freedBytes)}",
                        detail,
                        if (report.failures.isEmpty()) BannerTone.Success else BannerTone.Info,
                    )
                }
            }

            if (entries.isEmpty() && !busy) {
                item(key = "empty") {
                    if (state.entries == null) {
                        EmptyPanel("尚未扫描", "点击“开始扫描”，检测本机浏览器缓存、Cookies 与历史记录。")
                    } else {
                        EmptyPanel("没有发现浏览器痕迹", "常见浏览器的缓存、Cookies 与历史记录路径下没有可清理内容。")
                    }
                }
            }
            if (entries.isNotEmpty()) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard("发现痕迹", "${entries.size} 项", "覆盖 ${browsers.size} 款浏览器", modifier = Modifier.weight(1f))
                        StatCard(
                            "已选清理",
                            formatBytes(selectedSize),
                            "${selectedEntries.size} 项已勾选",
                            accent = LemonPositive,
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            "涉及浏览器",
                            browsers.size.toString(),
                            browsers.joinToString(" / "),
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
                            "默认未勾选；清理后 Cookies 与历史记录无法恢复",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy) {
                            val allSelected = entries.isNotEmpty() && entries.all { it.entry.id in state.selected }
                            TextButton(
                                onClick = { if (allSelected) controller.clearSelection() else controller.selectAll() },
                            ) { Text(if (allSelected) "取消全选" else "全选") }
                        }
                        Button(elevation = 0.dp, 
                            onClick = { controller.requestClean() },
                            enabled = selectedSize > 0L && !busy,
                        ) { Text("清理选中 (${formatBytes(selectedSize)})") }
                    }
                }
                items(entries.size, key = { index -> entries[index].entry.id }) { index ->
                    val scanEntry = entries[index]
                    val checked = scanEntry.entry.id in state.selected
                    LemonCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectableRow(
                            checked = checked,
                            onCheckedChange = { next -> controller.toggleSelected(scanEntry.entry.id, next) },
                            enabled = !busy,
                            label = "选择 ${scanEntry.entry.browser} ${scanEntry.entry.title}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { next -> controller.toggleSelected(scanEntry.entry.id, next) },
                                enabled = !busy,
                            )
                            Column(modifier = Modifier.weight(1f).padding(start = 8.dp), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                                    Text(scanEntry.entry.browser, style = MaterialTheme.typography.titleSmall)
                                    Tag(scanEntry.entry.title, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    "${scanEntry.targets.size} 个目标 · ${formatBytes(scanEntry.size)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                for (target in scanEntry.targets.take(2)) {
                                    Text(
                                        FileOps.displayPath(target.path, home),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                if (scanEntry.targets.size > 2) {
                                    Text(
                                        "… 另有 ${scanEntry.targets.size - 2} 个目标",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Text(formatBytes(scanEntry.size), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        if (state.showConfirm) {
            ConfirmDialog(
                title = "确认清理隐私痕迹",
                message = "将选中的 ${selectedEntries.size} 项浏览器缓存、Cookies 或历史记录移入系统废纸篓（约 ${formatBytes(selectedSize)}）。\n是否继续？",
                confirmLabel = "清理",
                onConfirm = { controller.confirmClean() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
    }
}
