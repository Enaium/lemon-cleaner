package cn.enaium.lemon.engine

import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.platform.WindowsRegistryView
import cn.enaium.lemon.platform.WindowsUninstallEntry
import cn.enaium.lemon.platform.removeWindowsUninstallRegistration
import cn.enaium.lemon.platform.uninstallLinuxPackage
import cn.enaium.lemon.platform.scanDirectoryForDisk
import cn.enaium.lemon.platform.scanWindowsUninstallEntries
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.path
import io.github.vinceglb.filekit.source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

data class BigFileEntry(
    val path: String,
    val size: Long,
)

data class DuplicateGroup(
    val size: Long,
    val files: List<String>,
) {
    val wastedBytes: Long get() = size * (files.size - 1).toLong()
}

data class PrivacyEntry(
    val id: String,
    val browser: String,
    val title: String,
    val patterns: List<String>,
    val recommend: Boolean = true,
)

data class PrivacyScanEntry(
    val entry: PrivacyEntry,
    val targets: List<CleanTarget>,
) {
    val size: Long get() = targets.sumOf { it.size }
}

data class InstalledApp(
    val id: String,
    val name: String,
    val appPath: String,
    val appSize: Long,
    val leftovers: List<CleanTarget>,
    val publisher: String = "",
    val version: String = "",
    val registryKeyPath: String? = null,
    val registryView: WindowsRegistryView = WindowsRegistryView.Default,
    val uninstallString: String = "",
    val quietUninstallString: String = "",
    val isMsi: Boolean = false,
    val productCode: String? = null,
    val isRegistryOnly: Boolean = false,
    val estimatedSizeBytes: Long = 0L,
    val additionalRegistryEntries: List<WindowsUninstallEntry> = emptyList(),
    val linuxPackageKind: String? = null,
    val linuxPackageId: String? = null,
    val linuxPackageSystem: Boolean = false,
    val includeAppPathInTargets: Boolean = true,
) {
    val totalSize: Long get() = appSize + leftovers.sumOf { it.size }
    val targets: List<CleanTarget>
        get() = buildList {
            if (!isRegistryOnly && includeAppPathInTargets && appPath.isNotBlank()) {
                add(CleanTarget(appPath, appSize, isDirectory = true))
            }
            addAll(leftovers)
        }
}

data class DiskEntry(
    val path: String,
    val name: String,
    val size: Long,
    val isDirectory: Boolean,
)

data class DiskAnalysisResult(
    val entries: List<DiskEntry>,
    val directorySizes: Map<String, Long>,
)

suspend fun scanBigFiles(
    root: String,
    minSizeBytes: Long,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): List<BigFileEntry> = withContext(Dispatchers.IO) {
    if (!FileOps.isDirectory(root)) return@withContext emptyList()
    val reporter = ProgressReporter(onProgress)
    reporter.report(null, "正在扫描大文件", root, "准备遍历目录", force = true)
    val plan = FileOps.buildParallelPlan(root, splitDepth = 5)
    val entries = ArrayList<BigFileEntry>()
    for (file in plan.upperFiles) {
        if (isCancelled()) break
        if (file.size >= minSizeBytes) entries.add(BigFileEntry(file.path, file.size))
    }
    val totalTasks = plan.taskDirs.size
    var tasksDone = 0
    val taskResults = FileOps.processDirsParallel(
        tasks = plan.taskDirs,
        maxWorkers = 8,
        onTaskDone = { done, total, taskPath ->
            tasksDone = done
            reporter.report(
                done.toFloat() / total,
                "正在扫描大文件",
                detail = "已完成 $done / $total 个目录任务",
                force = true,
            )
        },
    ) { taskDir ->
        val local = ArrayList<BigFileEntry>()
        var checked = 0
        var lastFile = ""
        FileOps.walkDescendants(taskDir, isCancelled = isCancelled) { entry ->
            if (isCancelled()) return@walkDescendants false
            checked++
            if (!entry.isDirectory) {
                lastFile = entry.path
                if (entry.size >= minSizeBytes) {
                    local.add(BigFileEntry(entry.path, entry.size))
                }
            }
            if (lastFile.isNotEmpty() && (checked == 1 || checked % 32 == 0)) {
                reporter.report(
                    if (totalTasks > 0) tasksDone.toFloat() / totalTasks else null,
                    "正在扫描大文件",
                    lastFile,
                    "已检查当前任务 $checked 个文件",
                )
            }
            true
        }
        local
    }
    for (list in taskResults) entries.addAll(list)
    entries.sortWith(compareByDescending<BigFileEntry> { it.size }.thenBy { it.path })
    val result = entries.take(2000)
    reporter.report(
        1f,
        if (isCancelled()) "已停止扫描" else "扫描完成",
        detail = "找到 ${result.size} 个大于阈值的文件",
        force = true,
    )
    result
}

private fun fullFingerprint(path: String, chunkSize: Int = 256 * 1024): Long? {
    var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
    val ok = runCatching {
        PlatformFile(path).source().use { source ->
            while (true) {
                val buffer = Buffer()
                val read = source.readAtMostTo(buffer, chunkSize.toLong())
                if (read <= 0L) break
                for (byte in buffer.readByteArray()) {
                    hash = hash xor (byte.toLong() and 0xFF)
                    hash *= 1099511628211L
                }
            }
        }
        true
    }.getOrDefault(false)
    return if (ok) hash else null
}

suspend fun findDuplicates(
    root: String,
    minSizeBytes: Long = 1024L,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): List<DuplicateGroup> = withContext(Dispatchers.IO) {
    if (!FileOps.isDirectory(root)) return@withContext emptyList()
    val reporter = ProgressReporter(onProgress)
    reporter.report(0f, "正在收集文件", root, "准备查找重复文件", force = true)
    val plan = FileOps.buildParallelPlan(root, splitDepth = 5)
    val bySize = LinkedHashMap<Long, MutableList<String>>()
    var checkedFiles = 0
    fun addCandidate(path: String, size: Long) {
        if (size >= minSizeBytes) bySize.getOrPut(size) { ArrayList() }.add(path)
    }
    for (file in plan.upperFiles) {
        if (isCancelled()) break
        checkedFiles++
        addCandidate(file.path, file.size)
    }
    val totalTasks = plan.taskDirs.size
    var tasksDone = 0
    val taskFiles = FileOps.processDirsParallel(
        tasks = plan.taskDirs,
        maxWorkers = 8,
        onTaskDone = { done, total, taskPath ->
            tasksDone = done
            reporter.report(
                0.25f * done.toFloat() / total,
                "正在收集文件",
                detail = "已完成 $done / $total 个目录任务，已检查 $checkedFiles 个文件",
                force = true,
            )
        },
    ) { taskDir ->
        val local = ArrayList<Pair<Long, String>>()
        var localChecked = 0
        var lastFile = ""
        FileOps.walkDescendants(taskDir, isCancelled = isCancelled) { entry ->
            if (isCancelled()) return@walkDescendants false
            localChecked++
            if (!entry.isDirectory) {
                lastFile = entry.path
                if (entry.size >= minSizeBytes) {
                    local.add(entry.size to entry.path)
                }
            }
            if (lastFile.isNotEmpty() && (localChecked == 1 || localChecked % 32 == 0)) {
                reporter.report(
                    if (totalTasks > 0) 0.25f * tasksDone.toFloat() / totalTasks else 0.1f,
                    "正在收集文件",
                    lastFile,
                    "已检查当前任务 $localChecked 个文件",
                )
            }
            true
        }
        Pair(localChecked, local)
    }
    for ((checked, list) in taskFiles) {
        checkedFiles += checked
        for ((size, path) in list) addCandidate(path, size)
    }
    val candidateGroups = bySize.entries.filter { it.value.size > 1 }
    val totalCandidates = candidateGroups.sumOf { it.value.size }
    if (totalCandidates == 0) {
        reporter.report(1f, "扫描完成", detail = "已检查 $checkedFiles 个文件，没有大小相同的候选文件", force = true)
        return@withContext emptyList()
    }
    val totalSteps = (totalCandidates * 2).coerceAtLeast(1)
    var step = 0
    val duplicates = ArrayList<DuplicateGroup>()
    for ((_, files) in candidateGroups) {
        if (isCancelled()) break
        val byFingerprint = LinkedHashMap<Long, MutableList<String>>()
        for (file in files) {
            if (isCancelled()) break
            val fingerprint = fullFingerprint(file)
            if (fingerprint != null) {
                byFingerprint.getOrPut(fingerprint) { ArrayList() }.add(file)
            }
            step++
            reporter.report(
                0.25f + 0.75f * step.toFloat() / totalSteps,
                "正在比对重复文件",
                file,
                "已比对 $step / $totalSteps 步",
            )
        }
        for (bucket in byFingerprint.values) {
            if (bucket.size < 2) {
                step += bucket.size
                continue
            }
            val clusters = ArrayList<MutableList<String>>()
            for (file in bucket) {
                if (isCancelled()) break
                var matched = false
                for (cluster in clusters) {
                    if (FileOps.contentEquals(file, cluster.first())) {
                        cluster.add(file)
                        matched = true
                        break
                    }
                }
                if (!matched) clusters.add(arrayListOf(file))
                step++
                reporter.report(
                    0.25f + 0.75f * step.toFloat() / totalSteps,
                    "正在比对文件内容",
                    file,
                    "已核对 $step / $totalSteps 步",
                )
            }
            for (cluster in clusters) {
                if (cluster.size > 1) {
                    duplicates.add(DuplicateGroup(size = FileOps.sizeOfFile(cluster.first()), files = cluster.sorted()))
                }
            }
        }
    }
    duplicates.sortWith(compareByDescending<DuplicateGroup> { it.wastedBytes }.thenByDescending { it.size })
    reporter.report(
        1f,
        if (isCancelled()) "已停止扫描" else "扫描完成",
        detail = "找到 ${duplicates.size} 组重复文件，共 ${duplicates.sumOf { it.files.size }} 个文件",
        force = true,
    )
    duplicates
}

fun privacyCatalog(platform: LemonPlatform): List<PrivacyEntry> = when (platform) {
    LemonPlatform.MacOS -> listOf(
        PrivacyEntry("safari-cache", "Safari", "网页缓存", listOf("~/Library/Caches/com.apple.Safari")),
        PrivacyEntry(
            "safari-history", "Safari", "历史记录",
            listOf("~/Library/Safari/History.db", "~/Library/Safari/History.db-wal", "~/Library/Safari/History.db-shm"),
        ),
        PrivacyEntry("safari-cookies", "Safari", "Cookies", listOf("~/Library/Cookies/Cookies.binarycookies")),
        PrivacyEntry("chrome-cache", "Google Chrome", "网页缓存", listOf("~/Library/Caches/Google/Chrome")),
        PrivacyEntry(
            "chrome-cookies", "Google Chrome", "Cookies",
            listOf(
                "~/Library/Application Support/Google/Chrome/(.+)/Cookies",
                "~/Library/Application Support/Google/Chrome/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry(
            "chrome-history", "Google Chrome", "历史记录",
            listOf(
                "~/Library/Application Support/Google/Chrome/(.+)/History",
                "~/Library/Application Support/Google/Chrome/(.+)/History-journal",
            ),
        ),
        PrivacyEntry("firefox-cache", "Firefox", "网页缓存", listOf("~/Library/Caches/Firefox")),
        PrivacyEntry(
            "firefox-cookies", "Firefox", "Cookies",
            listOf("~/Library/Application Support/Firefox/Profiles/(.+)/cookies.sqlite"),
        ),
        PrivacyEntry(
            "firefox-history", "Firefox", "历史记录",
            listOf("~/Library/Application Support/Firefox/Profiles/(.+)/places.sqlite"),
        ),
        PrivacyEntry("edge-cache", "Microsoft Edge", "网页缓存", listOf("~/Library/Caches/Microsoft Edge")),
        PrivacyEntry(
            "edge-cookies", "Microsoft Edge", "Cookies",
            listOf(
                "~/Library/Application Support/Microsoft Edge/(.+)/Cookies",
                "~/Library/Application Support/Microsoft Edge/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry(
            "edge-history", "Microsoft Edge", "历史记录",
            listOf(
                "~/Library/Application Support/Microsoft Edge/(.+)/History",
                "~/Library/Application Support/Microsoft Edge/(.+)/History-journal",
            ),
        ),
    )
    LemonPlatform.Linux -> listOf(
        PrivacyEntry(
            "chrome-cache", "Google Chrome", "网页缓存",
            listOf(
                "~/.cache/google-chrome/(.+)/Cache",
                "~/.cache/google-chrome/(.+)/Code Cache",
                "~/.cache/google-chrome/(.+)/GPUCache",
            ),
        ),
        PrivacyEntry(
            "chrome-cookies", "Google Chrome", "Cookies",
            listOf(
                "~/.config/google-chrome/(.+)/Cookies",
                "~/.config/google-chrome/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry("chrome-history", "Google Chrome", "历史记录", listOf("~/.config/google-chrome/(.+)/History")),
        PrivacyEntry(
            "chromium-cache", "Chromium", "网页缓存",
            listOf(
                "~/.cache/chromium/(.+)/Cache",
                "~/.cache/chromium/(.+)/Code Cache",
                "~/.cache/chromium/(.+)/GPUCache",
            ),
        ),
        PrivacyEntry(
            "chromium-cookies", "Chromium", "Cookies",
            listOf(
                "~/.config/chromium/(.+)/Cookies",
                "~/.config/chromium/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry("chromium-history", "Chromium", "历史记录", listOf("~/.config/chromium/(.+)/History")),
        PrivacyEntry("firefox-cache", "Firefox", "网页缓存", listOf("~/.cache/mozilla/firefox/(.+)/cache2")),
        PrivacyEntry("firefox-cookies", "Firefox", "Cookies", listOf("~/.mozilla/firefox/(.+)/cookies.sqlite")),
        PrivacyEntry("firefox-history", "Firefox", "历史记录", listOf("~/.mozilla/firefox/(.+)/places.sqlite")),
        PrivacyEntry(
            "edge-cache", "Microsoft Edge", "网页缓存",
            listOf(
                "~/.cache/microsoft-edge/(.+)/Cache",
                "~/.cache/microsoft-edge/(.+)/Code Cache",
                "~/.cache/microsoft-edge/(.+)/GPUCache",
            ),
        ),
        PrivacyEntry(
            "edge-cookies", "Microsoft Edge", "Cookies",
            listOf(
                "~/.config/microsoft-edge/(.+)/Cookies",
                "~/.config/microsoft-edge/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry("edge-history", "Microsoft Edge", "历史记录", listOf("~/.config/microsoft-edge/(.+)/History")),
        PrivacyEntry(
            "brave-cache", "Brave", "网页缓存",
            listOf(
                "~/.cache/BraveSoftware/Brave-Browser/(.+)/Cache",
                "~/.cache/BraveSoftware/Brave-Browser/(.+)/Code Cache",
                "~/.cache/BraveSoftware/Brave-Browser/(.+)/GPUCache",
            ),
        ),
        PrivacyEntry(
            "brave-cookies", "Brave", "Cookies",
            listOf(
                "~/.config/BraveSoftware/Brave-Browser/(.+)/Cookies",
                "~/.config/BraveSoftware/Brave-Browser/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry("brave-history", "Brave", "历史记录", listOf("~/.config/BraveSoftware/Brave-Browser/(.+)/History")),
        PrivacyEntry(
            "vivaldi-cache", "Vivaldi", "网页缓存",
            listOf(
                "~/.cache/vivaldi/(.+)/Cache",
                "~/.cache/vivaldi/(.+)/Code Cache",
                "~/.cache/vivaldi/(.+)/GPUCache",
            ),
        ),
        PrivacyEntry(
            "vivaldi-cookies", "Vivaldi", "Cookies",
            listOf(
                "~/.config/vivaldi/(.+)/Cookies",
                "~/.config/vivaldi/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry("vivaldi-history", "Vivaldi", "历史记录", listOf("~/.config/vivaldi/(.+)/History")),
        PrivacyEntry(
            "opera-cache", "Opera", "网页缓存",
            listOf(
                "~/.cache/opera/(.+)/Cache",
                "~/.cache/opera/(.+)/Code Cache",
                "~/.cache/opera/(.+)/GPUCache",
            ),
        ),
        PrivacyEntry(
            "opera-cookies", "Opera", "Cookies",
            listOf(
                "~/.config/opera/(.+)/Cookies",
                "~/.config/opera/(.+)/Network/Cookies",
            ),
        ),
        PrivacyEntry("opera-history", "Opera", "历史记录", listOf("~/.config/opera/(.+)/History")),
    )
    LemonPlatform.Windows -> listOf(
        PrivacyEntry(
            "chrome-cache", "Google Chrome", "网页缓存",
            listOf(
                "~/AppData/Local/Google/Chrome/User Data/(.+)/Cache",
                "~/AppData/Local/Google/Chrome/User Data/(.+)/Code Cache",
            ),
        ),
        PrivacyEntry(
            "chrome-cookies", "Google Chrome", "Cookies",
            listOf("~/AppData/Local/Google/Chrome/User Data/(.+)/Network/Cookies"),
        ),
        PrivacyEntry(
            "chrome-history", "Google Chrome", "历史记录",
            listOf("~/AppData/Local/Google/Chrome/User Data/(.+)/History"),
        ),
        PrivacyEntry(
            "edge-cache", "Microsoft Edge", "网页缓存",
            listOf(
                "~/AppData/Local/Microsoft/Edge/User Data/(.+)/Cache",
                "~/AppData/Local/Microsoft/Edge/User Data/(.+)/Code Cache",
            ),
        ),
        PrivacyEntry(
            "edge-cookies", "Microsoft Edge", "Cookies",
            listOf("~/AppData/Local/Microsoft/Edge/User Data/(.+)/Network/Cookies"),
        ),
        PrivacyEntry(
            "edge-history", "Microsoft Edge", "历史记录",
            listOf("~/AppData/Local/Microsoft/Edge/User Data/(.+)/History"),
        ),
        PrivacyEntry(
            "firefox-cache", "Firefox", "网页缓存",
            listOf("~/AppData/Local/Mozilla/Firefox/Profiles/(.+)/cache2"),
        ),
        PrivacyEntry(
            "firefox-cookies", "Firefox", "Cookies",
            listOf("~/AppData/Roaming/Mozilla/Firefox/Profiles/(.+)/cookies.sqlite"),
        ),
        PrivacyEntry(
            "firefox-history", "Firefox", "历史记录",
            listOf("~/AppData/Roaming/Mozilla/Firefox/Profiles/(.+)/places.sqlite"),
        ),
    )
}

suspend fun scanPrivacy(
    platform: LemonPlatform,
    home: String,
    tempDir: String,
    catalog: List<PrivacyEntry> = privacyCatalog(platform),
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): List<PrivacyScanEntry> = withContext(Dispatchers.IO) {
    val reporter = ProgressReporter(onProgress)
    val results = ArrayList<PrivacyScanEntry>()
    val total = catalog.size.coerceAtLeast(1)
    for ((index, entry) in catalog.withIndex()) {
        if (isCancelled()) break
        reporter.report(
            index.toFloat() / total,
            "${entry.browser} · ${entry.title}",
            entry.patterns.firstOrNull().orEmpty(),
            "正在检测浏览器痕迹",
            force = true,
        )
        val targets = ArrayList<CleanTarget>()
        val seen = HashSet<String>()
        for (pattern in entry.patterns) {
            if (isCancelled()) break
            for (path in expandPathPattern(pattern, home, tempDir)) {
                if (isCancelled()) break
                if (!FileOps.exists(path) || FileOps.isSymlink(path)) continue
                val canonical = FileOps.canonicalize(path)
                if (!seen.add(canonical)) continue
                val isDir = FileOps.isDirectory(path)
                val size = if (isDir) {
                    reporter.report(
                        index.toFloat() / total,
                        "${entry.browser} · ${entry.title}",
                        path,
                        "正在统计缓存大小",
                        force = true,
                    )
                    FileOps.treeSize(path)
                } else {
                    FileOps.sizeOfFile(path)
                }
                if (size > 0L) {
                    targets.add(CleanTarget(path, size, isDir))
                }
            }
        }
        if (targets.isNotEmpty()) {
            results.add(PrivacyScanEntry(entry, targets))
        }
        reporter.report(
            (index + 1).toFloat() / total,
            "${entry.browser} · ${entry.title}",
            entry.patterns.firstOrNull().orEmpty(),
            "已完成 ${index + 1} / ${catalog.size} 项检测",
        )
    }
    reporter.report(
        1f,
        if (isCancelled()) "已停止扫描" else "扫描完成",
        detail = "发现 ${results.size} 项隐私痕迹",
        force = true,
    )
    results
}

fun isSafePrivacyDelete(path: String, platform: LemonPlatform, home: String): Boolean {
    val canonical = FileOps.canonicalize(path)
    if (canonical.isBlank()) return false
    val homeCanonical = FileOps.canonicalize(home)
    if (canonical == "/" || Regex("^[A-Za-z]:/?$").matches(canonical)) return false
    if (canonical == homeCanonical || homeCanonical.startsWith("$canonical/")) return false
    val broad = setOf(
        homeCanonical,
        "$homeCanonical/Library",
        "$homeCanonical/Library/Caches",
        "$homeCanonical/Library/Application Support",
        "$homeCanonical/Library/Safari",
        "$homeCanonical/Library/Cookies",
        "$homeCanonical/AppData",
        "$homeCanonical/AppData/Local",
        "$homeCanonical/AppData/Roaming",
        "$homeCanonical/.cache",
        "$homeCanonical/.config",
        "$homeCanonical/.mozilla",
        "$homeCanonical/.local",
        "$homeCanonical/.local/share",
    ).map { FileOps.canonicalize(it) }.toSet()
    if (canonical in broad) return false
    val protected = listOf(
        "$homeCanonical/Library/Keychains",
        "$homeCanonical/Library/Messages",
        "$homeCanonical/Library/Accounts",
        "$homeCanonical/.ssh",
        "$homeCanonical/.gnupg",
        "$homeCanonical/.aws",
    )
    if (protected.any { canonical == it || canonical.startsWith("$it/") }) return false
    return canonical.startsWith("$homeCanonical/")
}

fun isSafeUninstallTarget(path: String, platform: LemonPlatform, home: String): Boolean {
    val canonical = FileOps.canonicalize(path)
    if (canonical.isBlank()) return false
    val homeCanonical = FileOps.canonicalize(home)
    if (canonical == "/" || Regex("^[A-Za-z]:/?$").matches(canonical)) return false
    if (canonical == homeCanonical || homeCanonical.startsWith("$canonical/")) return false
    val broad = setOf(
        homeCanonical,
        "$homeCanonical/Library",
        "$homeCanonical/Library/Caches",
        "$homeCanonical/Library/Application Support",
        "$homeCanonical/Library/Preferences",
        "$homeCanonical/Library/Containers",
        "$homeCanonical/AppData",
        "$homeCanonical/AppData/Local",
        "$homeCanonical/AppData/Roaming",
        "$homeCanonical/AppData/Local/Programs",
        "$homeCanonical/.config",
        "$homeCanonical/.cache",
        "$homeCanonical/.local",
        "$homeCanonical/.local/share",
        "$homeCanonical/.local/share/applications",
        "$homeCanonical/.local/share/flatpak",
        "$homeCanonical/.local/share/flatpak/app",
        "$homeCanonical/.var",
        "$homeCanonical/.var/app",
        "$homeCanonical/snap",
        "/Applications",
        "/Library",
        "C:/Program Files",
        "C:/Program Files (x86)",
        "C:/Windows",
        "/usr/share/applications",
        "/usr/local/share/applications",
        "/var/lib/flatpak/exports/share/applications",
        "/var/lib/snapd/desktop/applications",
    ).map { FileOps.canonicalize(it) }.toSet()
    if (canonical in broad) return false
    val protected = listOf(
        "$homeCanonical/Library/Keychains",
        "$homeCanonical/Library/Messages",
        "$homeCanonical/Library/Accounts",
        "$homeCanonical/.ssh",
        "$homeCanonical/.gnupg",
        "$homeCanonical/.aws",
    )
    if (protected.any { canonical == it || canonical.startsWith("$it/") }) return false
    if (platform == LemonPlatform.Windows) {
        val lower = canonical.lowercase()
        val homeLower = homeCanonical.lowercase()
        if (lower == homeLower) return false
        val protectedUserDirs = listOf(
            "desktop",
            "documents",
            "downloads",
            "pictures",
            "videos",
            "music",
            "favorites",
            "contacts",
            "links",
            "saved games",
            "searches",
            "appdata/local/temp",
        )
        for (sub in protectedUserDirs) {
            val root = "$homeLower/$sub"
            if (lower == root || lower.startsWith("$root/")) return false
        }
        val broadWindows = setOf(
            "c:/program files",
            "c:/program files (x86)",
            "c:/programdata",
            "c:/windows",
            "c:/program files/common files",
            "c:/program files (x86)/common files",
            "$homeLower/appdata",
            "$homeLower/appdata/local",
            "$homeLower/appdata/local/programs",
            "$homeLower/appdata/local/temp",
            "$homeLower/appdata/roaming",
            "$homeLower/appdata/locallow",
        )
        if (lower in broadWindows) return false
        if (lower.startsWith("$homeLower/")) return true
        if (lower.startsWith("c:/program files/") ||
            lower.startsWith("c:/program files (x86)/") ||
            lower.startsWith("c:/programdata/")
        ) {
            return true
        }
        return false
    }
    if (canonical.startsWith("$homeCanonical/")) return true
    if (platform == LemonPlatform.MacOS && canonical.startsWith("/Applications/")) return true
    if (platform == LemonPlatform.Linux) {
        val desktopRoots = listOf(
            "/usr/share/applications",
            "/usr/local/share/applications",
            "/var/lib/flatpak/exports/share/applications",
            "/var/lib/snapd/desktop/applications",
        )
        val lower = canonical.lowercase()
        for (root in desktopRoots) {
            if (lower.startsWith("$root/") && lower.endsWith(".desktop") &&
                !lower.removePrefix("$root/").contains('/')
            ) {
                return true
            }
        }
    }
    return false
}

suspend fun deleteTargetsChecked(
    targets: List<CleanTarget>,
    guard: (String) -> Boolean,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
    disposition: Disposition = Disposition.TRASH,
    home: String = cn.enaium.lemon.platform.homeDirectory(),
): CleanReport = withContext(Dispatchers.IO) {
    val distinct = targets.distinctBy { FileOps.canonicalize(it.path) }
    val reporter = ProgressReporter(onProgress)
    var freed = 0L
    var removed = 0
    var skipped = 0
    val failures = ArrayList<CleanFailure>()
    for ((index, target) in distinct.withIndex()) {
        if (isCancelled()) break
        reporter.report(
            index.toFloat() / distinct.size.coerceAtLeast(1),
            "正在删除",
            target.path,
            "已完成 $index / ${distinct.size} 项",
            force = true,
        )
        if (!guard(target.path)) {
            skipped++
            failures.add(CleanFailure(target.path, "路径未通过安全检查"))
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
            (index + 1).toFloat() / distinct.size.coerceAtLeast(1),
            "正在删除",
            target.path,
            "已完成 ${index + 1} / ${distinct.size} 项",
        )
    }
    reporter.report(1f, "清理完成", detail = "已删除 $removed 项", force = true)
    CleanReport(freed, removed, failures, skipped)
}

private fun extractPlistValue(plist: String, key: String): String? {
    val regex = Regex("<key>\\s*${Regex.escape(key)}\\s*</key>\\s*<string>([^<]*)</string>")
    return regex.find(plist)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun addLeftoverIfExists(path: String, appPath: String, appCanonical: String, results: MutableList<CleanTarget>, seen: MutableSet<String>) {
    if (!FileOps.exists(path) || FileOps.isSymlink(path)) return
    val canonical = FileOps.canonicalize(path)
    if (canonical == appCanonical) return
    if (!seen.add(canonical)) return
    val isDir = FileOps.isDirectory(path)
    val size = if (isDir) FileOps.treeSize(path) else FileOps.sizeOfFile(path)
    results.add(CleanTarget(path, size, isDir))
}

private fun macLeftovers(bundleId: String?, appName: String, appPath: String, home: String): List<CleanTarget> {
    val candidates = LinkedHashSet<String>()
    if (!bundleId.isNullOrBlank()) {
        candidates += "$home/Library/Caches/$bundleId"
        candidates += "$home/Library/Preferences/$bundleId.plist"
        candidates += "$home/Library/Application Support/$bundleId"
        candidates += "$home/Library/Containers/$bundleId"
        candidates += "$home/Library/Saved Application State/$bundleId.savedState"
        candidates += "$home/Library/HTTPStorages/$bundleId"
        candidates += "$home/Library/WebKit/$bundleId"
    }
    if (appName.isNotBlank()) {
        candidates += "$home/Library/Application Support/$appName"
        candidates += "$home/Library/Caches/$appName"
        candidates += "$home/Library/Logs/$appName"
        candidates += "$home/Library/Saved Application State/$appName.savedState"
    }
    val results = ArrayList<CleanTarget>()
    val seen = HashSet<String>()
    val appCanonical = FileOps.canonicalize(appPath)
    for (candidate in candidates) addLeftoverIfExists(candidate, appPath, appCanonical, results, seen)
    return results
}

private data class LinuxDesktopCommand(
    val commandTokens: List<String>,
    val execPaths: List<String>,
    val flatpakId: String?,
    val snapName: String?,
)

private fun parseDesktopEntry(content: String): Map<String, String>? {
    var inDesktopEntry = false
    var seenSection = false
    val values = LinkedHashMap<String, String>()
    for (rawLine in content.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        if (line.startsWith("[") && line.endsWith("]")) {
            val isDesktopEntry = line == "[Desktop Entry]"
            if (!isDesktopEntry && seenSection) break
            inDesktopEntry = isDesktopEntry
            seenSection = true
            continue
        }
        if (!inDesktopEntry) continue
        val separator = line.indexOf('=')
        if (separator <= 0) continue
        val key = line.substring(0, separator).trim()
        val value = line.substring(separator + 1).trim()
        if (key.isNotEmpty()) values[key] = value
    }
    return values.takeIf { it.isNotEmpty() }
}

private fun parseDesktopExec(exec: String): List<String> {
    val rawTokens = ArrayList<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var escaped = false
    for (ch in exec) {
        when {
            escaped -> {
                current.append(ch)
                escaped = false
            }
            ch == '\\' && quote != '\'' -> escaped = true
            quote != null -> {
                if (ch == quote) quote = null else current.append(ch)
            }
            ch == '"' || ch == '\'' -> quote = ch
            ch.isWhitespace() -> {
                if (current.isNotEmpty()) {
                    rawTokens.add(current.toString())
                    current.clear()
                }
            }
            else -> current.append(ch)
        }
    }
    if (current.isNotEmpty()) rawTokens.add(current.toString())
    return rawTokens.mapNotNull { raw ->
        val placeholder = raw.replace("%%", "\u0000")
        val cleaned = placeholder.replace(Regex("%[fFuUidDnNvcmk]"), "").replace('\u0000', '%')
        cleaned.takeIf { it.isNotEmpty() }
    }
}

private fun parseLinuxDesktopCommand(
    exec: String,
    tryExec: String?,
    desktopId: String,
    desktopPath: String,
): LinuxDesktopCommand {
    val tokens = parseDesktopExec(exec)
    var start = 0
    while (start < tokens.size) {
        val token = tokens[start]
        if (token == "env" || token.endsWith("/env")) {
            start++
            while (start < tokens.size && (tokens[start].contains('=') || tokens[start].startsWith("-"))) start++
            continue
        }
        if (token.contains('=') && !token.startsWith("/")) {
            start++
            continue
        }
        break
    }
    val commandTokens = if (start < tokens.size) tokens.subList(start, tokens.size) else emptyList()
    val command = commandTokens.firstOrNull().orEmpty()
    val commandName = FileOps.basename(command)

    var flatpakId: String? = null
    var snapName: String? = null
    if (commandName == "flatpak") {
        val runIndex = commandTokens.indexOf("run")
        if (runIndex >= 0) {
            flatpakId = commandTokens.drop(runIndex + 1).firstOrNull { token ->
                !token.startsWith("-") && Regex("^[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+){1,}$").matches(token)
            }
        }
    }
    if (flatpakId == null && desktopPath.contains("/flatpak/") &&
        Regex("^[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+){2,}$").matches(desktopId)
    ) {
        flatpakId = desktopId
    }
    if (commandName == "snap") {
        val runIndex = commandTokens.indexOf("run")
        if (runIndex >= 0) {
            snapName = commandTokens.drop(runIndex + 1).firstOrNull { !it.startsWith("-") }
        }
    } else if (command.startsWith("/snap/bin/")) {
        snapName = command.removePrefix("/snap/bin/").substringBefore('/').takeIf { it.isNotBlank() }
    }

    val execPaths = ArrayList<String>()
    if (command.startsWith("/")) execPaths.add(command)
    for (token in commandTokens.drop(1)) {
        if (token.startsWith("/")) execPaths.add(token)
    }
    tryExec?.trim()?.trim('"')?.takeIf { it.startsWith("/") }?.let { execPaths.add(it) }
    return LinuxDesktopCommand(commandTokens, execPaths, flatpakId, snapName)
}

private fun safeLinuxId(raw: String): String? {
    val cleaned = raw.trim().lowercase()
        .replace(Regex("\\s+"), "-")
        .filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' }
        .trim('.', '-')
    if (cleaned.isEmpty() || cleaned.contains("..")) return null
    return cleaned
}

private fun linuxLeftovers(
    desktopId: String,
    name: String,
    command: LinuxDesktopCommand,
    home: String,
): List<CleanTarget> {
    val homeCanonical = FileOps.canonicalize(home)
    val candidates = LinkedHashSet<String>()
    val ids = linkedSetOf(
        desktopId,
        name.lowercase().replace(' ', '-'),
        name.lowercase().replace(" ", ""),
    )
    for (rawId in ids) {
        val id = safeLinuxId(rawId) ?: continue
        candidates += "$home/.config/$id"
        candidates += "$home/.cache/$id"
        candidates += "$home/.local/share/$id"
    }
    command.flatpakId
        ?.takeIf { Regex("^[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+){1,}$").matches(it) }
        ?.let { flatpakId ->
            candidates += "$home/.var/app/$flatpakId"
            candidates += "$home/.local/share/flatpak/app/$flatpakId"
        }
    command.snapName
        ?.takeIf { Regex("^[A-Za-z0-9._-]+$").matches(it) }
        ?.let { snapName -> candidates += "$home/snap/$snapName" }

    val broad = listOf(
        homeCanonical,
        "$home/.config",
        "$home/.cache",
        "$home/.local",
        "$home/.local/share",
        "$home/.local/share/flatpak",
        "$home/.local/share/flatpak/app",
        "$home/.var",
        "$home/.var/app",
        "$home/snap",
    ).map { FileOps.canonicalize(it) }.toSet()
    val protected = listOf(
        "$home/.ssh",
        "$home/.gnupg",
        "$home/.aws",
    ).map { FileOps.canonicalize(it) }
    for (execPath in command.execPaths) {
        val canonical = FileOps.canonicalize(execPath)
        if (!canonical.startsWith("$homeCanonical/")) continue
        if (canonical in broad) continue
        if (protected.any { canonical == it || canonical.startsWith("$it/") }) continue
        candidates += execPath
    }

    val existing = ArrayList<Pair<String, String>>()
    for (candidate in candidates) {
        if (candidate.isBlank()) continue
        if (!FileOps.exists(candidate) || FileOps.isSymlink(candidate)) continue
        val canonical = FileOps.canonicalize(candidate)
        if (canonical in broad) continue
        if (existing.none { it.second == canonical }) existing.add(candidate to canonical)
    }
    val kept = ArrayList<Pair<String, String>>()
    for (entry in existing.sortedBy { it.second.length }) {
        if (kept.any { entry.second == it.second || entry.second.startsWith("${it.second}/") }) continue
        kept.add(entry)
    }
    return kept.map { (path, _) ->
        val isDir = FileOps.isDirectory(path)
        val size = if (isDir) FileOps.treeSize(path) else FileOps.sizeOfFile(path)
        CleanTarget(path, size, isDir)
    }
}

private val windowsGenericPathSegments = setOf(
    "appdata",
    "local",
    "locallow",
    "roaming",
    "programs",
    "temp",
    "tmp",
    "windows",
    "system32",
    "syswow64",
    "common files",
    "programdata",
    "users",
    "public",
    "start menu",
    "desktop",
    "documents",
    "downloads",
    "pictures",
    "videos",
    "music",
)
private val windowsReservedDeviceNameRegex = Regex("^(com|lpt)[1-9]$")
private val windowsPublisherSuffixRegex = Regex(
    "(?i)\\s+(inc\\.?|incorporated|corp\\.?|corporation|llc|ltd\\.?|limited|gmbh|co\\.?|company|foundation)$",
)

private fun safeWindowsPathSegment(raw: String, allowVendorNamespace: Boolean = false): String? {
    val value = raw.trim().trim('.')
    if (value.isEmpty() || value.length > 80) return null
    if (value.any { it == '/' || it == '\\' || it == ':' || it == '\u0000' || it.code < 0x20 }) return null
    val lower = value.lowercase()
    if (lower in windowsGenericPathSegments) return null
    if (!allowVendorNamespace && lower == "microsoft") return null
    val stem = lower.substringBefore('.')
    if (stem == "con" || stem == "prn" || stem == "aux" || stem == "nul") return null
    if (windowsReservedDeviceNameRegex.matches(stem)) return null
    return value
}

private fun windowsLeftovers(
    name: String,
    appPath: String,
    home: String,
    publisher: String = "",
    extraNames: List<String> = emptyList(),
): List<CleanTarget> {
    val homeBase = FileOps.normalizePath(home).trimEnd('/')
    val names = LinkedHashSet<String>()
    safeWindowsPathSegment(name)?.let(names::add)
    for (extra in extraNames) safeWindowsPathSegment(extra)?.let(names::add)
    val vendors = LinkedHashSet<String>()
    val rawPublisher = publisher.trim()
    if (rawPublisher.isNotEmpty()) {
        val cleaned = rawPublisher.trimEnd('.', ',')
        val variants = LinkedHashSet<String>()
        variants += cleaned
        variants += cleaned.substringBefore(',').trim()
        variants += cleaned.replace(windowsPublisherSuffixRegex, "").trim()
        for (variant in variants) safeWindowsPathSegment(variant, allowVendorNamespace = true)?.let(vendors::add)
    }
    val candidates = LinkedHashSet<String>()
    for (entryName in names) {
        candidates += "$homeBase/AppData/Roaming/$entryName"
        candidates += "$homeBase/AppData/Local/$entryName"
        candidates += "$homeBase/AppData/LocalLow/$entryName"
        candidates += "C:/ProgramData/$entryName"
    }
    for (vendor in vendors) {
        for (entryName in names) {
            candidates += "$homeBase/AppData/Roaming/$vendor/$entryName"
            candidates += "$homeBase/AppData/Local/$vendor/$entryName"
            candidates += "$homeBase/AppData/LocalLow/$vendor/$entryName"
            candidates += "C:/ProgramData/$vendor/$entryName"
        }
    }
    val results = ArrayList<CleanTarget>()
    val seen = HashSet<String>()
    val appCanonical = if (appPath.isBlank()) "" else FileOps.canonicalize(appPath)
    for (candidate in candidates) {
        if (!isSafeUninstallTarget(candidate, LemonPlatform.Windows, home)) continue
        addLeftoverIfExists(candidate, appPath, appCanonical, results, seen)
    }
    return results
}

private suspend fun buildMacApp(appPath: String, home: String): InstalledApp? {
    if (FileOps.isSymlink(appPath)) return null
    val plist = FileOps.readText("$appPath/Contents/Info.plist").getOrNull().orEmpty()
    val bundleId = extractPlistValue(plist, "CFBundleIdentifier")
    val displayName = extractPlistValue(plist, "CFBundleDisplayName")
        ?: extractPlistValue(plist, "CFBundleName")
        ?: FileOps.basename(appPath).removeSuffix(".app")
    val name = FileOps.basename(appPath).removeSuffix(".app")
    val size = FileOps.treeSize(appPath)
    val leftovers = macLeftovers(bundleId, displayName.takeIf { it != name } ?: name, appPath, home)
    return InstalledApp(bundleId ?: appPath, name, appPath, size, leftovers)
}

private suspend fun buildLinuxApp(desktopPath: String, home: String): InstalledApp? {
    // Flatpak/Snap exports frequently publish desktop entries as symlinks.
    val content = FileOps.readText(desktopPath).getOrNull() ?: return null
    val entry = parseDesktopEntry(content) ?: return null
    val type = entry["Type"]?.trim()
    if (!type.isNullOrEmpty() && !type.equals("Application", ignoreCase = true)) return null
    if (entry["Hidden"]?.trim().equals("true", ignoreCase = true) == true) return null
    if (entry["NoDisplay"]?.trim().equals("true", ignoreCase = true) == true) return null
    val fileName = FileOps.basename(desktopPath)
    val desktopId = if (fileName.endsWith(".desktop", ignoreCase = true)) fileName.dropLast(".desktop".length) else fileName
    val displayName = entry["Name"]?.trim()?.takeIf { it.isNotEmpty() }
        ?: entry.entries.firstOrNull { it.key.startsWith("Name[") }?.value?.trim()?.takeIf { it.isNotEmpty() }
        ?: desktopId
    val parsed = parseLinuxDesktopCommand(
        exec = entry["Exec"].orEmpty(),
        tryExec = entry["TryExec"],
        desktopId = desktopId,
        desktopPath = desktopPath,
    )
    val size = FileOps.sizeOfFile(desktopPath)
    val leftovers = linuxLeftovers(desktopId, displayName, parsed, home)
    val flatpakInstalled = parsed.flatpakId?.let { id ->
        FileOps.exists("$home/.local/share/flatpak/app/$id") ||
            FileOps.exists("/var/lib/flatpak/app/$id")
    } == true
    val snapInstalled = parsed.snapName?.let { id ->
        FileOps.exists("/snap/$id") ||
            FileOps.exists("$home/snap/$id/current")
    } == true
    val packageKind = when {
        flatpakInstalled -> "flatpak"
        snapInstalled -> "snap"
        else -> null
    }
    val packageId = when (packageKind) {
        "flatpak" -> parsed.flatpakId
        "snap" -> parsed.snapName
        else -> null
    }
    val packageSystem = desktopPath.startsWith("/var/lib/") || desktopPath.startsWith("/usr/")
    return InstalledApp(
        id = desktopId,
        name = displayName,
        appPath = desktopPath,
        appSize = size,
        leftovers = leftovers,
        linuxPackageKind = packageKind,
        linuxPackageId = packageId,
        linuxPackageSystem = packageSystem,
        includeAppPathInTargets = packageKind == null && desktopPath.startsWith(FileOps.canonicalize(home) + "/"),
    )
}

private val windowsGenericAppDirNames = setOf(
    "program files",
    "program files (x86)",
    "programdata",
    "windows",
    "system32",
    "syswow64",
    "common files",
    "windowsapps",
    "appdata",
    "local",
    "locallow",
    "roaming",
    "programs",
    "applications",
    "temp",
    "tmp",
    "users",
    "desktop",
    "documents",
    "downloads",
    "pictures",
    "videos",
    "music",
    "start menu",
    "microsoft",
    "google",
    "mozilla",
    "adobe",
    "intel",
    "nvidia",
)
private val windowsIconIndexRegex = Regex(",\\s*-?\\d+\\s*$")
private val windowsCommandExeRegex = Regex("(?i)^(.+?\\.(?:exe|com|bat|cmd))(?=\\s|$)")

private fun isWindowsUninstallRegistryPath(path: String): Boolean {
    val normalized = path.replace('/', '\\').trim('\\')
    val separator = normalized.indexOf('\\')
    if (separator <= 0) return false
    val hive = normalized.substring(0, separator).uppercase()
    if (hive != "HKCU" && hive != "HKLM" &&
        hive != "HKEY_CURRENT_USER" && hive != "HKEY_LOCAL_MACHINE"
    ) {
        return false
    }
    val rest = normalized.substring(separator + 1).lowercase()
    val prefix = "software\\microsoft\\windows\\currentversion\\uninstall\\"
    if (!rest.startsWith(prefix)) return false
    val leaf = rest.removePrefix(prefix).trim('\\')
    if (leaf.isEmpty()) return false
    return leaf.split('\\').none { it.isEmpty() || it == "." || it == ".." }
}

private fun windowsDisplayIconPath(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    val extracted = if (value.startsWith("\"")) {
        val end = value.indexOf('"', 1)
        if (end <= 1) return null
        value.substring(1, end)
    } else {
        value.replace(windowsIconIndexRegex, "")
    }
    return extracted.trim().trim('"').takeIf { it.isNotEmpty() }
}

private fun windowsCommandExecutablePath(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return null
    if (value.startsWith("\"")) {
        val end = value.indexOf('"', 1)
        if (end <= 1) return null
        return value.substring(1, end).trim().takeIf { it.isNotEmpty() }
    }
    val match = windowsCommandExeRegex.find(value)
    if (match != null) {
        val path = match.groupValues[1].trim().trim('"')
        if (path.isNotEmpty()) return path
    }
    val first = value.substringBefore(' ').trim().trim('"')
    return first.takeIf { it.isNotEmpty() && (it.contains('\\') || it.contains('/')) }
}

private fun safeWindowsAppDirectory(rawPath: String, home: String, derived: Boolean): String? {
    val canonical = FileOps.canonicalize(rawPath)
    if (canonical.isBlank()) return null
    val stat = FileOps.stat(canonical) ?: return null
    if (!stat.isDirectory || stat.isSymbolicLink) return null
    if (!isSafeUninstallTarget(canonical, LemonPlatform.Windows, home)) return null
    val lower = canonical.lowercase()
    val homeLower = FileOps.canonicalize(home).lowercase()
    val basename = FileOps.basename(lower)
    if (basename in windowsGenericAppDirNames) return null
    if (lower.startsWith("c:/program files/windowsapps/") ||
        lower.startsWith("c:/program files (x86)/windowsapps/")
    ) {
        return null
    }
    val allowedRoot = when {
        lower.startsWith("c:/program files (x86)/") -> "c:/program files (x86)/"
        lower.startsWith("c:/program files/") -> "c:/program files/"
        lower.startsWith("c:/programdata/") -> "c:/programdata/"
        lower.startsWith("$homeLower/appdata/local/programs/") -> "$homeLower/appdata/local/programs/"
        lower.startsWith("$homeLower/appdata/local/") -> "$homeLower/appdata/local/"
        lower.startsWith("$homeLower/appdata/roaming/") -> "$homeLower/appdata/roaming/"
        lower.startsWith("$homeLower/appdata/locallow/") -> "$homeLower/appdata/locallow/"
        lower.startsWith("$homeLower/") -> "$homeLower/"
        else -> return null
    }
    val relative = lower.removePrefix(allowedRoot).trim('/')
    if (relative.isEmpty()) return null
    if (allowedRoot == "$homeLower/" &&
        (relative == "appdata" || relative.startsWith("appdata/"))
    ) {
        return null
    }
    if (allowedRoot == "$homeLower/appdata/local/" &&
        (relative == "temp" || relative.startsWith("temp/"))
    ) {
        return null
    }
    if (derived && allowedRoot.startsWith("c:/program files") && relative.startsWith("common files/")) {
        return null
    }
    if (derived && allowedRoot == "c:/programdata/") {
        val firstSegment = relative.substringBefore('/')
        if (firstSegment == "microsoft" || firstSegment == "windows" || firstSegment == "packages") return null
    }
    return canonical
}

private fun resolveWindowsEntryAppPath(entry: WindowsUninstallEntry, home: String): String? {
    val explicit = entry.installLocation.trim().trim('"')
    if (explicit.isNotEmpty()) {
        val candidate = FileOps.canonicalize(explicit)
        val stat = FileOps.stat(candidate)
        if (stat != null && !stat.isSymbolicLink) {
            if (stat.isDirectory) {
                safeWindowsAppDirectory(candidate, home, derived = false)?.let { return it }
            } else if (stat.isRegularFile) {
                val parent = FileOps.dirname(candidate)
                if (parent.isNotBlank() && parent != candidate) {
                    safeWindowsAppDirectory(parent, home, derived = true)?.let { return it }
                }
            }
        }
    }
    val iconPath = windowsDisplayIconPath(entry.displayIcon)
    if (iconPath != null) resolveWindowsFileCandidate(iconPath, home)?.let { return it }
    val uninstallPath = windowsCommandExecutablePath(entry.uninstallString)
    if (uninstallPath != null) resolveWindowsFileCandidate(uninstallPath, home)?.let { return it }
    val quietUninstallPath = windowsCommandExecutablePath(entry.quietUninstallString)
    if (quietUninstallPath != null) resolveWindowsFileCandidate(quietUninstallPath, home)?.let { return it }
    return null
}

private fun resolveWindowsFileCandidate(rawPath: String, home: String): String? {
    val value = rawPath.trim().trim('"')
    if (value.isEmpty()) return null
    val candidate = FileOps.canonicalize(value)
    if (candidate.isBlank()) return null
    val stat = FileOps.stat(candidate) ?: return null
    if (stat.isSymbolicLink) return null
    if (stat.isDirectory) return safeWindowsAppDirectory(candidate, home, derived = true)
    if (!stat.isRegularFile) return null
    val parent = FileOps.dirname(candidate)
    if (parent.isBlank() || parent == candidate) return null
    return safeWindowsAppDirectory(parent, home, derived = true)
}

private data class WindowsAppDraft(
    val id: String,
    val name: String,
    val appPath: String,
    val appSize: Long,
    val isRegistryOnly: Boolean,
    val publisher: String = "",
    val version: String = "",
    val registryKeyPath: String? = null,
    val registryView: WindowsRegistryView = WindowsRegistryView.Default,
    val uninstallString: String = "",
    val quietUninstallString: String = "",
    val isMsi: Boolean = false,
    val productCode: String? = null,
    val estimatedSizeBytes: Long = 0L,
    val additionalRegistryEntries: List<WindowsUninstallEntry> = emptyList(),
) {
    val pathKey: String? get() = if (!isRegistryOnly && appPath.isNotBlank()) FileOps.canonicalize(appPath).lowercase() else null
    val nameKey: String get() = name.trim().lowercase()
}

private fun windowsRegistrySyntheticPath(entry: WindowsUninstallEntry): String {
    val suffix = when (entry.registryView) {
        WindowsRegistryView.Registry64 -> "@64"
        WindowsRegistryView.Registry32 -> "@32"
        WindowsRegistryView.Default -> ""
    }
    return "registry:${entry.registryKeyPath}$suffix"
}

private fun windowsDraftFromDirectory(appPath: String): WindowsAppDraft? {
    if (FileOps.isSymlink(appPath)) return null
    val name = FileOps.basename(appPath)
    if (name.isBlank()) return null
    return WindowsAppDraft(
        id = appPath,
        name = name,
        appPath = appPath,
        appSize = FileOps.treeSize(appPath),
        isRegistryOnly = false,
    )
}

private fun windowsDraftFromEntry(
    entry: WindowsUninstallEntry,
    resolvedPath: String?,
): WindowsAppDraft {
    val registryOnly = resolvedPath == null
    val appPath = resolvedPath ?: windowsRegistrySyntheticPath(entry)
    return WindowsAppDraft(
        id = appPath,
        name = entry.displayName.trim(),
        appPath = appPath,
        appSize = if (resolvedPath != null) FileOps.treeSize(resolvedPath) else 0L,
        isRegistryOnly = registryOnly,
        publisher = entry.publisher.trim(),
        version = entry.displayVersion.trim(),
        registryKeyPath = entry.registryKeyPath.takeIf { it.isNotBlank() },
        registryView = entry.registryView,
        uninstallString = entry.uninstallString,
        quietUninstallString = entry.quietUninstallString,
        isMsi = entry.isMsi,
        productCode = entry.productCode,
        estimatedSizeBytes = entry.estimatedSizeBytes.coerceAtLeast(0L),
    )
}

private fun mergeWindowsRegistration(
    current: WindowsAppDraft,
    entry: WindowsUninstallEntry,
    resolvedPath: String?,
): WindowsAppDraft {
    val name = entry.displayName.trim().ifEmpty { current.name }
    val realPath = when {
        !current.isRegistryOnly && current.appPath.isNotBlank() -> current.appPath
        resolvedPath != null -> resolvedPath
        else -> ""
    }
    val registryOnly = realPath.isBlank()
    val appSize = when {
        !registryOnly && current.isRegistryOnly -> FileOps.treeSize(realPath)
        else -> current.appSize
    }
    val existingKey = current.registryKeyPath
    val additional = ArrayList(current.additionalRegistryEntries)
    val hasEntry = entry.registryKeyPath.isBlank() ||
        (existingKey == entry.registryKeyPath && current.registryView == entry.registryView) ||
        additional.any { it.registryKeyPath == entry.registryKeyPath && it.registryView == entry.registryView }
    if (existingKey != null && !hasEntry) additional += entry
    val keepsPrimary = existingKey != null
    return current.copy(
        name = name,
        appPath = if (registryOnly) current.appPath else realPath,
        appSize = appSize,
        isRegistryOnly = registryOnly,
        publisher = entry.publisher.trim().ifEmpty { current.publisher },
        version = entry.displayVersion.trim().ifEmpty { current.version },
        registryKeyPath = if (keepsPrimary) existingKey else entry.registryKeyPath.takeIf { it.isNotBlank() },
        registryView = if (keepsPrimary) current.registryView else entry.registryView,
        uninstallString = entry.uninstallString.ifBlank { current.uninstallString },
        quietUninstallString = entry.quietUninstallString.ifBlank { current.quietUninstallString },
        isMsi = current.isMsi || entry.isMsi,
        productCode = current.productCode ?: entry.productCode,
        estimatedSizeBytes = if (entry.estimatedSizeBytes > 0L) entry.estimatedSizeBytes else current.estimatedSizeBytes,
        additionalRegistryEntries = additional,
    )
}

private fun mergeWindowsApps(
    directoryApps: List<WindowsAppDraft>,
    entries: List<WindowsUninstallEntry>,
    home: String,
): List<InstalledApp> {
    val drafts = ArrayList<WindowsAppDraft>()
    val byPath = HashMap<String, Int>()
    val byName = HashMap<String, Int>()

    fun register(draft: WindowsAppDraft, index: Int) {
        draft.pathKey?.let { key -> if (key !in byPath) byPath[key] = index }
        val nameKey = draft.nameKey
        if (nameKey.isNotEmpty()) {
            val current = byName[nameKey]
            val currentDraft = current?.let { drafts[it] }
            if (currentDraft == null || (currentDraft.isRegistryOnly && !draft.isRegistryOnly)) byName[nameKey] = index
        }
    }

    for (draft in directoryApps) {
        val key = draft.pathKey
        if (key != null && key in byPath) continue
        val index = drafts.size
        drafts += draft
        register(draft, index)
    }

    for (entry in entries) {
        val displayName = entry.displayName.trim()
        if (displayName.isEmpty()) continue
        val resolvedPath = resolveWindowsEntryAppPath(entry, home)
        val pathKey = resolvedPath?.let { FileOps.canonicalize(it).lowercase() }
        val nameKey = displayName.lowercase()
        val existingIndex = pathKey?.let { byPath[it] } ?: byName[nameKey]
        if (existingIndex != null) {
            val updated = mergeWindowsRegistration(drafts[existingIndex], entry, resolvedPath)
            drafts[existingIndex] = updated
            register(updated, existingIndex)
        } else {
            val draft = windowsDraftFromEntry(entry, resolvedPath)
            val index = drafts.size
            drafts += draft
            register(draft, index)
        }
    }

    return drafts.map { draft ->
        val realPath = if (!draft.isRegistryOnly && draft.appPath.isNotBlank()) draft.appPath else ""
        val extraNames = ArrayList<String>()
        if (realPath.isNotBlank()) {
            val baseName = FileOps.basename(realPath)
            if (baseName.isNotBlank()) extraNames += baseName
        }
        val leftovers = windowsLeftovers(
            name = draft.name,
            appPath = realPath,
            home = home,
            publisher = draft.publisher,
            extraNames = extraNames,
        )
        InstalledApp(
            id = draft.id,
            name = draft.name,
            appPath = draft.appPath,
            appSize = draft.appSize,
            leftovers = leftovers,
            publisher = draft.publisher,
            version = draft.version,
            registryKeyPath = draft.registryKeyPath,
            registryView = draft.registryView,
            uninstallString = draft.uninstallString,
            quietUninstallString = draft.quietUninstallString,
            isMsi = draft.isMsi,
            productCode = draft.productCode,
            isRegistryOnly = draft.isRegistryOnly,
            estimatedSizeBytes = draft.estimatedSizeBytes,
            additionalRegistryEntries = draft.additionalRegistryEntries,
        )
    }
}

private fun windowsEntryForApp(app: InstalledApp): WindowsUninstallEntry = WindowsUninstallEntry(
    displayName = app.name,
    installLocation = if (!app.isRegistryOnly) app.appPath else "",
    uninstallString = app.uninstallString,
    quietUninstallString = app.quietUninstallString,
    estimatedSizeBytes = app.estimatedSizeBytes,
    registryKeyPath = app.registryKeyPath.orEmpty(),
    productCode = app.productCode,
    isMsi = app.isMsi,
    publisher = app.publisher,
    displayVersion = app.version,
    registryView = app.registryView,
)

private suspend fun scanWindowsInstalledApps(
    home: String,
    appRoots: List<String>?,
    reporter: ProgressReporter,
    isCancelled: () -> Boolean,
): List<InstalledApp> {
    reporter.report(0.05f, "正在读取 Windows 卸载注册表", detail = "HKCU / HKLM Uninstall", force = true)
    val entries = if (isCancelled()) {
        emptyList()
    } else {
        runCatching { scanWindowsUninstallEntries() }.getOrDefault(emptyList())
    }
    val roots = appRoots ?: listOf(
        "$home/AppData/Local/Programs",
        "C:/Program Files",
        "C:/Program Files (x86)",
    )
    val paths = ArrayList<String>()
    for (root in roots) {
        if (!FileOps.isDirectory(root)) continue
        for (child in FileOps.childPaths(root).sorted()) {
            if (FileOps.isDirectory(child) && !FileOps.basename(child).startsWith(".")) paths.add(child)
        }
    }
    val totalSteps = maxOf(paths.size + entries.size, 1)
    val semaphore = Semaphore(minOf(8, cn.enaium.lemon.platform.cpuCount().coerceAtLeast(1)))
    val stateMutex = Mutex()
    var done = 0
    val directoryDrafts = coroutineScope {
        paths.map { path ->
            async(Dispatchers.IO) {
                if (isCancelled()) return@async null
                semaphore.withPermit {
                    if (isCancelled()) return@withPermit null
                    val name = FileOps.basename(path)
                    stateMutex.withLock {
                        reporter.report(
                            done.toFloat() / totalSteps,
                            "正在分析 $name",
                            path,
                            "正在统计应用体积与残留文件",
                        )
                    }
                    val draft = runCatching { windowsDraftFromDirectory(path) }.getOrNull()
                    stateMutex.withLock {
                        done++
                        reporter.report(
                            done.toFloat() / totalSteps,
                            "已完成 $done / $totalSteps 个应用",
                            path,
                            if (entries.isNotEmpty()) "正在合并卸载注册表信息" else "正在统计应用体积与残留文件",
                        )
                    }
                    draft
                }
            }
        }.awaitAll().filterNotNull()
    }
    val merged = runCatching { mergeWindowsApps(directoryDrafts, entries, home) }.getOrDefault(emptyList())
    val sorted = merged.sortedWith(compareByDescending<InstalledApp> { it.totalSize }.thenBy { it.name })
    reporter.report(
        1f,
        if (isCancelled()) "已停止扫描" else "扫描完成",
        detail = if (sorted.isEmpty()) "没有找到已安装的应用" else "共找到 ${sorted.size} 个已安装应用",
        force = true,
    )
    return sorted
}

suspend fun scanInstalledApps(
    platform: LemonPlatform,
    home: String,
    appRoots: List<String>? = null,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): List<InstalledApp> = withContext(Dispatchers.IO) {
    val reporter = ProgressReporter(onProgress)
    reporter.report(null, "正在查找已安装的应用", detail = "读取应用目录", force = true)
    val appPaths: List<String>
    val builder: suspend (String) -> InstalledApp?
    when (platform) {
        LemonPlatform.MacOS -> {
            val roots = appRoots ?: listOf("/Applications", "$home/Applications")
            val paths = ArrayList<String>()
            for (root in roots) {
                if (!FileOps.isDirectory(root)) continue
                for (child in FileOps.childPaths(root).sorted()) {
                    if (FileOps.basename(child).endsWith(".app", ignoreCase = true)) paths.add(child)
                }
            }
            appPaths = paths
            builder = { path -> buildMacApp(path, home) }
        }
        LemonPlatform.Linux -> {
            val roots = appRoots ?: listOf(
                "$home/.local/share/applications",
                "$home/.local/share/flatpak/exports/share/applications",
                "/var/lib/flatpak/exports/share/applications",
                "/var/lib/snapd/desktop/applications",
            )
            val byDesktopId = LinkedHashMap<String, String>()
            for (root in roots) {
                if (!FileOps.isDirectory(root)) continue
                for (child in FileOps.childPaths(root).sorted()) {
                    val fileName = FileOps.basename(child)
                    if (!fileName.endsWith(".desktop", ignoreCase = true)) continue
                    val desktopId = fileName.dropLast(".desktop".length).lowercase()
                    if (desktopId.isNotEmpty() && desktopId !in byDesktopId) {
                        byDesktopId[desktopId] = child
                    }
                }
            }
            appPaths = byDesktopId.values.toList()
            builder = { path -> buildLinuxApp(path, home) }
        }
        LemonPlatform.Windows -> {
            return@withContext scanWindowsInstalledApps(home, appRoots, reporter, isCancelled)
        }
    }
    val total = appPaths.size
    if (total == 0) {
        reporter.report(1f, "扫描完成", detail = "没有找到已安装的应用", force = true)
        return@withContext emptyList()
    }
    val semaphore = Semaphore(minOf(8, cn.enaium.lemon.platform.cpuCount().coerceAtLeast(1)))
    val stateMutex = Mutex()
    var done = 0
    val apps = coroutineScope {
        appPaths.map { path ->
            async(Dispatchers.IO) {
                if (isCancelled()) return@async null
                semaphore.withPermit {
                    if (isCancelled()) return@withPermit null
                    val name = FileOps.basename(path)
                    stateMutex.withLock {
                        reporter.report(
                            done.toFloat() / total,
                            "正在分析 $name",
                            path,
                            "已完成 $done / $total 个应用",
                            force = true,
                        )
                    }
                    val app = runCatching { builder(path) }.getOrNull()
                    stateMutex.withLock {
                        done++
                        reporter.report(
                            done.toFloat() / total,
                            "已完成 ${done} / $total 个应用",
                            path,
                            "正在统计应用体积与残留文件",
                        )
                    }
                    app
                }
            }
        }.awaitAll().filterNotNull()
    }
    val sorted = apps.sortedWith(compareByDescending<InstalledApp> { it.totalSize }.thenBy { it.name })
    reporter.report(
        1f,
        if (isCancelled()) "已停止扫描" else "扫描完成",
        detail = "共找到 ${sorted.size} 个已安装应用",
        force = true,
    )
    sorted
}

suspend fun uninstallApps(
    platform: LemonPlatform,
    home: String,
    apps: List<InstalledApp>,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
    disposition: Disposition = Disposition.TRASH,
): CleanReport = withContext(Dispatchers.IO) {
    val reporter = ProgressReporter(onProgress)
    var freed = 0L
    var removed = 0
    var skipped = 0
    val failures = ArrayList<CleanFailure>()
    val appsForTargets = if (platform == LemonPlatform.Linux) {
        val filtered = ArrayList<InstalledApp>()
        for (app in apps) {
            if (isCancelled()) break
            val packageKind = app.linuxPackageKind
            val packageId = app.linuxPackageId
            if (packageKind != null && packageId != null) {
                reporter.report(null, "正在卸载 ${app.name}", app.appPath, "正在调用 $packageKind 卸载器", force = true)
                val result = uninstallLinuxPackage(packageKind, packageId, app.linuxPackageSystem)
                if (result.success) {
                    removed++
                    filtered += app
                } else {
                    skipped++
                    failures.add(CleanFailure(app.appPath.ifBlank { app.name }, result.message.ifBlank { "无法卸载应用" }))
                }
            } else {
                filtered += app
            }
        }
        filtered
    } else {
        apps
    }
    val targets = appsForTargets.flatMap { it.targets }.distinctBy { FileOps.canonicalize(it.path) }
    val succeededTargets = HashSet<String>()
    for ((index, target) in targets.withIndex()) {
        if (isCancelled()) break
        reporter.report(
            index.toFloat() / targets.size.coerceAtLeast(1),
            "正在卸载",
            target.path,
            "已完成 $index / ${targets.size} 项",
            force = true,
        )
        val canonical = FileOps.canonicalize(target.path)
        if (!isSafeUninstallTarget(target.path, platform, home)) {
            skipped++
            failures.add(CleanFailure(target.path, "路径未通过卸载安全检查"))
        } else {
            val result = FileOps.deletePath(target.path, disposition, home = home)
            if (result.isSuccess) {
                freed += target.size
                removed++
                succeededTargets += canonical
            } else {
                failures.add(CleanFailure(target.path, result.exceptionOrNull()?.message ?: "删除失败"))
            }
        }
        reporter.report(
            (index + 1).toFloat() / targets.size.coerceAtLeast(1),
            "正在卸载",
            target.path,
            "已完成 ${index + 1} / ${targets.size} 项",
        )
    }
    if (platform == LemonPlatform.Windows) {
        val removedRegistrations = HashSet<String>()
        for (app in apps) {
            if (isCancelled()) break
            val registrations = ArrayList<WindowsUninstallEntry>()
            if (!app.registryKeyPath.isNullOrBlank()) registrations += windowsEntryForApp(app)
            registrations += app.additionalRegistryEntries.filter { it.registryKeyPath.isNotBlank() }
            if (registrations.isEmpty()) continue
            val appCanonical = if (!app.isRegistryOnly && app.appPath.isNotBlank()) {
                FileOps.canonicalize(app.appPath)
            } else {
                null
            }
            if (appCanonical != null && appCanonical !in succeededTargets) continue
            for (entry in registrations) {
                val registrationKey = "${entry.registryKeyPath}|${entry.registryView}"
                if (!removedRegistrations.add(registrationKey)) continue
                if (!isWindowsUninstallRegistryPath(entry.registryKeyPath)) {
                    failures.add(CleanFailure(entry.registryKeyPath, "卸载注册信息路径未通过安全检查"))
                    continue
                }
                if (removeWindowsUninstallRegistration(entry)) {
                    removed++
                } else {
                    failures.add(CleanFailure(entry.registryKeyPath, "无法移除 Windows 卸载注册信息"))
                }
            }
        }
    }
    reporter.report(1f, "卸载完成", detail = "已移除 $removed 项目标", force = true)
    CleanReport(freed, removed, failures, skipped)
}

private data class OwnedDirTask(val path: String, val nodeIndex: Int)

/**
 * Walks the whole directory tree as a streaming work queue: every directory is an
 * independent task picked by a worker, so no giant per-level buffers are allocated
 * and memory/GC pressure stays flat while the result count grows.
 * Returns direct children plus cached recursive sizes for every directory.
 */
suspend fun analyzeDirectoryTree(
    root: String,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): DiskAnalysisResult = withContext(Dispatchers.IO) {
    if (!FileOps.isDirectory(root)) return@withContext DiskAnalysisResult(emptyList(), emptyMap())
    val reporter = ProgressReporter(onProgress, minIntervalMs = 120L)
    reporter.report(null, "正在统计目录空间", root, "准备分析目录", force = true)

    val dirPaths = ArrayList<String>()
    val dirParents = ArrayList<Int>()
    val dirTotals = ArrayList<Long>()
    dirPaths.add(root)
    dirParents.add(-1)
    dirTotals.add(0L)
    var visitedFiles = 0L
    var visitedDirs = 0L

    val mutex = Mutex()
    val queue = ArrayDeque<OwnedDirTask>()
    queue.addLast(OwnedDirTask(root, 0))
    var inFlight = 0
    var waiting = 0
    val wakeups = Channel<Unit>(Channel.UNLIMITED)

    fun wakeLocked() {
        if (queue.isNotEmpty() || inFlight == 0) {
            val toWake = if (inFlight == 0 && queue.isEmpty()) waiting else minOf(waiting, queue.size)
            repeat(toWake) {
                waiting--
                wakeups.trySend(Unit)
            }
        }
    }

    val workers = minOf(16, (cn.enaium.lemon.platform.cpuCount().coerceAtLeast(4) * 2))
    var rootChildren: List<WalkEntry> = emptyList()
    coroutineScope {
        val jobs = List(workers) {
            launch(Dispatchers.IO) {
                while (!isCancelled()) {
                    var waited = false
                    var done = false
                    val task = mutex.withLock {
                        when {
                            queue.isNotEmpty() -> {
                                inFlight++
                                queue.removeFirst()
                            }
                            inFlight == 0 -> {
                                done = true
                                null
                            }
                            else -> {
                                waiting++
                                waited = true
                                null
                            }
                        }
                    }
                    if (done) break
                    if (task == null) {
                        if (waited) {
                            wakeups.receive()
                            continue
                        }
                        continue
                    }
                    if (isCancelled()) {
                        mutex.withLock {
                            inFlight--
                            while (waiting > 0) {
                                waiting--
                                wakeups.trySend(Unit)
                            }
                        }
                        break
                    }
                    val ownFileSize: Long
                    val addedFiles: Int
                    val lastScannedFile: String
                    val childDirs: List<String>
                    val directChildren: List<WalkEntry>?
                    if (task.nodeIndex == 0) {
                        val entries = FileOps.listChildren(task.path)
                        val dirs = ArrayList<String>()
                        var bytes = 0L
                        var count = 0
                        var lastFile = ""
                        for (entry in entries) {
                            if (entry.isDirectory) {
                                dirs.add(entry.path)
                            } else {
                                bytes += entry.diskSize
                                count++
                                lastFile = entry.path
                            }
                        }
                        ownFileSize = bytes
                        addedFiles = count
                        lastScannedFile = lastFile
                        childDirs = dirs
                        directChildren = entries
                    } else {
                        val summary = scanDirectoryForDisk(task.path)
                        ownFileSize = summary?.fileBytes ?: 0L
                        addedFiles = summary?.fileCount ?: 0
                        lastScannedFile = summary?.lastFilePath.orEmpty()
                        childDirs = summary?.childDirs.orEmpty()
                        directChildren = null
                    }
                    var snapshotDirs = 0L
                    var snapshotFiles = 0L
                    mutex.withLock {
                        dirTotals[task.nodeIndex] = dirTotals[task.nodeIndex] + ownFileSize
                        visitedFiles += addedFiles
                        visitedDirs++
                        if (directChildren != null) rootChildren = directChildren
                        for (childPath in childDirs) {
                            val childIndex = dirPaths.size
                            dirPaths.add(childPath)
                            dirParents.add(task.nodeIndex)
                            dirTotals.add(0L)
                            queue.addLast(OwnedDirTask(childPath, childIndex))
                        }
                        inFlight--
                        wakeLocked()
                        snapshotDirs = visitedDirs
                        snapshotFiles = visitedFiles
                    }
                    reporter.report(
                        null,
                        "正在统计目录空间",
                        lastScannedFile.ifEmpty { task.path },
                        "已分析 $snapshotDirs 个目录 · $snapshotFiles 个文件",
                    )
                }
            }
        }
        jobs.forEach { it.join() }
    }

    if (isCancelled()) {
        return@withContext DiskAnalysisResult(emptyList(), emptyMap())
    }

    // Children always have a larger index than their parent, so reverse order is bottom-up.
    for (index in dirPaths.indices.reversed()) {
        val parent = dirParents[index]
        if (parent >= 0) {
            dirTotals[parent] = dirTotals[parent] + dirTotals[index]
        }
    }
    val directorySizes = HashMap<String, Long>(dirPaths.size.coerceAtLeast(16) * 2)
    for (index in dirPaths.indices) {
        directorySizes[dirPaths[index]] = dirTotals[index]
    }
    val entries = rootChildren
        .map { child ->
            val size = if (child.isDirectory) directorySizes[child.path] ?: 0L else child.diskSize
            DiskEntry(child.path, child.name, size, child.isDirectory)
        }
        .sortedWith(compareByDescending<DiskEntry> { it.size }.thenBy { it.name })
    reporter.report(
        1f,
        "分析完成",
        detail = "共检查 $visitedFiles 个文件、$visitedDirs 个目录",
        force = true,
    )
    DiskAnalysisResult(entries, directorySizes)
}

suspend fun analyzeDirectory(
    path: String,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): List<DiskEntry> = analyzeDirectoryTree(path, onProgress, isCancelled).entries
