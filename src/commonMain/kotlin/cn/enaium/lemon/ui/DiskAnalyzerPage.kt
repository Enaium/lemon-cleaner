package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.ScrollState
import cn.enaium.compencil.foundation.horizontalScroll
import cn.enaium.compencil.foundation.rememberScrollState
import cn.enaium.compencil.foundation.verticalScroll
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.LinearProgressIndicator
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedButton
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.key
import cn.enaium.compencil.runtime.mutableStateOf
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.SemanticsRole
import cn.enaium.compencil.ui.Spacer
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.clickable
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.height
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.semantics
import cn.enaium.compencil.ui.weight
import cn.enaium.lemon.engine.DiskEntry
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.util.formatBytes
import cn.enaium.lemon.util.getValue
import cn.enaium.lemon.util.quickDirectories
import cn.enaium.lemon.util.setValue

private const val DISK_ENTRY_PAGE_SIZE = 120

@Composable
fun DiskAnalyzerPage(
    home: String,
    controller: DiskController,
    scrollState: ScrollState? = null,
) {
    val state = controller.state.value
    val entries = state.entries.orEmpty()
    val totalSize = entries.sumOf { it.size }
    val quickDirs = remember { quickDirectories(home) }
    val normalizedCurrent = FileOps.normalizePath(state.currentPath)
    val normalizedRoot = state.analysisRoot?.let { FileOps.normalizePath(it) }
    val canGoUp = normalizedRoot != null && normalizedCurrent != normalizedRoot &&
        normalizedCurrent.startsWith("$normalizedRoot/")
    val parentPath = if (canGoUp) FileOps.dirname(normalizedCurrent) else ""
    val pageScroll = scrollState ?: remember(state.currentPath) { ScrollState() }
    var visibleCount by remember(state.currentPath) { mutableStateOf(DISK_ENTRY_PAGE_SIZE) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 18.dp)
            .verticalScroll(pageScroll),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
        ) {
            PageHeader(
                title = "磁盘分析",
                subtitle = "TreeMap 视图 · 点击文件夹直接查看已缓存结果，不会重复扫描",
                actions = {
                    if (state.scanning) {
                        OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止分析") }
                    } else {
                        Button(elevation = 0.dp, onClick = { controller.analyze() }) { Text("分析当前目录") }
                    }
                },
            )

            InfoCard {
                LabeledPathField(
                    value = state.currentPath,
                    onValueChange = { controller.setPath(it) },
                    label = "目录路径",
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !state.scanning,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Center,
                ) {
                    for (dir in quickDirs) {
                        OutlinedButton(
                            onClick = { controller.open(dir.path) },
                            enabled = !state.scanning,
                        ) { Text(dir.label) }
                    }
                    if (parentPath.isNotEmpty() && parentPath != normalizedCurrent) {
                        OutlinedButton(
                            onClick = { controller.open(parentPath) },
                            enabled = !state.scanning,
                            modifier = Modifier.semantics {
                                role = SemanticsRole.Button
                                label = "上级目录"
                                onClick = { controller.open(parentPath) }
                            },
                        ) { Text("上级目录") }
                    }
                }
            }

            if (state.scanning) {
                DiskProgressPanel(controller, home)
            }
            state.error?.let { Banner("分析失败", it, BannerTone.Error) }
            state.info?.let { Banner(it, null, BannerTone.Info) }

            if (entries.isEmpty() && !state.scanning) {
                if (state.entries == null) {
                    EmptyPanel("尚未分析", "点击“分析当前目录”，一次遍历后会缓存所有子目录大小；点击任意文件夹可立即查看，无需重新扫描。")
                } else {
                    EmptyPanel("目录为空", "该目录下没有可分析的文件或文件夹。")
                }
            }
            if (entries.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                    StatCard(
                        "当前目录",
                        FileOps.basename(state.currentPath).ifEmpty { "/" },
                        FileOps.displayPath(state.currentPath, home),
                        modifier = Modifier.weight(1f),
                    )
                    StatCard(
                        "直接子项",
                        "${entries.size} 项",
                        "${entries.count { it.isDirectory }} 个文件夹 · ${entries.count { !it.isDirectory }} 个文件",
                        accent = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f),
                    )
                    StatCard(
                        "占用空间",
                        formatBytes(totalSize),
                        if (state.usingCache) "来自已缓存结果" else "按体积从大到小排列",
                        accent = LemonPositive,
                        modifier = Modifier.weight(1f),
                    )
                }

                val slice = remember(entries) { buildTreemapSlice(entries) }
                InfoCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Center,
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "TreeMap 空间分布",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "面积 = 大小 · 点击文件夹进入",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box(modifier = Modifier.fillMaxWidth().height(280.dp)) {
                        DiskTreemap(
                            slice = slice,
                            onOpenDirectory = { path -> controller.open(path) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Text(
                        if (state.usingCache) {
                            "当前结果来自上次分析缓存，点击文件夹可直接查看；需要最新数据时点击“分析当前目录”。"
                        } else {
                            "所有子目录大小已缓存，点击 TreeMap 或下方列表中的文件夹可立即进入，不会重新扫描。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Center,
                    horizontalArrangement = HorizontalArrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "点击文件夹可继续向下查看（使用缓存，无需等待）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (parentPath.isNotEmpty() && parentPath != normalizedCurrent) {
                        OutlinedButton(
                            onClick = { controller.open(parentPath) },
                            enabled = !state.scanning,
                            modifier = Modifier.semantics {
                                role = SemanticsRole.Button
                                label = "返回上级"
                                onClick = { controller.open(parentPath) }
                            },
                        ) { Text("返回上级") }
                    }
                }

                val shownEntries = if (entries.size > visibleCount) entries.take(visibleCount) else entries
                for (entry in shownEntries) {
                    key(entry.path) {
                        DiskEntryRow(
                            entry = entry,
                            totalSize = totalSize,
                            scanning = state.scanning,
                            onOpen = { controller.open(entry.path) },
                        )
                    }
                }
                if (entries.size > shownEntries.size) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Center,
                        horizontalArrangement = HorizontalArrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "已显示 ${shownEntries.size} / ${entries.size} 项",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                visibleCount = minOf(entries.size, visibleCount + DISK_ENTRY_PAGE_SIZE)
                            },
                            modifier = Modifier.semantics {
                                role = SemanticsRole.Button
                                label = "显示更多目录项"
                                onClick = {
                                    visibleCount = minOf(entries.size, visibleCount + DISK_ENTRY_PAGE_SIZE)
                                }
                            },
                        ) { Text("显示更多") }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun DiskEntryRow(
    entry: DiskEntry,
    totalSize: Long,
    scanning: Boolean,
    onOpen: () -> Unit,
) {
    val ratio = if (totalSize > 0L) (entry.size.toFloat() / totalSize.toFloat()).coerceIn(0f, 1f) else 0f
    LemonCard(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (entry.isDirectory) {
                        Modifier
                            .clickable(enabled = !scanning) { onOpen() }
                            .semantics {
                                role = SemanticsRole.Button
                                label = "进入文件夹 ${entry.name}"
                                onClick = { onOpen() }
                            }
                    } else {
                        Modifier
                    },
                )
                .padding(12.dp),
            verticalArrangement = VerticalArrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Center,
                horizontalArrangement = HorizontalArrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                    Text(entry.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (entry.isDirectory) "文件夹 · 点击查看（缓存）" else "文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    formatBytes(entry.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp),
                progress = ratio,
                color = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

/** Reads only the isolated progress state so periodic updates never recompose result lists. */
@Composable
private fun DiskProgressPanel(controller: DiskController, home: String) {
    val progress = controller.progress.value
    TaskProgressPanel(
        title = "正在统计目录空间",
        progress = progress,
        home = home,
        onCancel = { controller.cancelScan() },
    )
}
