package cn.enaium.lemon.engine

import cn.enaium.compencil.thorvg.ThorVg
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.readBytes
import io.github.vinceglb.filekit.source
import kotlin.math.abs
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** A scanned image file and the inexpensive content signature used for grouping. */
data class SimilarPhotoEntry(
    val path: String,
    val size: Long,
    val fingerprint: Long,
) {
    val name: String get() = FileOps.basename(path)
}

/**
 * Files grouped either by perceptual image similarity (8x8 dHash + mean color)
 * or, for unsupported/undecodable formats, by identical size and content signature.
 * [perceptual] identifies groups found by decoded image similarity and [exactMatch]
 * records when a byte-for-byte comparison also confirmed the group.
 */
data class SimilarPhotoGroup(
    val size: Long,
    val fingerprint: Long,
    val entries: List<SimilarPhotoEntry>,
    val exactMatch: Boolean,
    val perceptual: Boolean = false,
) {
    val files: List<String> get() = entries.map { it.path }
    val wastedBytes: Long get() = (entries.sumOf { it.size } - (entries.maxOfOrNull { it.size } ?: 0L)).coerceAtLeast(0L)
}

data class SimilarPhotoScanReport(
    val groups: List<SimilarPhotoGroup>,
    val scannedFiles: Int,
    val candidateFiles: Int,
    val truncated: Boolean = false,
) {
    val groupCount: Int get() = groups.size
    val groupedFiles: Int get() = groups.sumOf { it.entries.size }
}

private const val PHOTO_FINGERPRINT_BYTES = 64 * 1024
private const val MAX_PERCEPTUAL_CANDIDATES = 2000
private const val MAX_DECODED_IMAGE_BYTES = 32 * 1024 * 1024
private const val MAX_SIMILAR_PHOTO_GROUPS = 1000
private const val MAX_SIMILAR_PHOTO_ENTRIES = 5000
private const val PERCEPTUAL_MAX_HAMMING = 10
private const val PERCEPTUAL_MAX_COLOR_DIFF = 72

private val commonImageExtensions = setOf(
    "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tif", "tiff", "avif",
)

fun isCommonImageFile(path: String): Boolean {
    val name = FileOps.basename(path)
    val dot = name.lastIndexOf('.')
    return dot > 0 && name.substring(dot + 1).lowercase() in commonImageExtensions
}

private fun extensionOf(path: String): String {
    val name = FileOps.basename(path)
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(dot + 1).lowercase() else ""
}

private data class PerceptualSignature(
    val hash: Long,
    val meanRed: Int,
    val meanGreen: Int,
    val meanBlue: Int,
)

private fun hammingDistance(a: Long, b: Long): Int = (a xor b).countOneBits()

private fun colorDistance(a: PerceptualSignature, b: PerceptualSignature): Int =
    abs(a.meanRed - b.meanRed) + abs(a.meanGreen - b.meanGreen) + abs(a.meanBlue - b.meanBlue)

/**
 * Decodes the image through ThorVG at 9x8 pixels and computes a 64-bit difference hash.
 * Formats ThorVG cannot decode simply return null and use exact-signature grouping.
 */
private suspend fun perceptualSignature(path: String, size: Long): PerceptualSignature? {
    if (size <= 0L || size > MAX_DECODED_IMAGE_BYTES) return null
    val format = when (extensionOf(path)) {
        "png" -> "png"
        "jpg", "jpeg" -> "jpg"
        "webp" -> "webp"
        else -> return null
    }
    val bytes = runCatching { PlatformFile(path).readBytes() }.getOrNull() ?: return null
    val pixels = runCatching { ThorVg.renderImage(bytes, 9, 8, format).pixels }.getOrNull() ?: return null
    if (pixels.size < 72) return null
    val gray = IntArray(72)
    var sumR = 0L
    var sumG = 0L
    var sumB = 0L
    for (index in 0 until 72) {
        val argb = pixels[index]
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        gray[index] = (r * 299 + g * 587 + b * 114) / 1000
        sumR += r
        sumG += g
        sumB += b
    }
    var hash = 0L
    for (row in 0 until 8) {
        for (column in 0 until 8) {
            val left = gray[row * 9 + column]
            val right = gray[row * 9 + column + 1]
            hash = (hash shl 1) or if (right > left) 1L else 0L
        }
    }
    return PerceptualSignature(
        hash = hash,
        meanRed = (sumR / 72).toInt(),
        meanGreen = (sumG / 72).toInt(),
        meanBlue = (sumB / 72).toInt(),
    )
}

/**
 * Reads only the first part of a file. The size is part of the grouping key, so
 * this small FNV-1a signature is useful for finding likely matching photos while
 * keeping a large scan bounded by the number of candidate files.
 */
private fun photoFingerprint(path: String): Long? {
    var hash = -3750763034362895579L
    val ok = runCatching {
        PlatformFile(path).source().use { source ->
            val buffer = Buffer()
            val read = source.readAtMostTo(buffer, PHOTO_FINGERPRINT_BYTES.toLong())
            if (read > 0L) {
                for (byte in buffer.readByteArray()) {
                    hash = hash xor (byte.toLong() and 0xffL)
                    hash *= 1099511628211L
                }
            }
        }
        true
    }.getOrDefault(false)
    return if (ok) hash else null
}

/**
 * Recursively scans [root] for common image files. JPEG/PNG/WebP images are
 * compared with a small perceptual dHash plus average-color check; other formats
 * fall back to deterministic size + content-signature grouping. Groups are capped
 * so an unusually large photo tree cannot make the result list or UI unbounded.
 */
suspend fun scanSimilarPhotos(
    root: String,
    onProgress: (ProgressInfo) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): SimilarPhotoScanReport = withContext(Dispatchers.IO) {
    if (!FileOps.isDirectory(root)) {
        onProgress(ProgressInfo(1f, "扫描完成", root, "目录不存在或不可读取"))
        return@withContext SimilarPhotoScanReport(emptyList(), 0, 0)
    }

    val reporter = ProgressReporter(onProgress)
    reporter.report(0f, "正在收集图片", root, "准备遍历目录", force = true)
    val paths = ArrayList<Pair<String, Long>>()
    var scannedFiles = 0
    FileOps.walkDescendants(root, isCancelled = isCancelled) { entry ->
        if (isCancelled()) return@walkDescendants false
        if (!entry.isDirectory) {
            scannedFiles++
            if (isCommonImageFile(entry.path)) paths += entry.path to entry.size
            if (scannedFiles == 1 || scannedFiles % 64 == 0) {
                reporter.report(null, "正在收集图片", entry.path, "已检查 $scannedFiles 个文件")
            }
        }
        true
    }
    paths.sortBy { it.first }

    val perceptualEntries = ArrayList<SimilarPhotoEntry>()
    val perceptualSignatures = HashMap<String, PerceptualSignature>()
    val fallbackBySignature = LinkedHashMap<Pair<Long, Long>, MutableList<SimilarPhotoEntry>>()
    var decodedCandidates = 0
    var candidates = 0
    for ((index, pathAndSize) in paths.withIndex()) {
        if (isCancelled()) break
        val (path, size) = pathAndSize
        val signature = if (decodedCandidates < MAX_PERCEPTUAL_CANDIDATES) {
            perceptualSignature(path, size)
        } else {
            null
        }
        if (signature != null) {
            decodedCandidates++
            val entry = SimilarPhotoEntry(path, size, signature.hash)
            perceptualEntries += entry
            perceptualSignatures[path] = signature
        } else {
            val contentFingerprint = photoFingerprint(path) ?: continue
            val entry = SimilarPhotoEntry(path, size, contentFingerprint)
            fallbackBySignature.getOrPut(size to contentFingerprint) { ArrayList() }.add(entry)
        }
        candidates++
        reporter.report(
            if (paths.isEmpty()) 1f else index.toFloat() / paths.size.toFloat(),
            "正在分析图片相似度",
            path,
            "已分析 ${index + 1} / ${paths.size} 张图片",
        )
    }

    val groups = ArrayList<SimilarPhotoGroup>()
    val clusters = ArrayList<MutableList<SimilarPhotoEntry>>()
    val representatives = ArrayList<PerceptualSignature>()
    for (entry in perceptualEntries.sortedBy { it.path }) {
        if (isCancelled()) break
        val signature = perceptualSignatures[entry.path] ?: continue
        var matched = -1
        for (clusterIndex in clusters.indices) {
            val representative = representatives[clusterIndex]
            if (hammingDistance(entry.fingerprint, representative.hash) <= PERCEPTUAL_MAX_HAMMING &&
                colorDistance(signature, representative) <= PERCEPTUAL_MAX_COLOR_DIFF
            ) {
                matched = clusterIndex
                break
            }
        }
        if (matched >= 0) {
            clusters[matched].add(entry)
        } else {
            clusters.add(arrayListOf(entry))
            representatives.add(signature)
        }
    }
    for (cluster in clusters) {
        if (cluster.size < 2) continue
        val entries = cluster.sortedBy { it.path }
        val firstSize = entries.first().size
        val exactMatch = entries.all { it.size == firstSize } &&
            entries.drop(1).all { FileOps.contentEquals(entries.first().path, it.path) }
        groups += SimilarPhotoGroup(
            size = entries.maxOfOrNull { it.size } ?: 0L,
            fingerprint = entries.first().fingerprint,
            entries = entries,
            exactMatch = exactMatch,
            perceptual = true,
        )
    }
    for ((_, bucket) in fallbackBySignature) {
        if (isCancelled()) break
        if (bucket.size < 2) continue
        val entries = bucket.sortedBy { it.path }
        val exactMatch = entries.drop(1).all { FileOps.contentEquals(entries.first().path, it.path) }
        groups += SimilarPhotoGroup(
            size = entries.first().size,
            fingerprint = entries.first().fingerprint,
            entries = entries,
            exactMatch = exactMatch,
            perceptual = false,
        )
    }

    val groupedEntries = groups.sumOf { it.entries.size }
    val limitedGroups = groups
        .sortedWith(compareByDescending<SimilarPhotoGroup> { it.wastedBytes }.thenBy { it.entries.first().path })
        .take(MAX_SIMILAR_PHOTO_GROUPS)
    val truncated = groups.size > limitedGroups.size || groupedEntries > MAX_SIMILAR_PHOTO_ENTRIES
    reporter.report(
        1f,
        if (isCancelled()) "扫描已停止" else "扫描完成",
        detail = "已检查 $scannedFiles 个文件，找到 ${limitedGroups.size} 个相似照片组",
        force = true,
    )
    SimilarPhotoScanReport(limitedGroups, scannedFiles, candidates, truncated)
}
