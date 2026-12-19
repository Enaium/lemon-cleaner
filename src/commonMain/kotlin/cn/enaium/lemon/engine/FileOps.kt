package cn.enaium.lemon.engine

import cn.enaium.lemon.platform.DirEntryInfo
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.platform.PathStat
import cn.enaium.lemon.platform.cpuCount
import cn.enaium.lemon.platform.currentPlatform
import cn.enaium.lemon.platform.homeDirectory
import cn.enaium.lemon.platform.listDirectoryEntries
import cn.enaium.lemon.platform.movePathToTrash
import cn.enaium.lemon.platform.statPath
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.readString
import io.github.vinceglb.filekit.source
import io.github.vinceglb.filekit.writeString
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.readByteArray

data class WalkEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val depth: Int,
    /** Allocated physical bytes for disk-analysis accounting; logical size stays in [size]. */
    val diskSize: Long = size,
)

/**
 * File system facade over FileKit's [PlatformFile]. Hot scanning loops use a
 * single lstat/GetFileAttributesEx call per entry so large trees stay fast,
 * while deletion and content reads go through FileKit.
 */
object FileOps {
    fun platformFile(path: String): PlatformFile = PlatformFile(path)

    fun stat(path: String): PathStat? = runCatching { statPath(path) }.getOrNull()

    fun exists(path: String): Boolean = stat(path) != null

    fun isDirectory(path: String): Boolean = stat(path)?.isDirectory == true

    fun isRegularFile(path: String): Boolean = stat(path)?.isRegularFile == true

    fun isSymlink(path: String): Boolean = stat(path)?.isSymbolicLink == true

    fun sizeOfFile(path: String): Long = stat(path)?.takeIf { it.isRegularFile }?.size ?: 0L

    fun listEntries(path: String): List<DirEntryInfo> =
        runCatching { listDirectoryEntries(path) }.getOrNull().orEmpty()

    /** Fast directory child path listing using one native directory enumeration. */
    fun childPaths(path: String): List<String> = listEntries(path).map { it.path }

    fun displayPath(path: String, home: String): String {
        val normalizedHome = normalizePath(home)
        val normalized = normalizePath(path)
        return when {
            normalized == normalizedHome -> "~"
            normalized.startsWith("$normalizedHome/") -> "~/" + normalized.removePrefix("$normalizedHome/")
            else -> normalized
        }
    }

    fun basename(path: String): String {
        val trimmed = path.trimEnd('/', '\\')
        if (trimmed.isEmpty()) return path
        val slash = trimmed.lastIndexOfAny(charArrayOf('/', '\\'))
        return if (slash < 0) trimmed else trimmed.substring(slash + 1)
    }

    fun dirname(path: String): String {
        val normalized = normalizePath(path)
        val slash = normalized.lastIndexOf('/')
        return when {
            slash < 0 -> ""
            slash == 0 -> "/"
            else -> normalized.substring(0, slash)
        }
    }

    fun normalizePath(path: String): String {
        if (path.isEmpty()) return path
        var value = path.replace('\\', '/')
        while (value.length > 1 && value.endsWith('/')) {
            if (value.length == 3 && value[1] == ':') break
            value = value.dropLast(1)
        }
        return value
    }

    /** Resolves `.` and `..` segments textually without touching the OS. */
    fun canonicalize(path: String): String {
        val normalized = normalizePath(path)
        if (normalized.isEmpty()) return normalized
        val absolute = normalized.startsWith("/")
        val prefix = if (normalized.length >= 2 && normalized[1] == ':') normalized.substring(0, 2) else ""
        val rest = when {
            prefix.isNotEmpty() -> normalized.substring(2).trimStart('/')
            absolute -> normalized.trimStart('/')
            else -> normalized
        }
        val segments = ArrayDeque<String>()
        for (part in rest.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty() && segments.last() != "..") segments.removeLast() else if (!absolute && prefix.isEmpty()) segments.addLast(part)
                else -> segments.addLast(part)
            }
        }
        val body = segments.joinToString("/")
        return when {
            prefix.isNotEmpty() -> prefix + "/" + body
            absolute -> "/" + body
            else -> body
        }.let { if (it.length > 1) it.trimEnd('/') else it }
    }

    fun expandTilde(value: String, home: String): String {
        val normalizedHome = normalizePath(home)
        return when {
            value == "~" -> normalizedHome
            value.startsWith("~/") -> "$normalizedHome/${value.substring(2)}"
            value.startsWith("~\\") -> "$normalizedHome/${value.substring(2).replace('\\', '/')}"
            else -> value.replace('\\', '/')
        }
    }

    fun join(base: String, child: String): String {
        val left = normalizePath(base)
        val right = child.trimStart('/', '\\').replace('\\', '/')
        return when {
            left.isEmpty() -> right
            left == "/" -> "/$right"
            else -> "$left/$right"
        }
    }

    /**
     * Walks descendants depth-first without following symlinks.
     * [onEntry] returns false to skip descending into a directory. Errors on individual
     * directories are swallowed so one unreadable folder does not abort a scan.
     */
    fun walkDescendants(
        root: String,
        maxDepth: Int = Int.MAX_VALUE,
        includeRoot: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onEntry: (WalkEntry) -> Boolean,
    ) {
        val rootStat = stat(root) ?: return
        if (rootStat.isSymbolicLink) return
        if (!rootStat.isDirectory && !rootStat.isRegularFile) return
        if (includeRoot) {
            val entry = WalkEntry(root, basename(root), rootStat.isDirectory, rootStat.size, 0)
            if (!onEntry(entry)) return
        }
        if (rootStat.isDirectory) {
            walkChildren(root, 1, maxDepth, isCancelled, onEntry)
        }
    }

    private fun walkChildren(
        directory: String,
        depth: Int,
        maxDepth: Int,
        isCancelled: () -> Boolean,
        onEntry: (WalkEntry) -> Boolean,
    ) {
        if (depth > maxDepth) return
        for (entry in listEntries(directory)) {
            if (isCancelled()) return
            if (entry.isSymbolicLink) continue
            if (!entry.isDirectory && !entry.isRegularFile) continue
            if (entry.name.isEmpty()) continue
            val walkEntry = WalkEntry(
                path = entry.path,
                name = entry.name,
                isDirectory = entry.isDirectory,
                size = if (entry.isDirectory) 0L else entry.size,
                depth = depth,
                diskSize = if (entry.isDirectory) 0L else entry.diskSize,
            )
            val proceed = onEntry(walkEntry)
            if (entry.isDirectory && proceed) {
                walkChildren(entry.path, depth + 1, maxDepth, isCancelled, onEntry)
            }
        }
    }

    /** Sum of regular file sizes under [path], never following symlinks. */
    fun treeSize(path: String): Long {
        val rootStat = stat(path) ?: return 0L
        if (rootStat.isSymbolicLink) return 0L
        if (rootStat.isRegularFile) return rootStat.size
        if (!rootStat.isDirectory) return 0L
        var total = 0L
        walkDescendants(path) { entry ->
            if (!entry.isDirectory) total += entry.size
            true
        }
        return total
    }

    fun countDescendants(path: String): Int {
        var count = 0
        walkDescendants(path) {
            count++
            true
        }
        return count
    }

    fun listChildren(path: String): List<WalkEntry> {
        if (!isDirectory(path)) return emptyList()
        val result = ArrayList<WalkEntry>()
        for (entry in listEntries(path)) {
            if (entry.isSymbolicLink) continue
            if (!entry.isDirectory && !entry.isRegularFile) continue
            result.add(
                WalkEntry(
                    path = entry.path,
                    name = entry.name,
                    isDirectory = entry.isDirectory,
                    size = if (entry.isDirectory) 0L else entry.size,
                    depth = 1,
                    diskSize = if (entry.isDirectory) 0L else entry.diskSize,
                ),
            )
        }
        return result
    }

    /**
     * Permanently removes a path. User-facing cleanup should call [deletePath], whose
     * default disposition is recoverable trash.
     */
    private suspend fun permanentlyDeletePath(path: String): Result<Unit> = runCatching {
        val file = PlatformFile(path)
        if (runCatching { file.exists() }.getOrDefault(false)) {
            file.delete(mustExist = false, recursively = true)
        }
    }

    /**
     * Moves a path, creating its parent first. An atomic native rename is attempted
     * before falling back to a complete copy; the source is deleted only after the
     * copy succeeds.
     */
    suspend fun movePath(source: String, destination: String): Result<Unit> = runCatching {
        val sourceCanonical = canonicalize(source)
        val destinationCanonical = canonicalize(destination)
        require(sourceCanonical.isNotBlank()) { "Source path is empty" }
        require(destinationCanonical.isNotBlank()) { "Destination path is empty" }
        require(sourceCanonical != destinationCanonical) { "Source and destination are identical" }
        require(stat(source) != null) { "Source does not exist: $source" }
        if (isDirectory(source) && destinationCanonical.startsWith("$sourceCanonical/")) {
            error("Destination is inside source: $destination")
        }
        require(stat(destination) == null) { "Destination already exists: $destination" }
        dirname(destination).takeIf { it.isNotEmpty() }?.let {
            SystemFileSystem.createDirectories(Path(it))
        }
        try {
            SystemFileSystem.atomicMove(Path(source), Path(destination))
        } catch (_: UnsupportedOperationException) {
            copyPath(source, destination)
            permanentlyDeletePath(source).getOrThrow()
        } catch (error: IOException) {
            // Cross-device moves commonly surface as an I/O exception rather than
            // UnsupportedOperationException. Retry only through verified copy/delete.
            if (stat(source) == null || stat(destination) != null) throw error
            copyPath(source, destination)
            permanentlyDeletePath(source).getOrThrow()
        }
    }

    private fun copyPath(source: String, destination: String) {
        val sourceStat = stat(source) ?: error("Source does not exist: $source")
        if (sourceStat.isSymbolicLink) error("Symbolic links cannot be moved")
        if (sourceStat.isDirectory) {
            SystemFileSystem.createDirectories(Path(destination))
            for (entry in listEntries(source)) {
                if (entry.isSymbolicLink) error("Symbolic links inside a directory cannot be moved safely")
                copyPath(entry.path, join(destination, entry.name))
            }
        } else if (sourceStat.isRegularFile) {
            dirname(destination).takeIf { it.isNotEmpty() }?.let {
                SystemFileSystem.createDirectories(Path(it))
            }
            SystemFileSystem.source(Path(source)).use { input ->
                SystemFileSystem.sink(Path(destination)).use { output ->
                    val bufferedInput = input.buffered()
                    val bufferedOutput = output.buffered()
                    val buffer = Buffer()
                    while (true) {
                        val read = bufferedInput.readAtMostTo(buffer, 256 * 1024L)
                        if (read <= 0L) break
                        bufferedOutput.write(buffer, read)
                    }
                    bufferedOutput.flush()
                }
            }
        } else {
            error("Unsupported source type: $source")
        }
    }

    /** Moves a path to the native recoverable trash. Windows reports failure. */
    suspend fun trashPath(path: String, home: String = homeDirectory()): Result<Unit> = runCatching {
        if (stat(path) == null) return@runCatching
        val platform = currentPlatform()
        if (platform == LemonPlatform.Windows) {
            if (!movePathToTrash(path)) error("无法将文件移入 Windows 回收站，已拒绝永久删除")
            return@runCatching
        }
        val trashRoot = when (platform) {
            LemonPlatform.MacOS -> join(home, ".Trash")
            LemonPlatform.Linux -> join(home, ".local/share/Trash/files")
            LemonPlatform.Windows -> error("Recoverable trash is unavailable on Windows")
        }
        SystemFileSystem.createDirectories(Path(trashRoot))
        val baseName = basename(path).ifBlank { "lemon-item" }
        var destination = join(trashRoot, baseName)
        var suffix = 1
        while (stat(destination) != null) {
            destination = join(trashRoot, "$baseName.$suffix")
            suffix++
        }
        movePath(path, destination).getOrThrow()
        if (platform == LemonPlatform.Linux) {
            val infoRoot = join(home, ".local/share/Trash/info")
            SystemFileSystem.createDirectories(Path(infoRoot))
            val info = "[Trash Info]\nPath=${path.replace("%", "%25").replace("\n", "%0A").replace("\r", "%0D")}\nDeletionDate=unknown\n"
            PlatformFile(join(infoRoot, "${basename(destination)}.trashinfo")).writeString(info)
        }
    }

    /** Safe compatibility entry point: omitted dispositions mean recoverable trash. */
    suspend fun deletePath(
        path: String,
        disposition: Disposition = Disposition.TRASH,
        destination: String? = null,
        home: String = homeDirectory(),
    ): Result<Unit> = when (disposition) {
        Disposition.TRASH -> trashPath(path, home)
        Disposition.PERMANENT -> permanentlyDeletePath(path)
        Disposition.MOVE -> destination?.let { movePath(path, it) }
            ?: Result.failure(IllegalArgumentException("MOVE disposition requires a destination"))
    }

    /** Applies explicit move requests while retaining cancellation/progress hooks. */
    suspend fun moveSelectedTargets(
        requests: List<FileMoveRequest>,
        onProgress: (ProgressInfo) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): List<FileMoveReport> = withContext(Dispatchers.IO) {
        val reporter = ProgressReporter(onProgress)
        val reports = ArrayList<FileMoveReport>(requests.size)
        for ((index, request) in requests.withIndex()) {
            if (isCancelled()) break
            reporter.report(
                index.toFloat() / requests.size.coerceAtLeast(1),
                "正在移动",
                request.source,
                "已完成 $index / ${requests.size} 项",
                force = true,
            )
            val sourceSize = stat(request.source)?.let { if (it.isDirectory) treeSize(request.source) else it.size } ?: 0L
            val result = deletePath(request.source, request.disposition, request.destination)
            reports += if (result.isSuccess) {
                FileMoveReport(request, true, sourceSize)
            } else {
                FileMoveReport(request, false, reason = result.exceptionOrNull()?.message ?: "文件操作失败")
            }
            reporter.report(
                (index + 1).toFloat() / requests.size.coerceAtLeast(1),
                "正在移动",
                request.source,
                "已完成 ${index + 1} / ${requests.size} 项",
            )
        }
        reporter.report(1f, "移动完成", detail = "已完成 ${reports.count { it.success }} 项", force = true)
        reports
    }

    suspend fun readText(path: String): Result<String> = runCatching {
        PlatformFile(path).readString()
    }

    fun readBytesStreaming(path: String, chunkSize: Int = 256 * 1024, onChunk: (ByteArray, Int) -> Unit): Boolean =
        runCatching {
            PlatformFile(path).source().use { source ->
                val buffer = Buffer()
                while (true) {
                    val read = source.readAtMostTo(buffer, chunkSize.toLong())
                    if (read <= 0L) break
                    val chunk = buffer.readByteArray()
                    onChunk(chunk, chunk.size)
                }
            }
            true
        }.getOrDefault(false)

    /** Streaming byte-for-byte comparison; stops at the first differing chunk. */
    fun contentEquals(pathA: String, pathB: String, chunkSize: Int = 256 * 1024): Boolean =
        runCatching {
            if (stat(pathA)?.size != stat(pathB)?.size) return false
            PlatformFile(pathA).source().use { sourceA ->
                PlatformFile(pathB).source().use { sourceB ->
                    val bufferA = Buffer()
                    val bufferB = Buffer()
                    while (true) {
                        val readA = sourceA.readAtMostTo(bufferA, chunkSize.toLong())
                        val readB = sourceB.readAtMostTo(bufferB, chunkSize.toLong())
                        if (readA <= 0L || readB <= 0L) return readA == readB
                        if (readA != readB) return false
                        val bytesA = bufferA.readByteArray()
                        val bytesB = bufferB.readByteArray()
                        if (!bytesA.contentEquals(bytesB)) return false
                    }
                    @Suppress("UNREACHABLE_CODE")
                    true
                }
            }
        }.getOrDefault(false)

    data class ParallelPlan(
        val upperFiles: List<WalkEntry>,
        val taskDirs: List<String>,
    )

    /**
     * Splits a large tree at [splitDepth] so workers can scan independent subtrees in
     * parallel. Files above the split depth are returned directly; directories at the
     * split depth become parallel tasks.
     */
    suspend fun buildParallelPlan(root: String, splitDepth: Int = 5): ParallelPlan {
        val rootStat = stat(root) ?: return ParallelPlan(emptyList(), emptyList())
        if (!rootStat.isDirectory) {
            return if (rootStat.isRegularFile) {
                ParallelPlan(listOf(WalkEntry(root, basename(root), false, rootStat.size, 0)), emptyList())
            } else {
                ParallelPlan(emptyList(), emptyList())
            }
        }
        val upperFiles = ArrayList<WalkEntry>()
        val taskDirs = ArrayList<String>()
        val effectiveSplit = splitDepth.coerceAtLeast(1)
        var level = listOf(root)
        var depth = 0
        while (level.isNotEmpty() && depth < effectiveSplit) {
            depth++
            val entriesByDir = processDirsParallel(
                tasks = level,
                maxWorkers = 8,
                process = { dir -> dir to listEntries(dir) },
            )
            val next = ArrayList<String>()
            for ((_, entries) in entriesByDir) {
                for (entry in entries) {
                    if (entry.isSymbolicLink) continue
                    if (entry.isDirectory) {
                        if (depth >= effectiveSplit) {
                            taskDirs.add(entry.path)
                        } else {
                            next.add(entry.path)
                        }
                    } else if (entry.isRegularFile) {
                        upperFiles.add(WalkEntry(entry.path, entry.name, false, entry.size, depth))
                    }
                }
            }
            level = next
        }
        return ParallelPlan(upperFiles, taskDirs)
    }

    suspend fun <T, R> processDirsParallel(
        tasks: List<T>,
        maxWorkers: Int = 8,
        onTaskDone: (completed: Int, total: Int, task: T) -> Unit = { _, _, _ -> },
        process: (T) -> R,
    ): List<R> = withContext(Dispatchers.IO) {
        if (tasks.isEmpty()) return@withContext emptyList()
        val workers = minOf(maxWorkers, cpuCount().coerceAtLeast(1), tasks.size)
        val channel = Channel<T>(tasks.size)
        for (task in tasks) channel.trySend(task)
        channel.close()
        val counterMutex = Mutex()
        var completed = 0
        val total = tasks.size
        coroutineScope {
            val jobs = List(workers) {
                async(Dispatchers.IO) {
                    val local = ArrayList<R>()
                    for (task in channel) {
                        local.add(process(task))
                        counterMutex.withLock {
                            completed++
                            onTaskDone(completed, total, task)
                        }
                    }
                    local
                }
            }
            jobs.awaitAll().flatten()
        }
    }
}
