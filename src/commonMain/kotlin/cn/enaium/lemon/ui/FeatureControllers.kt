package cn.enaium.lemon.ui

import cn.enaium.compencil.runtime.mutableStateOf
import cn.enaium.lemon.engine.CleanReport
import cn.enaium.lemon.engine.CleanSafety
import cn.enaium.lemon.engine.CleanTarget
import cn.enaium.lemon.engine.DiskEntry
import cn.enaium.lemon.engine.DuplicateGroup
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.engine.InstalledApp
import cn.enaium.lemon.engine.FileMoveRequest
import cn.enaium.lemon.engine.JunkEngine
import cn.enaium.lemon.engine.JunkScanReport
import cn.enaium.lemon.engine.PrivacyScanEntry
import cn.enaium.lemon.engine.ProgressInfo
import cn.enaium.lemon.engine.analyzeDirectoryTree
import cn.enaium.lemon.engine.deleteTargetsChecked
import cn.enaium.lemon.engine.findDuplicates
import cn.enaium.lemon.engine.isSafePrivacyDelete
import cn.enaium.lemon.engine.scanBigFiles
import cn.enaium.lemon.engine.scanInstalledApps
import cn.enaium.lemon.engine.scanPrivacy
import cn.enaium.lemon.engine.uninstallApps
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.util.formatPercent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

data class ProgressState(
    val active: Boolean = false,
    val progress: Float? = null,
    val label: String = "",
    val path: String = "",
    val detail: String = "",
)

fun ProgressInfo.toProgressState(): ProgressState = ProgressState(
    active = true,
    progress = progress,
    label = label,
    path = path,
    detail = detail,
)

private fun Throwable.messageOr(fallback: String): String = message?.takeIf { it.isNotBlank() } ?: fallback

class JunkController(
    private val engine: JunkEngine,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(JunkUiState())
    private var cancelScanRequested = false
    private var cancelCleanRequested = false

    fun scan() {
        if (state.value.scanning || state.value.cleaning) return
        cancelScanRequested = false
        state.value = state.value.copy(
            scanning = true,
            scanProgress = ProgressState(active = true, label = "正在准备扫描", detail = "加载清理规则"),
            report = null,
            selected = emptySet(),
            expanded = emptySet(),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = engine.scan(
                    onProgress = { info ->
                        state.value = state.value.copy(scanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelScanRequested },
                )
                val wasCancelled = cancelScanRequested
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    report = report,
                    selected = emptySet(),
                    expanded = emptySet(),
                    info = if (wasCancelled) "扫描已停止" else null,
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    error = t.messageOr("扫描失败"),
                )
            }
        }
    }

    fun cancelScan() {
        if (state.value.scanning) cancelScanRequested = true
    }

    fun toggleExpanded(itemId: String) {
        val current = state.value.expanded
        state.value = state.value.copy(
            expanded = if (itemId in current) current - itemId else current + itemId,
        )
    }

    fun setItemSelected(itemId: String, selected: Boolean) {
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + itemId else state.value.selected - itemId,
        )
    }

    fun selectAll() {
        state.value = state.value.copy(selected = state.value.report?.allItems?.map { it.itemId }?.toSet().orEmpty())
    }

    fun selectRecommended() {
        state.value = state.value.copy(
            selected = state.value.report?.allItems?.filter { it.recommend }?.map { it.itemId }?.toSet().orEmpty(),
        )
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet())
    }

    fun requestClean() {
        if (state.value.scanning || state.value.cleaning) return
        val hasTargets = state.value.report?.allItems?.any { it.itemId in state.value.selected } == true
        if (hasTargets) state.value = state.value.copy(showConfirm = true)
    }

    fun dismissConfirm() {
        state.value = state.value.copy(showConfirm = false)
    }

    fun cancelClean() {
        if (state.value.cleaning) cancelCleanRequested = true
    }

    fun confirmClean() {
        val current = state.value
        val report = current.report ?: return
        val targets = report.allItems
            .filter { it.itemId in current.selected }
            .flatMap { item -> item.actions.flatMap { it.targets } }
        state.value = current.copy(showConfirm = false)
        if (targets.isEmpty() || state.value.cleaning || state.value.scanning) return
        cancelCleanRequested = false
        state.value = state.value.copy(
            cleaning = true,
            cleanProgress = ProgressState(active = true, label = "正在准备清理"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val cleanReport = engine.cleanTargets(
                    targets = targets,
                    onProgress = { info ->
                        state.value = state.value.copy(
                            cleanProgress = info.copy(
                                progress = info.progress?.let { it * 0.7f },
                                detail = info.detail,
                            ).toProgressState(),
                        )
                    },
                    isCancelled = { cancelCleanRequested },
                )
                if (cancelCleanRequested) {
                    state.value = state.value.copy(
                        cleaning = false,
                        cleanProgress = ProgressState(),
                        lastClean = cleanReport,
                        info = "清理已停止",
                    )
                    return@launch
                }
                state.value = state.value.copy(
                    cleanProgress = ProgressState(active = true, label = "正在重新统计可清理项"),
                )
                val refreshed = engine.scan(
                    onProgress = { info ->
                        state.value = state.value.copy(
                            cleanProgress = ProgressState(
                                active = true,
                                progress = info.progress?.let { 0.7f + it * 0.3f },
                                label = "重新统计",
                                path = info.path,
                                detail = info.detail,
                            ),
                        )
                    },
                )
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    report = refreshed,
                    selected = emptySet(),
                    expanded = emptySet(),
                    lastClean = cleanReport,
                    info = if (cancelCleanRequested) "清理已停止" else null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    error = t.messageOr("清理失败"),
                )
            }
        }
    }

    fun selectedTargets(): List<CleanTarget> {
        val current = state.value
        val report = current.report ?: return emptyList()
        return report.allItems
            .filter { it.itemId in current.selected }
            .flatMap { item -> item.actions.flatMap { it.targets } }
            .distinctBy { FileOps.canonicalize(it.path) }
    }
}

data class JunkUiState(
    val scanning: Boolean = false,
    val cleaning: Boolean = false,
    val scanProgress: ProgressState = ProgressState(),
    val cleanProgress: ProgressState = ProgressState(),
    val report: JunkScanReport? = null,
    val selected: Set<String> = emptySet(),
    val expanded: Set<String> = emptySet(),
    val showConfirm: Boolean = false,
    val lastClean: CleanReport? = null,
    val error: String? = null,
    val info: String? = null,
)

data class BigFilesUiState(
    val root: String,
    val thresholdMb: Int = 50,
    val scanning: Boolean = false,
    val scanProgress: ProgressState = ProgressState(),
    val results: List<cn.enaium.lemon.engine.BigFileEntry>? = null,
    val selected: Set<String> = emptySet(),
    val showConfirm: Boolean = false,
    val moveDestination: String = "",
    val showMoveConfirm: Boolean = false,
    val moving: Boolean = false,
    val moveProgress: ProgressState = ProgressState(),
    val cleaning: Boolean = false,
    val cleanProgress: ProgressState = ProgressState(),
    val lastClean: CleanReport? = null,
    val error: String? = null,
    val info: String? = null,
)

class BigFilesController(
    private val home: String,
    private val safety: CleanSafety,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(BigFilesUiState(root = home))
    private var cancelScanRequested = false
    private var cancelCleanRequested = false
    private var cancelMoveRequested = false

    fun setMoveDestination(value: String) {
        state.value = state.value.copy(moveDestination = value)
    }

    fun requestMove() {
        val current = state.value
        if (current.selected.isNotEmpty() && current.moveDestination.trim().isNotEmpty() &&
            !current.cleaning && !current.scanning && !current.moving
        ) {
            state.value = current.copy(showMoveConfirm = true)
        }
    }

    fun dismissMoveConfirm() {
        state.value = state.value.copy(showMoveConfirm = false)
    }

    fun cancelMove() {
        if (state.value.moving) cancelMoveRequested = true
    }

    fun confirmMove() {
        val current = state.value
        val destinationRoot = FileOps.expandTilde(current.moveDestination.trim(), home).trimEnd('/', '\\')
        val entries = current.results.orEmpty().filter { it.path in current.selected }
        if (destinationRoot.isEmpty() || entries.isEmpty() || current.moving || current.cleaning || current.scanning) {
            state.value = current.copy(showMoveConfirm = false)
            return
        }
        val requests = entries.mapNotNull { entry ->
            if (FileOps.isSymlink(entry.path) || !safety.isSafeUserFileDelete(entry.path, current.root.trim())) return@mapNotNull null
            FileMoveRequest(entry.path, FileOps.join(destinationRoot, FileOps.basename(entry.path)))
        }
        state.value = current.copy(showMoveConfirm = false)
        if (requests.isEmpty()) return
        cancelMoveRequested = false
        state.value = state.value.copy(
            moving = true,
            moveProgress = ProgressState(active = true, label = "正在搬家"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val reports = FileOps.moveSelectedTargets(
                    requests = requests,
                    onProgress = { info -> state.value = state.value.copy(moveProgress = info.toProgressState()) },
                    isCancelled = { cancelMoveRequested },
                )
                val moved = reports.filter { it.success }.map { FileOps.canonicalize(it.request.source) }.toSet()
                val failedCount = reports.count { !it.success }
                state.value = state.value.copy(
                    moving = false,
                    moveProgress = ProgressState(),
                    results = state.value.results.orEmpty().filter { FileOps.canonicalize(it.path) !in moved },
                    selected = emptySet(),
                    info = when {
                        cancelMoveRequested -> "搬家已停止，已移动 ${moved.size} 个文件"
                        failedCount > 0 -> "已移动 ${moved.size} 个文件，$failedCount 个文件搬家失败，源文件已保留"
                        else -> "已移动 ${moved.size} 个文件"
                    },
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(moving = false, moveProgress = ProgressState(), error = t.messageOr("搬家失败"))
            }
        }
    }

    fun setRoot(value: String) {
        state.value = state.value.copy(root = value)
    }

    fun setThresholdMb(value: Int) {
        state.value = state.value.copy(thresholdMb = value)
    }

    fun toggleSelected(path: String, selected: Boolean) {
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + path else state.value.selected - path,
        )
    }

    fun selectAll() {
        state.value = state.value.copy(selected = state.value.results?.map { it.path }?.toSet().orEmpty())
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet())
    }

    fun scan() {
        if (state.value.scanning || state.value.cleaning || state.value.moving) return
        val root = state.value.root.trim()
        if (root.isEmpty()) {
            state.value = state.value.copy(error = "请输入要扫描的目录")
            return
        }
        cancelScanRequested = false
        val threshold = state.value.thresholdMb
        state.value = state.value.copy(
            scanning = true,
            scanProgress = ProgressState(active = true, label = "正在准备扫描大文件", path = root),
            results = null,
            selected = emptySet(),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val found = scanBigFiles(
                    root = root,
                    minSizeBytes = threshold.toLong() * 1024L * 1024L,
                    onProgress = { info ->
                        state.value = state.value.copy(scanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelScanRequested },
                )
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    results = found,
                    selected = emptySet(),
                    info = if (cancelScanRequested) "扫描已停止" else null,
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    error = t.messageOr("扫描失败"),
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
        if (current.moving) return
        val root = current.root.trim()
        val targets = current.results.orEmpty()
            .filter { it.path in current.selected }
            .map { CleanTarget(it.path, it.size, isDirectory = false) }
        state.value = current.copy(showConfirm = false)
        if (targets.isEmpty() || state.value.cleaning) return
        cancelCleanRequested = false
        state.value = state.value.copy(
            cleaning = true,
            cleanProgress = ProgressState(active = true, label = "正在准备删除"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = deleteTargetsChecked(
                    targets = targets,
                    guard = { path -> !FileOps.isSymlink(path) && safety.isSafeUserFileDelete(path, allowPrefix = root) },
                    onProgress = { info ->
                        state.value = state.value.copy(cleanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelCleanRequested },
                    home = home,
                )
                val failedPaths = report.failures.map { FileOps.canonicalize(it.path) }.toSet()
                val remaining = state.value.results.orEmpty().filter { entry ->
                    val canonical = FileOps.canonicalize(entry.path)
                    canonical !in state.value.selected || canonical in failedPaths
                }
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    results = remaining,
                    selected = emptySet(),
                    lastClean = report,
                    info = if (cancelCleanRequested) "删除已停止" else null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    error = t.messageOr("删除失败"),
                )
            }
        }
    }
}

data class DuplicatesUiState(
    val root: String,
    val minKb: Int = 1,
    val scanning: Boolean = false,
    val scanProgress: ProgressState = ProgressState(),
    val groups: List<DuplicateGroup>? = null,
    val selected: Set<String> = emptySet(),
    val showConfirm: Boolean = false,
    val cleaning: Boolean = false,
    val cleanProgress: ProgressState = ProgressState(),
    val lastClean: CleanReport? = null,
    val error: String? = null,
    val info: String? = null,
)

class DuplicatesController(
    private val home: String,
    private val safety: CleanSafety,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(DuplicatesUiState(root = home))
    private var cancelScanRequested = false
    private var cancelCleanRequested = false

    fun setRoot(value: String) {
        state.value = state.value.copy(root = value)
    }

    fun setMinKb(value: Int) {
        state.value = state.value.copy(minKb = value)
    }

    fun toggleSelected(path: String, selected: Boolean) {
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + path else state.value.selected - path,
        )
    }

    fun selectDuplicates() {
        val selected = state.value.groups.orEmpty().flatMap { it.files.drop(1) }.toSet()
        state.value = state.value.copy(selected = selected)
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet())
    }

    fun scan() {
        if (state.value.scanning || state.value.cleaning) return
        val root = state.value.root.trim()
        if (root.isEmpty()) {
            state.value = state.value.copy(error = "请输入要扫描的目录")
            return
        }
        cancelScanRequested = false
        val minBytes = state.value.minKb.toLong() * 1024L
        state.value = state.value.copy(
            scanning = true,
            scanProgress = ProgressState(active = true, label = "正在准备扫描重复文件", path = root),
            groups = null,
            selected = emptySet(),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val found = findDuplicates(
                    root = root,
                    minSizeBytes = minBytes,
                    onProgress = { info ->
                        state.value = state.value.copy(scanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelScanRequested },
                )
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    groups = found,
                    selected = emptySet(),
                    info = if (cancelScanRequested) "扫描已停止" else null,
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    error = t.messageOr("扫描失败"),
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
        val root = current.root.trim()
        val groups = current.groups.orEmpty()
        val targets = groups.flatMap { group ->
            group.files.filter { it in current.selected }.map { CleanTarget(it, group.size, isDirectory = false) }
        }.distinctBy { FileOps.canonicalize(it.path) }
        state.value = current.copy(showConfirm = false)
        if (targets.isEmpty() || state.value.cleaning) return
        cancelCleanRequested = false
        state.value = state.value.copy(
            cleaning = true,
            cleanProgress = ProgressState(active = true, label = "正在准备删除重复文件"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = deleteTargetsChecked(
                    targets = targets,
                    guard = { path -> !FileOps.isSymlink(path) && safety.isSafeUserFileDelete(path, allowPrefix = root) },
                    onProgress = { info ->
                        state.value = state.value.copy(cleanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelCleanRequested },
                    home = home,
                )
                val failed = report.failures.map { FileOps.canonicalize(it.path) }.toSet()
                val deleted = targets.map { FileOps.canonicalize(it.path) }.toSet() - failed
                val remainingGroups = state.value.groups.orEmpty().mapNotNull { group ->
                    val remain = group.files.filter { FileOps.canonicalize(it) !in deleted }
                    if (remain.size > 1) group.copy(files = remain) else null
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
                    error = t.messageOr("删除失败"),
                )
            }
        }
    }
}

data class PrivacyUiState(
    val scanning: Boolean = false,
    val scanProgress: ProgressState = ProgressState(),
    val entries: List<PrivacyScanEntry>? = null,
    val selected: Set<String> = emptySet(),
    val showConfirm: Boolean = false,
    val cleaning: Boolean = false,
    val cleanProgress: ProgressState = ProgressState(),
    val lastClean: CleanReport? = null,
    val error: String? = null,
    val info: String? = null,
)

class PrivacyController(
    private val platform: LemonPlatform,
    private val home: String,
    private val tempDir: String,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(PrivacyUiState())
    private var cancelScanRequested = false
    private var cancelCleanRequested = false

    fun toggleSelected(id: String, selected: Boolean) {
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + id else state.value.selected - id,
        )
    }

    fun selectAll() {
        state.value = state.value.copy(selected = state.value.entries?.map { it.entry.id }?.toSet().orEmpty())
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet())
    }

    fun scan() {
        if (state.value.scanning || state.value.cleaning) return
        cancelScanRequested = false
        state.value = state.value.copy(
            scanning = true,
            scanProgress = ProgressState(active = true, label = "正在准备扫描浏览器痕迹"),
            selected = emptySet(),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val found = scanPrivacy(
                    platform = platform,
                    home = home,
                    tempDir = tempDir,
                    onProgress = { info ->
                        state.value = state.value.copy(scanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelScanRequested },
                )
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    entries = found,
                    selected = emptySet(),
                    info = if (cancelScanRequested) "扫描已停止" else null,
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    error = t.messageOr("扫描失败"),
                )
            }
        }
    }

    fun cancelScan() {
        if (state.value.scanning) cancelScanRequested = true
    }

    fun requestClean() {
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

    fun confirmClean() {
        val current = state.value
        val entries = current.entries.orEmpty()
        val selectedEntries = entries.filter { it.entry.id in current.selected }
        val targets = selectedEntries.flatMap { it.targets }.distinctBy { FileOps.canonicalize(it.path) }
        state.value = current.copy(showConfirm = false)
        if (targets.isEmpty() || state.value.cleaning) return
        cancelCleanRequested = false
        state.value = state.value.copy(
            cleaning = true,
            cleanProgress = ProgressState(active = true, label = "正在准备清理浏览器痕迹"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = deleteTargetsChecked(
                    targets = targets,
                    guard = { path -> !FileOps.isSymlink(path) && isSafePrivacyDelete(path, platform, home) },
                    onProgress = { info ->
                        state.value = state.value.copy(
                            cleanProgress = info.copy(progress = info.progress?.let { it * 0.7f }).toProgressState(),
                        )
                    },
                    isCancelled = { cancelCleanRequested },
                    home = home,
                )
                if (cancelCleanRequested) {
                    state.value = state.value.copy(
                        cleaning = false,
                        cleanProgress = ProgressState(),
                        lastClean = report,
                        info = "清理已停止",
                    )
                    return@launch
                }
                state.value = state.value.copy(
                    cleanProgress = ProgressState(active = true, label = "正在重新统计隐私痕迹"),
                )
                val refreshed = scanPrivacy(
                    platform = platform,
                    home = home,
                    tempDir = tempDir,
                    onProgress = { info ->
                        state.value = state.value.copy(
                            cleanProgress = ProgressState(
                                active = true,
                                progress = info.progress?.let { 0.7f + it * 0.3f },
                                label = "重新统计",
                                path = info.path,
                                detail = info.detail,
                            ),
                        )
                    },
                )
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    entries = refreshed,
                    selected = emptySet(),
                    lastClean = report,
                    info = if (cancelCleanRequested) "清理已停止" else null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    error = t.messageOr("清理失败"),
                )
            }
        }
    }
}

data class UninstallerUiState(
    val scanning: Boolean = false,
    val scanProgress: ProgressState = ProgressState(),
    val apps: List<InstalledApp>? = null,
    val selected: Set<String> = emptySet(),
    val showConfirm: Boolean = false,
    val cleaning: Boolean = false,
    val cleanProgress: ProgressState = ProgressState(),
    val lastClean: CleanReport? = null,
    val error: String? = null,
    val info: String? = null,
)

class UninstallerController(
    private val platform: LemonPlatform,
    private val home: String,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(UninstallerUiState())
    private var cancelScanRequested = false
    private var cancelCleanRequested = false

    fun toggleSelected(appPath: String, selected: Boolean) {
        state.value = state.value.copy(
            selected = if (selected) state.value.selected + appPath else state.value.selected - appPath,
        )
    }

    fun selectAll() {
        state.value = state.value.copy(selected = state.value.apps?.map { it.appPath }?.toSet().orEmpty())
    }

    fun clearSelection() {
        state.value = state.value.copy(selected = emptySet())
    }

    fun scan() {
        if (state.value.scanning || state.value.cleaning) return
        cancelScanRequested = false
        state.value = state.value.copy(
            scanning = true,
            scanProgress = ProgressState(active = true, label = "正在查找已安装的应用"),
            selected = emptySet(),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val found = scanInstalledApps(
                    platform = platform,
                    home = home,
                    onProgress = { info ->
                        state.value = state.value.copy(scanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelScanRequested },
                )
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    apps = found,
                    selected = emptySet(),
                    info = if (cancelScanRequested) "扫描已停止" else null,
                    error = null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    scanning = false,
                    scanProgress = ProgressState(),
                    error = t.messageOr("扫描失败"),
                )
            }
        }
    }

    fun cancelScan() {
        if (state.value.scanning) cancelScanRequested = true
    }

    fun requestUninstall() {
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

    fun confirmUninstall() {
        val current = state.value
        val apps = current.apps.orEmpty()
        val selectedApps = apps.filter { it.appPath in current.selected }
        state.value = current.copy(showConfirm = false)
        if (selectedApps.isEmpty() || state.value.cleaning) return
        cancelCleanRequested = false
        state.value = state.value.copy(
            cleaning = true,
            cleanProgress = ProgressState(active = true, label = "正在准备卸载应用"),
            lastClean = null,
            error = null,
            info = null,
        )
        scope.launch {
            try {
                val report = uninstallApps(
                    platform = platform,
                    home = home,
                    apps = selectedApps,
                    onProgress = { info ->
                        state.value = state.value.copy(cleanProgress = info.toProgressState())
                    },
                    isCancelled = { cancelCleanRequested },
                )
                val removedPaths = selectedApps.map { it.appPath }.toSet()
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    apps = state.value.apps.orEmpty().filter { it.appPath !in removedPaths },
                    selected = emptySet(),
                    lastClean = report,
                    info = if (cancelCleanRequested) "卸载已停止" else null,
                )
            } catch (t: Throwable) {
                state.value = state.value.copy(
                    cleaning = false,
                    cleanProgress = ProgressState(),
                    error = t.messageOr("卸载失败"),
                )
            }
        }
    }
}

data class DiskUiState(
    val currentPath: String,
    val scanning: Boolean = false,
    val entries: List<DiskEntry>? = null,
    val usingCache: Boolean = false,
    val analysisRoot: String? = null,
    val error: String? = null,
    val info: String? = null,
)

class DiskController(
    home: String,
    private val scope: CoroutineScope,
) {
    val state = mutableStateOf(DiskUiState(currentPath = FileOps.normalizePath(home)))
    val progress = mutableStateOf(ProgressState())
    private var cancelScanRequested = false
    private var directorySizes: Map<String, Long> = emptyMap()
    private var cacheRoot: String? = null

    fun setPath(path: String) {
        state.value = state.value.copy(currentPath = path)
    }

    /** Force a fresh full analysis of [path], replacing the cached subtree sizes. */
    fun analyze(path: String = state.value.currentPath) {
        if (state.value.scanning) return
        val target = FileOps.normalizePath(path.trim())
        if (target.isEmpty()) {
            state.value = state.value.copy(error = "请输入要分析的目录")
            return
        }
        cancelScanRequested = false
        val previous = state.value
        state.value = previous.copy(
            currentPath = target,
            scanning = true,
            entries = null,
            usingCache = false,
            analysisRoot = null,
            error = null,
            info = null,
        )
        progress.value = ProgressState(
            active = true,
            label = "正在统计目录空间",
            path = target,
            detail = "准备分析目录",
        )
        scope.launch {
            try {
                val result = analyzeDirectoryTree(
                    root = target,
                    onProgress = { info -> progress.value = info.toProgressState() },
                    isCancelled = { cancelScanRequested },
                )
                if (cancelScanRequested) {
                    progress.value = ProgressState()
                    state.value = previous.copy(info = "分析已停止")
                    return@launch
                }
                directorySizes = result.directorySizes
                cacheRoot = target
                progress.value = ProgressState()
                state.value = state.value.copy(
                    currentPath = target,
                    scanning = false,
                    entries = result.entries,
                    usingCache = false,
                    analysisRoot = target,
                    error = null,
                    info = null,
                )
            } catch (t: Throwable) {
                progress.value = ProgressState()
                state.value = previous.copy(error = t.message?.takeIf { it.isNotBlank() } ?: "分析失败")
            }
        }
    }

    /**
     * Navigate into a directory. If it was part of the last analysis, children are
     * reconstructed instantly from the cached directory sizes without scanning again.
     */
    fun open(path: String) {
        if (state.value.scanning) return
        val target = FileOps.normalizePath(path.trim())
        if (target.isEmpty()) {
            state.value = state.value.copy(error = "请输入要分析的目录")
            return
        }
        val cached = buildCachedEntries(target)
        if (cached != null) {
            progress.value = ProgressState()
            state.value = state.value.copy(
                currentPath = target,
                scanning = false,
                entries = cached,
                usingCache = true,
                error = null,
                info = null,
            )
        } else {
            analyze(target)
        }
    }

    private fun buildCachedEntries(target: String): List<DiskEntry>? {
        if (directorySizes.isEmpty()) return null
        val targetKnown = cacheRoot == target || directorySizes.containsKey(target)
        if (!targetKnown) return null
        val children = FileOps.listChildren(target)
        val entries = ArrayList<DiskEntry>(children.size)
        for (child in children) {
            val size = if (child.isDirectory) {
                directorySizes[child.path] ?: return null
            } else {
                child.diskSize
            }
            entries.add(DiskEntry(child.path, child.name, size, child.isDirectory))
        }
        entries.sortWith(compareByDescending<DiskEntry> { it.size }.thenBy { it.name })
        return entries
    }

    fun cancelScan() {
        if (state.value.scanning) cancelScanRequested = true
    }
}

data class BackgroundTask(val page: LemonPage, val text: String)

class AppControllers(
    val platform: LemonPlatform,
    val home: String,
    val tempDir: String,
    val engine: JunkEngine = JunkEngine(platform, home, tempDir),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val junk = JunkController(engine, scope)
    val bigFiles = BigFilesController(home, engine.safety, scope)
    val duplicates = DuplicatesController(home, engine.safety, scope)
    val similarPhotos = SimilarPhotosController(home, engine.safety, scope)
    val privacy = PrivacyController(platform, home, tempDir, scope)
    val uninstaller = UninstallerController(platform, home, scope)
    val startupItems = StartupItemsController(platform, home, scope)
    val disk = DiskController(home, scope)

    fun activeBackgroundTask(): BackgroundTask? {
        val junkState = junk.state.value
        if (junkState.scanning || junkState.cleaning) {
            val progress = if (junkState.cleaning) junkState.cleanProgress else junkState.scanProgress
            return BackgroundTask(
                LemonPage.Junk,
                "一键清理" + (if (junkState.cleaning) "清理中" else "扫描中") + progressSuffix(progress),
            )
        }
        val bigState = bigFiles.state.value
        if (bigState.scanning || bigState.cleaning || bigState.moving) {
            val progress = when {
                bigState.moving -> bigState.moveProgress
                bigState.cleaning -> bigState.cleanProgress
                else -> bigState.scanProgress
            }
            return BackgroundTask(
                LemonPage.BigFiles,
                "大文件清理" + when {
                    bigState.moving -> "搬家中"
                    bigState.cleaning -> "删除中"
                    else -> "扫描中"
                } + progressSuffix(progress),
            )
        }
        val dupState = duplicates.state.value
        if (dupState.scanning || dupState.cleaning) {
            val progress = if (dupState.cleaning) dupState.cleanProgress else dupState.scanProgress
            return BackgroundTask(
                LemonPage.Duplicates,
                "重复文件清理" + (if (dupState.cleaning) "删除中" else "扫描中") + progressSuffix(progress),
            )
        }
        val privacyState = privacy.state.value
        if (privacyState.scanning || privacyState.cleaning) {
            val progress = if (privacyState.cleaning) privacyState.cleanProgress else privacyState.scanProgress
            return BackgroundTask(
                LemonPage.Privacy,
                "隐私清理" + (if (privacyState.cleaning) "清理中" else "扫描中") + progressSuffix(progress),
            )
        }
        val similarState = similarPhotos.state.value
        if (similarState.scanning || similarState.cleaning) {
            val progress = if (similarState.cleaning) similarState.cleanProgress else similarState.scanProgress
            return BackgroundTask(
                LemonPage.SimilarPhotos,
                "相似照片清理" + (if (similarState.cleaning) "删除中" else "扫描中") + progressSuffix(progress),
            )
        }
        val startupState = startupItems.state.value
        if (startupState.scanning || startupState.applying) {
            return BackgroundTask(
                LemonPage.StartupItems,
                "启动项管理" + (if (startupState.applying) "处理中" else "扫描中") + progressSuffix(startupState.progress),
            )
        }
        val uninstallerState = uninstaller.state.value
        if (uninstallerState.scanning || uninstallerState.cleaning) {
            val progress = if (uninstallerState.cleaning) uninstallerState.cleanProgress else uninstallerState.scanProgress
            return BackgroundTask(
                LemonPage.Uninstaller,
                "应用卸载" + (if (uninstallerState.cleaning) "卸载中" else "扫描中") + progressSuffix(progress),
            )
        }
        val diskState = disk.state.value
        if (diskState.scanning) {
            return BackgroundTask(
                LemonPage.Disk,
                "磁盘空间分析" + progressSuffix(disk.progress.value),
            )
        }
        return null
    }

    private fun progressSuffix(progress: ProgressState): String =
        progress.progress?.let { " ${formatPercent(it)}" } ?: ""
}
