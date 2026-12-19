package cn.enaium.lemon.engine

import cn.enaium.lemon.platform.LemonPlatform
import io.github.vinceglb.filekit.path
import cn.enaium.lemon.rules.LemonRules
import cn.enaium.lemon.rules.PathRule
import cn.enaium.lemon.rules.RuleAction
import cn.enaium.lemon.rules.RuleCategory
import cn.enaium.lemon.rules.RuleItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

data class CleanTarget(
    val path: String,
    val size: Long,
    val isDirectory: Boolean,
)

data class ActionScanResult(
    val actionId: String,
    val title: String,
    val size: Long,
    val targets: List<CleanTarget>,
)

data class ItemScanResult(
    val itemId: String,
    val categoryId: String,
    val title: String,
    val tips: String,
    val recommend: Boolean,
    val size: Long,
    val actions: List<ActionScanResult>,
)

data class CategoryScanResult(
    val id: String,
    val title: String,
    val tips: String,
    val items: List<ItemScanResult>,
) {
    val size: Long get() = items.sumOf { it.size }
}

data class JunkScanReport(
    val categories: List<CategoryScanResult>,
    val scannedAtMillis: Long,
) {
    val allItems: List<ItemScanResult> get() = categories.flatMap { it.items }
    val totalSize: Long get() = allItems.sumOf { it.size }
    val targetCount: Int get() = allItems.sumOf { item -> item.actions.sumOf { it.targets.size } }
    val isEmpty: Boolean get() = allItems.isEmpty()
}

data class CleanFailure(val path: String, val reason: String)

data class CleanReport(
    val freedBytes: Long,
    val removedCount: Int,
    val failures: List<CleanFailure>,
    val skippedCount: Int = 0,
)

class CleanSafety(
    private val platform: LemonPlatform,
    private val home: String,
    private val tempDir: String,
    ruleCategories: List<RuleCategory>,
) {
    private val allowPrefixes: List<String>
    private val broadRoots: Set<String>
    private val sensitivePaths: List<String>

    init {
        val homeCanonical = FileOps.canonicalize(FileOps.expandTilde(home, home))
        val tempCanonical = FileOps.canonicalize(tempDir)
        val prefixes = LinkedHashSet<String>()
        prefixes += homeCanonical
        prefixes += tempCanonical
        fun addLiteralPrefix(pattern: String) {
            val expanded = when (pattern) {
                "SystemTempDir" -> tempCanonical
                else -> FileOps.expandTilde(pattern, home)
            }
            val cut = expanded.substringBefore('(')
            val cleaned = cut.trimEnd('/')
            if (cleaned.isNotBlank()) prefixes += FileOps.canonicalize(cleaned)
        }
        for (category in ruleCategories) {
            for (item in category.items) {
                for (action in item.actions) {
                    for (path in action.paths) addLiteralPrefix(path.pattern)
                }
            }
        }
        allowPrefixes = prefixes.toList()

        val broad = mutableSetOf(
            "/", "/System", "/Library", "/Library/Caches", "/Library/Logs", "/Library/Developer",
            "/Applications", "/Users", "/private", "/private/var", "/private/var/log", "/private/var/db",
            "/private/var/db/diagnostics", "/private/var/folders", "/usr", "/bin", "/sbin", "/etc",
            "/var", "/tmp", "/opt", "/home", "/dev", "/proc", "/sys",
            "$homeCanonical", "$homeCanonical/Library", "$homeCanonical/Library/Caches",
            "$homeCanonical/Library/Logs", "$homeCanonical/Library/Application Support",
            "$homeCanonical/Downloads", "$homeCanonical/.Trash", "$homeCanonical/.cache",
            "$homeCanonical/.local", "$homeCanonical/.local/share", "$homeCanonical/.config",
            "$homeCanonical/AppData", "$homeCanonical/AppData/Local", "$homeCanonical/AppData/Roaming",
            "$homeCanonical/AppData/Local/Temp",
        )
        if (platform == LemonPlatform.Windows) {
            broad += listOf(
                "C:/", "C:/Windows", "C:/Windows/System32", "C:/Users", "C:/Program Files",
                "C:/Program Files (x86)", "C:/ProgramData",
            )
        }
        broadRoots = broad.map { FileOps.canonicalize(it) }.toSet()

        sensitivePaths = listOf(
            "$homeCanonical/Library/Keychains",
            "$homeCanonical/Library/Mail",
            "$homeCanonical/Library/Messages",
            "$homeCanonical/Library/Accounts",
            "$homeCanonical/Library/Cookies",
            "$homeCanonical/.ssh",
            "$homeCanonical/.gnupg",
            "$homeCanonical/.aws",
            "$homeCanonical/.config/gcloud",
        ).map { FileOps.canonicalize(it) }
    }

    fun isSafe(path: String): Boolean {
        val canonical = FileOps.canonicalize(path)
        if (canonical.isBlank()) return false
        if (canonical in broadRoots) return false
        if (canonical == "/" || Regex("^[A-Za-z]:/?$").matches(canonical)) return false
        val homeCanonical = FileOps.canonicalize(home)
        if (homeCanonical.startsWith("$canonical/")) return false
        for (sensitive in sensitivePaths) {
            if (canonical == sensitive || canonical.startsWith("$sensitive/")) return false
        }
        for (prefix in allowPrefixes) {
            if (canonical == prefix) {
                return prefix !in broadRoots
            }
            if (canonical.startsWith("$prefix/")) return true
        }
        return false
    }

    fun isTempRoot(path: String): Boolean = FileOps.canonicalize(path) == FileOps.canonicalize(tempDir)

    /** Minimal guard for user-selected file deletions (big files, duplicates). */
    fun isSafeUserFileDelete(path: String, allowPrefix: String? = null): Boolean {
        val canonical = FileOps.canonicalize(path)
        if (canonical.isBlank()) return false
        if (canonical in broadRoots) return false
        if (canonical == "/" || Regex("^[A-Za-z]:/?$").matches(canonical)) return false
        val homeCanonical = FileOps.canonicalize(home)
        if (canonical == homeCanonical || homeCanonical.startsWith("$canonical/")) return false
        if (platform == LemonPlatform.Windows) {
            val lower = canonical.lowercase()
            if (lower == "c:/windows" || lower.startsWith("c:/windows/system32") || lower == "c:/program files" || lower == "c:/program files (x86)") return false
        } else {
            if (listOf("/System", "/usr", "/bin", "/sbin", "/etc", "/var", "/private/var", "/dev", "/proc", "/sys").any {
                    canonical == it || canonical.startsWith("$it/")
                }
            ) {
                return false
            }
            if (canonical == "/Library" || canonical == "/Applications") return false
        }
        for (sensitive in sensitivePaths) {
            if (canonical == sensitive || canonical.startsWith("$sensitive/")) return false
        }
        if (allowPrefix != null) {
            val prefix = FileOps.canonicalize(allowPrefix)
            if (canonical != prefix && !canonical.startsWith("$prefix/")) return false
        }
        return true
    }
}

private data class Candidate(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
)

class JunkEngine(
    val platform: LemonPlatform,
    val home: String,
    val tempDir: String,
    val categories: List<RuleCategory> = LemonRules.forPlatform(platform),
) {
    val safety = CleanSafety(platform, home, tempDir, categories)

    private data class WorkAction(
        val index: Int,
        val categoryIndex: Int,
        val item: RuleItem,
        val category: RuleCategory,
        val action: RuleAction,
    )

    @OptIn(ExperimentalTime::class)
    suspend fun scan(
        onProgress: (ProgressInfo) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): JunkScanReport = withContext(Dispatchers.IO) {
        val reporter = ProgressReporter(onProgress)
        reporter.report(0f, "正在准备扫描", detail = "加载清理规则", force = true)
        val works = ArrayList<WorkAction>()
        var index = 0
        for ((categoryIndex, category) in categories.withIndex()) {
            for (item in category.items) {
                for (action in item.actions.filter { it.paths.isNotEmpty() }) {
                    works.add(WorkAction(index++, categoryIndex, item, category, action))
                }
            }
        }
        val totalWorks = works.size
        if (totalWorks == 0) {
            reporter.report(1f, "扫描完成", detail = "当前平台没有可执行的扫描规则", force = true)
            return@withContext JunkScanReport(emptyList(), Clock.System.now().toEpochMilliseconds())
        }
        val results = arrayOfNulls<List<CleanTarget>>(totalWorks)
        val concurrency = minOf(8, totalWorks) // matches Lemon Cleaner's 8 concurrent scan operations
        val channel = Channel<WorkAction>(totalWorks)
        for (work in works) channel.trySend(work)
        channel.close()
        val counterMutex = Mutex()
        var completed = 0
        coroutineScope {
            repeat(concurrency) {
                launch(Dispatchers.IO) {
                    for (work in channel) {
                        if (isCancelled()) break
                        val firstPattern = work.action.paths.firstOrNull()?.pattern.orEmpty()
                        val initialPath = runCatching {
                            expandPathPattern(firstPattern, home, tempDir).firstOrNull()
                        }.getOrNull() ?: firstPattern
                        counterMutex.withLock {
                            reporter.report(
                                completed.toFloat() / totalWorks,
                                work.item.title,
                                initialPath,
                                "正在扫描 ${work.item.title}（${completed + 1}/$totalWorks）",
                                force = true,
                            )
                        }
                        val pathCallback: (String) -> Unit = { path ->
                            reporter.report(
                                completed.toFloat() / totalWorks,
                                work.item.title,
                                path,
                                "正在扫描 ${work.item.title}（${completed + 1}/$totalWorks）",
                            )
                        }
                        val targets = scanAction(work.action, isCancelled, pathCallback)
                        results[work.index] = targets
                        counterMutex.withLock {
                            completed++
                            reporter.report(
                                completed.toFloat() / totalWorks,
                                work.item.title,
                                initialPath,
                                "已完成 $completed / $totalWorks 个扫描任务",
                                force = true,
                            )
                        }
                    }
                }
            }
        }

        val seenPaths = HashSet<String>()
        val itemResultsByCategory = LinkedHashMap<Int, ArrayList<ItemScanResult>>()
        for (work in works) {
            val targets = results[work.index] ?: continue
            if (targets.isEmpty()) continue
            val accepted = ArrayList<CleanTarget>()
            for (target in targets) {
                val canonical = FileOps.canonicalize(target.path)
                if (seenPaths.add(canonical)) accepted.add(target)
            }
            if (accepted.isEmpty()) continue
            val actionResult = ActionScanResult(
                actionId = work.action.id,
                title = work.action.title ?: work.item.title,
                size = accepted.sumOf { it.size },
                targets = accepted,
            )
            val list = itemResultsByCategory.getOrPut(work.categoryIndex) { ArrayList() }
            val existingIndex = list.indexOfFirst { it.itemId == work.item.id && it.categoryId == work.category.id }
            if (existingIndex >= 0) {
                val old = list[existingIndex]
                val mergedActions = old.actions + actionResult
                list[existingIndex] = old.copy(actions = mergedActions, size = mergedActions.sumOf { it.size })
            } else {
                list.add(
                    ItemScanResult(
                        itemId = work.item.id,
                        categoryId = work.category.id,
                        title = work.item.title,
                        tips = work.item.tips,
                        recommend = work.item.recommend,
                        size = actionResult.size,
                        actions = listOf(actionResult),
                    ),
                )
            }
        }
        val categoryResults = categories.mapIndexedNotNull { index, category ->
            val items = itemResultsByCategory[index]?.takeIf { it.isNotEmpty() } ?: return@mapIndexedNotNull null
            CategoryScanResult(category.id, category.title, category.tips, items)
        }
        reporter.report(
            1f,
            if (isCancelled()) "已停止扫描" else "扫描完成",
            detail = "共执行 $totalWorks 个扫描任务",
            force = true,
        )
        JunkScanReport(categoryResults, Clock.System.now().toEpochMilliseconds())
    }

    private fun scanAction(
        action: RuleAction,
        isCancelled: () -> Boolean,
        onPath: (String) -> Unit,
    ): List<CleanTarget> {
        val results = ArrayList<CleanTarget>()
        val localSeen = HashSet<String>()
        for (pathRule in action.paths) {
            if (isCancelled()) break
            val expanded = expandPathPattern(pathRule.pattern, home, tempDir)
            for (path in expanded) {
                if (isCancelled()) break
                onPath(path)
                val candidates = enumerate(path, pathRule, action, isCancelled)
                for (candidate in candidates) {
                    if (isCancelled()) return results
                    onPath(candidate.path)
                    val name = FileOps.basename(candidate.path)
                    var resolvedSize = candidate.size
                    var sizeComputed = !candidate.isDirectory
                    val sizeProvider: () -> Long = {
                        if (!sizeComputed) {
                            resolvedSize = FileOps.treeSize(candidate.path)
                            sizeComputed = true
                        }
                        resolvedSize
                    }
                    if (!pathRule.filter.accepts(candidate.path, name, candidate.isDirectory, sizeProvider, home)) continue
                    val size = sizeProvider()
                    if (candidate.isDirectory && size == 0L && !action.cleanEmptyFolders) continue
                    if (name.startsWith(".") && !action.cleanHiddenFiles) continue
                    val canonical = FileOps.canonicalize(candidate.path)
                    if (!safety.isSafe(canonical)) continue
                    if (!localSeen.add(canonical)) continue
                    results.add(CleanTarget(candidate.path, size, candidate.isDirectory))
                }
            }
        }
        return results
    }

    private fun enumerate(
        path: String,
        rule: PathRule,
        action: RuleAction,
        isCancelled: () -> Boolean,
    ): List<Candidate> {
        val rootStat = FileOps.stat(path) ?: return emptyList()
        if (rootStat.isSymbolicLink) return emptyList()
        val results = ArrayList<Candidate>()
        val filenamePattern = rule.filenameRegex?.let { runCatching { Regex(it) }.getOrNull() }
        val isDirectory = rootStat.isDirectory
        val name = FileOps.basename(path)
        val matchesFilename = filenamePattern == null || filenamePattern.matches(name)

        if (!isDirectory) {
            if (rootStat.isRegularFile && matchesFilename) {
                results.add(Candidate(path, false, rootStat.size))
            }
            return results
        }

        when {
            rule.level == 0 -> {
                if (matchesFilename) results.add(Candidate(path, true, 0))
            }
            rule.level == 1 -> {
                val children = FileOps.listEntries(path).sortedBy { it.name }
                for (entry in children) {
                    if (isCancelled()) break
                    if (entry.isSymbolicLink) continue
                    if (!entry.isDirectory && !entry.isRegularFile) continue
                    if (entry.name.startsWith(".") && !action.cleanHiddenFiles) continue
                    if (filenamePattern != null && !filenamePattern.matches(entry.name)) continue
                    results.add(Candidate(entry.path, entry.isDirectory, if (entry.isDirectory) 0L else entry.size))
                }
            }
            rule.level < 0 -> {
                FileOps.walkDescendants(path) { entry ->
                    if (isCancelled()) return@walkDescendants false
                    val entryName = entry.name
                    if (entryName.startsWith(".") && !action.cleanHiddenFiles) {
                        return@walkDescendants !entry.isDirectory
                    }
                    if (filenamePattern != null) {
                        if (filenamePattern.matches(entryName)) {
                            results.add(Candidate(entry.path, entry.isDirectory, entry.size))
                            false
                        } else {
                            true
                        }
                    } else {
                        if (!entry.isDirectory) {
                            results.add(Candidate(entry.path, false, entry.size))
                        }
                        true
                    }
                }
            }
            else -> {
                FileOps.walkDescendants(path, maxDepth = rule.level) { entry ->
                    if (isCancelled()) return@walkDescendants false
                    if (entry.name.startsWith(".") && !action.cleanHiddenFiles) {
                        return@walkDescendants !entry.isDirectory
                    }
                    if (filenamePattern == null || filenamePattern.matches(entry.name)) {
                        results.add(Candidate(entry.path, entry.isDirectory, entry.size))
                    }
                    true
                }
            }
        }
        return results
    }

    suspend fun cleanTargets(
        targets: List<CleanTarget>,
        onProgress: (ProgressInfo) -> Unit = {},
        isCancelled: () -> Boolean = { false },
        disposition: Disposition = Disposition.TRASH,
    ): CleanReport = withContext(Dispatchers.IO) {
        val distinctTargets = targets.distinctBy { FileOps.canonicalize(it.path) }
        val reporter = ProgressReporter(onProgress)
        var freed = 0L
        var removed = 0
        var skipped = 0
        val failures = ArrayList<CleanFailure>()
        for ((index, target) in distinctTargets.withIndex()) {
            if (isCancelled()) break
            reporter.report(
                index.toFloat() / distinctTargets.size.coerceAtLeast(1),
                "正在清理",
                target.path,
                "已完成 $index / ${distinctTargets.size} 项",
                force = true,
            )
            val canonical = FileOps.canonicalize(target.path)
            if (!safety.isSafe(canonical)) {
                skipped++
                failures.add(CleanFailure(target.path, "路径不在安全清理白名单内"))
            } else {
                val result = FileOps.deletePath(target.path, disposition, home = home)
                if (result.isSuccess) {
                    freed += target.size
                    removed++
                } else {
                    failures.add(CleanFailure(target.path, result.exceptionOrNull()?.message ?: "删除失败"))
                }
            }
            reporter.report(
                (index + 1).toFloat() / distinctTargets.size.coerceAtLeast(1),
                "正在清理",
                target.path,
                "已完成 ${index + 1} / ${distinctTargets.size} 项",
            )
        }
        reporter.report(1f, "清理完成", detail = "已清理 $removed 项", force = true)
        CleanReport(freedBytes = freed, removedCount = removed, failures = failures, skippedCount = skipped)
    }
}
