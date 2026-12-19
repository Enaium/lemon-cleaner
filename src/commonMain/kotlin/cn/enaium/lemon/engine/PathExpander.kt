package cn.enaium.lemon.engine

import io.github.vinceglb.filekit.path

/**
 * Expands a rule path pattern:
 * - `~` expands to the user home directory
 * - `SystemTempDir` resolves to the platform temp directory
 * - `(regex)` segments match directory entries and splice them into the path
 */
fun expandPathPattern(pattern: String, home: String, tempDir: String): List<String> {
    val value = when (pattern) {
        "SystemTempDir" -> tempDir
        else -> FileOps.expandTilde(pattern, home)
    }
    return expandRegexPaths(FileOps.normalizePath(value)).distinct()
}

private fun expandRegexPaths(path: String): List<String> {
    val open = path.indexOf('(')
    val close = if (open >= 0) path.indexOf(')', open + 1) else -1
    if (open < 0 || close < 0) return listOf(path)
    val prefix = path.substring(0, open)
    val regexText = path.substring(open + 1, close)
    val suffix = path.substring(close + 1)
    val dir = FileOps.normalizePath(prefix)
    val regex = runCatching { Regex(regexText) }.getOrNull() ?: return emptyList()
    val results = ArrayList<String>()
    val children = FileOps.listEntries(dir).sortedBy { it.name }
    for (entry in children) {
        val name = entry.name
        if (!entry.isSymbolicLink) {
            if (!regex.matches(name) && name != regexText) continue
            val candidate = FileOps.normalizePath(prefix + name + suffix)
            if (FileOps.stat(candidate) != null) {
                results.addAll(expandRegexPaths(candidate))
            }
        }
    }
    return results
}
