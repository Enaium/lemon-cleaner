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
import cn.enaium.compencil.runtime.mutableStateOf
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
import cn.enaium.lemon.engine.CleanReport
import cn.enaium.lemon.engine.CleanTarget
import cn.enaium.lemon.engine.CleanSafety
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.engine.SimilarPhotoGroup
import cn.enaium.lemon.engine.scanSimilarPhotos
import cn.enaium.lemon.engine.deleteTargetsChecked
import cn.enaium.lemon.util.formatBytes
import cn.enaium.lemon.util.quickDirectories
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val MAX_VISIBLE_ENTRIES_PER_GROUP = 100

data class SimilarPhotosUiState(
    val root: String,
    val scanning: Boolean = false,
    val scanProgress: ProgressState = ProgressState(),
    val groups: List<SimilarPhotoGroup>? = null,
    val selected: Set<String> = emptySet(),
    val showConfirm: Boolean = false,
    val cleaning: Boolean = false,
    val cleanProgress: ProgressState = ProgressState(),
    val lastClean: CleanReport? = null,
    val error: String? = null,
    val info: String? = null,
)

/** Coordinates bounded photo scanning and the explicitly selected cleanup targets. */
class SimilarPhotosController(
    private val home: String,
    private val safety: CleanSafety,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(SimilarPhotosUiState(root = home))
    private var cancelScanRequested = false
    private var cancelCleanRequested = false

    fun setRoot(value: String) {
        state.value = state.value.copy(root = value)
    }

    fun toggleSelected(path: String, selected: Boolean) {
        val groups = state.value.groups.orEmpty()
        if (selected && groups.none { group -> group.entries.any { it.path == path } }) return
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + path else state.value.selected - path,
        )
    }

    /** Selects every entry after the deterministic first entry in each group. */
    fun selectDuplicates() {
        val selected = state.value.groups.orEmpty()
            .flatMap { group -> group.entries.drop(1).map { it.path } }
            .toSet()
        state.value = state.value.copy(selected = selected)
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet())
    }

    fun scan() {
        if (state.value.scanning || state.value.cleaning) return
        val requestedRoot = state.value.root.trim()
        val root = FileOps.expandTilde(requestedRoot, home).trim()
        if (root.isEmpty()) {
            state.value = state.value.copy(error = "请输入要扫描的目录")
            return
        }
        cancelScanRequested = false
        state.value = state.value.copy(
            scanning = true,
            scanProgress = ProgressState(active = true, label = "正在准备扫描相似照片", path = root),
            groups = null,
            selected = emptySet(),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = scanSimilarPhotos(
                    root = root,
                    onProgress = { info -> state.value = state.value.copy(scanProgress = info.toProgressState()) },
                    isCancelled = { cancelScanRequested },
                )
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    groups = report.groups,
                    selected = emptySet(),
                    info = when {
                        cancelScanRequested -> "扫描已停止"
                        report.truncated -> "结果较多，仅显示前 1000 个相似组"
                        else -> null
                    },
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    error = t.message?.takeIf { it.isNotBlank() } ?: "扫描失败",
                )
            }
        }
    }

    fun cancelScan() {
        if (state.value.scanning) cancelScanRequested = true
    }

    fun requestDelete() {
        if (state.value.selected.isNotEmpty() && !state.value.cleaning && !state.value.scanning) {
            state.value = state.value.copy(showConfirm = true)
        }
    }

    fun dismissConfirm() {
        state.value = state.value.copy(showConfirm = false)
    }

    fun cancelClean() {
        if (state.value.cleaning) cancelCleanRequested = true
    }

    fun confirmDelete() {
        val current = state.value
        val root = FileOps.expandTilde(current.root.trim(), home)
        val targets = current.groups.orEmpty()
            .flatMap { group ->
                group.entries
                    .filter { it.path in current.selected }
                    .map { entry -> CleanTarget(entry.path, entry.size, isDirectory = false) }
            }
            .distinctBy { FileOps.canonicalize(it.path) }
        state.value = current.copy(showConfirm = false)
        if (targets.isEmpty() || state.value.cleaning || state.value.scanning) return

        cancelCleanRequested = false
        state.value = state.value.copy(
            cleaning = true,
            cleanProgress = ProgressState(active = true, label = "正在准备删除相似照片"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = deleteTargetsChecked(
                    targets = targets,
                    guard = { path ->
                        !FileOps.isSymlink(path) && safety.isSafeUserFileDelete(path, allowPrefix = root)
                    },
                    onProgress = { info -> state.value = state.value.copy(cleanProgress = info.toProgressState()) },
                    isCancelled = { cancelCleanRequested },
                    home = home,
                )
                val failed = report.failures.map { FileOps.canonicalize(it.path) }.toSet()
                val deleted = targets.map { FileOps.canonicalize(it.path) }.toSet() - failed
                val remainingGroups = state.value.groups.orEmpty().mapNotNull { group ->
                    val remaining = group.entries.filter { FileOps.canonicalize(it.path) !in deleted }
                    if (remaining.size > 1) group.copy(entries = remaining) else null
                }
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    groups = remainingGroups,
                    selected = emptySet(),
                    lastClean = report,
                    info = if (cancelCleanRequested) "删除已停止" else null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    error = t.message?.takeIf { it.isNotBlank() } ?: "删除失败",
                )
            }
        }
    }
}

@Composable
fun SimilarPhotosPage(home: String, controller: SimilarPhotosController) {
    val state = controller.state.value
    val groups = state.groups.orEmpty()
    val selectedTargets = groups.flatMap { group ->
        group.entries.filter { it.path in state.selected }.map { it.size to it.path }
    }
    val selectedSize = selectedTargets.sumOf { it.first }
    val totalFiles = groups.sumOf { it.entries.size }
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
                    title = "相似照片清理",
                    subtitle = "按文件大小和内容签名分组，帮助你发现可能重复的照片",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.cleaning -> OutlinedButton(onClick = { controller.cancelClean() }) { Text("停止清理") }
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) {
                                Text(if (groups.isEmpty()) "开始扫描" else "重新扫描")
                            }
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
                            OutlinedButton(onClick = { controller.setRoot(dir.path) }, enabled = !busy) { Text(dir.label) }
                        }
                    }
                    Text(
                        "JPEG/PNG/WebP 使用 8×8 dHash 与平均色进行画面相似度分组；其他格式按大小和内容签名分组。请在删除前逐项确认。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (state.scanning) {
                item(key = "scan-progress") {
                    TaskProgressPanel("正在扫描相似照片", state.scanProgress, home) { controller.cancelScan() }
                }
            }
            if (state.cleaning) {
                item(key = "clean-progress") {
                    TaskProgressPanel("正在删除相似照片", state.cleanProgress, home) { controller.cancelClean() }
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
                        "已删除 ${report.removedCount} 张照片，释放 ${formatBytes(report.freedBytes)}",
                        detail,
                        if (report.failures.isEmpty()) BannerTone.Success else BannerTone.Info,
                    )
                }
            }
            if (state.groups == null && !busy) {
                item(key = "empty") { EmptyPanel("尚未扫描", "选择照片目录后开始扫描，结果默认不会勾选。") }
            } else if (groups.isEmpty() && !busy) {
                item(key = "empty") { EmptyPanel("没有找到相似照片", "没有发现大小和内容签名都相近的图片。") }
            }
            if (groups.isNotEmpty()) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard("相似组", "${groups.size} 组", "共 $totalFiles 张照片", modifier = Modifier.weight(1f))
                        StatCard("可释放空间", formatBytes(wastedBytes), "每组保留一张时", accent = LemonPositive, modifier = Modifier.weight(1f))
                        StatCard("已选删除", formatBytes(selectedSize), "${selectedTargets.size} 张照片", accent = MaterialTheme.colorScheme.tertiary, modifier = Modifier.weight(1f))
                    }
                }
                item(key = "actions") {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                        Text(
                            "默认未勾选；快速选择会为每组保留第一张照片。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy) {
                            TextButton(onClick = { if (state.selected.isNotEmpty()) controller.clearSelection() else controller.selectDuplicates() }) {
                                Text(if (state.selected.isNotEmpty()) "取消选择" else "选择重复照片")
                            }
                        }
                        Button(
                            elevation = 0.dp,
                            onClick = { controller.requestDelete() },
                            enabled = selectedSize > 0L && !busy,
                        ) { Text("移入废纸篓 (${formatBytes(selectedSize)})") }
                    }
                }
                items(groups.size, key = { index ->
                    val group = groups[index]
                    "similar-${group.entries.firstOrNull()?.path.orEmpty()}-${group.fingerprint}"
                }) { index ->
                    val group = groups[index]
                    LemonCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = VerticalArrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(10.dp)) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                    Text("相似组 · ${group.entries.size} 张照片", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        when {
                                            group.exactMatch -> "内容完全一致 · 每张 ${formatBytes(group.size)}"
                                            group.perceptual -> "画面感知相似（dHash）· 最大 ${formatBytes(group.size)}"
                                            else -> "大小和内容签名相近 · 每张 ${formatBytes(group.size)}"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text("可释放 ${formatBytes(group.wastedBytes)}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            HorizontalDivider()
                            for ((entryIndex, entry) in group.entries.take(MAX_VISIBLE_ENTRIES_PER_GROUP).withIndex()) {
                                val checked = entry.path in state.selected
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                                    Checkbox(checked = checked, onCheckedChange = { next -> controller.toggleSelected(entry.path, next) }, enabled = !busy)
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                                        Row(verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                                            Text(FileOps.basename(entry.path), style = MaterialTheme.typography.bodyMedium)
                                            if (entryIndex == 0) Tag("建议保留", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                                        }
                                        Text(FileOps.displayPath(entry.path, home), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    }
                                }
                            }
                            if (group.entries.size > MAX_VISIBLE_ENTRIES_PER_GROUP) {
                                Text("仅显示前 $MAX_VISIBLE_ENTRIES_PER_GROUP 张，快速选择仍会处理整组。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        if (state.showConfirm) {
            ConfirmDialog(
                title = "确认删除相似照片",
                message = "将选中的 ${selectedTargets.size} 张照片移入系统废纸篓，释放约 ${formatBytes(selectedSize)}。\n是否继续？",
                confirmLabel = "删除",
                onConfirm = { controller.confirmDelete() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
    }
}
