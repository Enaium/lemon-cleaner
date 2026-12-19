package cn.enaium.lemon.rules

import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.platform.LemonPlatform

/**
 * Declarative cleanup rules. Ported from Tencent Lemon Cleaner's macOS rule set
 * and extended with native Linux and Windows rule catalogs.
 */
data class PathFilter(
    val minSizeBytes: Long? = null,
    val includeNameRegexes: List<String> = emptyList(),
    val excludeNameRegexes: List<String> = emptyList(),
    val excludeNames: Set<String> = emptySet(),
    val excludeNamePrefixes: List<String> = emptyList(),
    val excludePathContains: List<String> = emptyList(),
    val excludePathPrefixes: List<String> = emptyList(),
) {
    fun accepts(path: String, name: String, isDirectory: Boolean, sizeProvider: () -> Long, home: String): Boolean {
        if (name in excludeNames) return false
        if (excludeNamePrefixes.any { name.startsWith(it) }) return false
        for (prefix in excludePathPrefixes) {
            val expanded = FileOps.canonicalize(FileOps.expandTilde(prefix, home))
            val canonical = FileOps.canonicalize(path)
            if (canonical == expanded || canonical.startsWith("$expanded/")) return false
        }
        if (excludePathContains.any { path.contains(it) }) return false
        if (excludeNameRegexes.any { regex(it).matches(name) }) return false
        if (includeNameRegexes.isNotEmpty() && includeNameRegexes.none { regex(it).matches(name) }) return false
        if (minSizeBytes != null) {
            if (sizeProvider() < minSizeBytes) return false
        }
        return true
    }

    companion object {
        private val regexCache = HashMap<String, Regex>()

        private fun regex(pattern: String): Regex = regexCache.getOrPut(pattern) {
            runCatching { Regex(pattern) }.getOrElse { Regex("(?!)") }
        }
    }
}

data class PathRule(
    val pattern: String,
    /** 0: path itself, 1: direct children, -1: recursive matching [filenameRegex], N: depth-limited. */
    val level: Int = 1,
    val filenameRegex: String? = null,
    val filter: PathFilter = PathFilter(),
)

data class RuleAction(
    val id: String = "",
    val title: String? = null,
    val recommend: Boolean = true,
    val cleanEmptyFolders: Boolean = false,
    val cleanHiddenFiles: Boolean = false,
    val paths: List<PathRule>,
)

data class RuleItem(
    val id: String,
    val title: String,
    val tips: String = "",
    val recommend: Boolean = true,
    val actions: List<RuleAction>,
)

data class RuleCategory(
    val id: String,
    val title: String,
    val tips: String = "",
    val items: List<RuleItem>,
)

object LemonRules {
    const val RULE_VERSION = "2026.12-kmp"

    fun forPlatform(platform: LemonPlatform): List<RuleCategory> = when (platform) {
        LemonPlatform.MacOS -> macRules()
        LemonPlatform.Linux -> linuxRules()
        LemonPlatform.Windows -> windowsRules()
    }

    private val macUserCacheFilter = PathFilter(
        excludeNames = setOf(
            "Metadata", "com.apple.dock", "com.apple.appstore", "com.apple.dock.iconcache",
            "com.apple.FontRegistry", "com.apple.Safari", "com.apple.Spotlight", "com.apple.IconServices",
            "com.apple.appstoreagent", "com.apple.Safari.SafeBrowsing", "com.apple.safaridavclient",
            "com.apple.preference.desktopscreeneffect.desktop", "codes.rambo.AirCore", "DiagnosticReports",
            "com.apple.dt.Xcode", "com.bohemiancoding.sketch3",
        ),
        excludeNamePrefixes = listOf(
            "com.apple.LaunchServices-", "com.apple.Safari", "com.apple.appstore", "com.tencent.xinWeChat",
        ),
        excludePathContains = listOf(
            "Desktop Pictures", "ColorSync", "Aerial", "1Password", "IntelliJIdea", "Logic Pro", "com.apple.logic",
        ),
        excludePathPrefixes = listOf(
            "~/Library/Caches/Google", "~/Library/Caches/Opera", "~/Library/Caches/QQBrowser2",
            "~/Library/Caches/Firefox", "~/Library/Caches/Microsoft", "~/Library/Caches/com.apple.Safari",
            "~/Library/Caches/com.apple.Safari.SafeBrowsing", "~/Library/Caches/com.apple.safaridavclient",
            "~/Library/Caches/Metadata", "~/Library/Caches/com.tencent.xinWeChat",
        ),
    )

    private val macSystemLogFilter = PathFilter(
        minSizeBytes = 10_000,
        excludeNames = setOf("DiagnosticReports"),
    )

    private val macLogNameFilter = PathFilter(
        minSizeBytes = 10_000,
        includeNameRegexes = listOf("^access\\.log.*", "^page\\.log.*", "^error\\.log.*"),
    )

    private val macVarLogFilter = PathFilter(
        minSizeBytes = 10_000,
        includeNameRegexes = listOf(".+\\.out", ".+\\.log\\..+", ".*log"),
    )

    private fun macRules(): List<RuleCategory> = listOf(
        RuleCategory(
            id = "1",
            title = "系统垃圾",
            tips = "清理系统产生的日志、缓存与残留文件。",
            items = listOf(
                RuleItem(
                    id = "1001",
                    title = "系统缓存",
                    tips = "系统应用在 /Library/Caches 下产生的缓存文件",
                    actions = listOf(
                        RuleAction(
                            id = "1001",
                            paths = listOf(
                                PathRule(
                                    pattern = "/Library/Caches",
                                    level = 1,
                                    filter = PathFilter(
                                        excludeNames = setOf(
                                            "com.apple.dock", "com.apple.appstore", "com.apple.dock.iconcache",
                                            "com.apple.FontRegistry", "com.apple.Safari", "com.apple.Spotlight",
                                            "com.apple.IconServices", "DashboardClient", "com.apple.appstoreagent",
                                        ),
                                        excludeNamePrefixes = listOf("com.apple.LaunchServices-"),
                                        excludePathContains = listOf("Desktop Pictures", "ColorSync", "Aerial"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1002",
                    title = "系统日志",
                    tips = "系统运行时产生的日志与诊断报告",
                    actions = listOf(
                        RuleAction(
                            id = "1020",
                            paths = listOf(
                                PathRule("/Library/Logs", level = 1, filter = macSystemLogFilter),
                                PathRule("/Library/Logs/DiagnosticReports", level = 0),
                                PathRule("/private/var/log/asl", level = 0),
                                PathRule("/private/var/log/DiagnosticMessages", level = 0),
                                PathRule("/private/var/log/cups", level = 1, filter = macLogNameFilter),
                                PathRule("/private/var/log", level = 1, filter = macVarLogFilter),
                                PathRule("/private/var/db/diagnostics", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1004",
                    title = "iOS照片缓存",
                    tips = "iOS 设备同步照片时产生的缓存",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(PathRule("~/Pictures/iPod Photo Cache", level = 0)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1005",
                    title = "iOS软件升级数据缓存",
                    tips = "iOS 设备升级时下载的固件安装包",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule("~/Library/iTunes", level = -1, filenameRegex = ".+\\.ipsw"),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1008",
                    title = "iOS设备备份",
                    tips = "清理前请确认备份文件都已不再需要",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            paths = listOf(PathRule("~/Library/Application Support/MobileSync/Backup", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1006",
                    title = "废纸篓",
                    tips = "清理前请确认废纸篓中的文件都可删除",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            cleanEmptyFolders = true,
                            cleanHiddenFiles = true,
                            paths = listOf(PathRule("~/.Trash", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1007",
                    title = "下载",
                    tips = "清理前请确认下载目录中的文件都可删除",
                    recommend = false,
                    actions = listOf(
                        RuleAction(paths = listOf(PathRule("~/Downloads", level = 1))),
                    ),
                ),
            ),
        ),
        RuleCategory(
            id = "2",
            title = "应用垃圾",
            tips = "清理应用程序产生的日志、缓存与开发残留。",
            items = listOf(
                RuleItem(
                    id = "2101",
                    title = "Xcode开发垃圾",
                    tips = "Xcode 缓存、DerivedData、设备支持与模拟器数据",
                    actions = listOf(
                        RuleAction(
                            id = "20011",
                            title = "Xcode app缓存",
                            paths = listOf(PathRule("~/Library/Caches/com.apple.dt.Xcode", level = 1)),
                        ),
                        RuleAction(
                            id = "20012",
                            title = "Xcode DerivedData",
                            paths = listOf(PathRule("~/Library/Developer/Xcode/DerivedData", level = 1)),
                        ),
                        RuleAction(
                            id = "20013",
                            title = "iOS Device Support",
                            recommend = false,
                            paths = listOf(PathRule("~/Library/Developer/Xcode/iOS DeviceSupport", level = 1)),
                        ),
                        RuleAction(
                            id = "200110",
                            title = "macOS Device Support",
                            recommend = false,
                            paths = listOf(PathRule("~/Library/Developer/Xcode/macOS DeviceSupport", level = 1)),
                        ),
                        RuleAction(
                            id = "20014",
                            title = "Archives",
                            recommend = false,
                            paths = listOf(
                                PathRule(
                                    "~/Library/Developer/Xcode/Archives",
                                    level = -1,
                                    filenameRegex = ".+\\.xcarchive",
                                ),
                            ),
                        ),
                        RuleAction(
                            id = "20016",
                            title = "Device Logs",
                            recommend = false,
                            paths = listOf(
                                PathRule("~/Library/Developer/Xcode/iOS Device Logs", level = 0),
                                PathRule("~/Library/Developer/Xcode/DeviceLogs", level = 0),
                            ),
                        ),
                        RuleAction(
                            id = "20017",
                            title = "DocumentationCache",
                            recommend = false,
                            paths = listOf(PathRule("~/Library/Developer/Xcode/DocumentationCache", level = 0)),
                        ),
                        RuleAction(
                            id = "20018",
                            title = "Simulator",
                            recommend = false,
                            paths = listOf(PathRule("~/Library/Developer/CoreSimulator", level = 0)),
                        ),
                        RuleAction(
                            id = "20019",
                            title = "Simulator Runtimes",
                            recommend = false,
                            paths = listOf(
                                PathRule(
                                    "/Library/Developer/CoreSimulator/Volumes/(.+)/Library/Developer/CoreSimulator/Profiles/Runtimes",
                                    level = 1,
                                ),
                                PathRule("/Library/Developer/CoreSimulator/Profiles/Runtimes", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2102",
                    title = "Sketch开发垃圾",
                    tips = "Sketch 缓存与崩溃日志文件",
                    actions = listOf(
                        RuleAction(
                            id = "21021",
                            title = "Sketch缓存",
                            paths = listOf(PathRule("~/Library/Caches/com.bohemiancoding.sketch3", level = 1)),
                        ),
                        RuleAction(
                            id = "21022",
                            title = "Sketch日志",
                            paths = listOf(
                                PathRule("~/Library/Application Support/com.bohemiancoding.sketch3/crash.log", level = 0),
                                PathRule("~/Library/Logs/com.bohemiancoding.sketch3", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2900",
                    title = "用户应用缓存",
                    tips = "应用程序在 ~/Library/Caches 下产生的缓存（已排除受保护应用）",
                    actions = listOf(
                        RuleAction(
                            id = "2901",
                            paths = listOf(
                                PathRule("~/Library/Caches", level = 1, filter = macUserCacheFilter),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2901",
                    title = "用户应用日志",
                    tips = "应用程序在 ~/Library/Logs 下产生的日志文件",
                    actions = listOf(
                        RuleAction(
                            id = "2902",
                            paths = listOf(
                                PathRule(
                                    "~/Library/Logs",
                                    level = 1,
                                    filter = PathFilter(excludeNames = setOf("DiagnosticReports")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
        RuleCategory(
            id = "3",
            title = "上网垃圾",
            tips = "清理 Chrome、Safari、Firefox、Edge 等浏览器产生的缓存文件。",
            items = listOf(
                RuleItem(
                    id = "301",
                    title = "Mail缓存",
                    tips = "收发邮件时下载的附件缓存",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule("~/Library/Containers/com.apple.mail/Data/Library/Mail Downloads", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "306",
                    title = "Safari",
                    tips = "Safari 加载页面时缓存的一些网页或资源",
                    actions = listOf(
                        RuleAction(
                            id = "3061",
                            paths = listOf(
                                PathRule("~/Library/Caches/com.apple.Safari", level = 1),
                                PathRule("~/Library/Caches/Metadata/Safari", level = 1),
                                PathRule("~/Library/Containers/com.apple.Safari.CacheDeleteExtension", level = 1),
                                PathRule("~/Library/Caches/com.apple.Safari.SafeBrowsing", level = 1),
                                PathRule("~/Library/Caches/com.apple.safaridavclient", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "307",
                    title = "Chrome",
                    tips = "Chrome 加载页面时缓存的一些网页或资源",
                    actions = listOf(
                        RuleAction(
                            id = "3071",
                            paths = listOf(PathRule("~/Library/Caches/Google/Chrome/Default/Cache", level = 0)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "308",
                    title = "QQ浏览器",
                    tips = "QQ 浏览器加载页面时缓存的网页或资源",
                    actions = listOf(
                        RuleAction(
                            id = "841",
                            title = "浏览器缓存",
                            paths = listOf(PathRule("~/Library/Caches/QQBrowser2/Default/Cache", level = 0)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "309",
                    title = "Opera",
                    tips = "Opera 浏览器缓存与应用程序缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3091",
                            title = "浏览器缓存",
                            paths = listOf(PathRule("~/Library/Caches/Opera", level = 0)),
                        ),
                        RuleAction(
                            id = "3092",
                            title = "浏览器缓存",
                            paths = listOf(
                                PathRule("~/Library/Application Support/com.operasoftware.Opera/GPUCache", level = 0),
                                PathRule("~/Library/Caches/com.operasoftware.Opera", level = 0),
                            ),
                        ),
                        RuleAction(
                            id = "3093",
                            title = "应用程序缓存",
                            paths = listOf(
                                PathRule("~/Library/Application Support/Opera/application_cache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "310",
                    title = "FireFox",
                    tips = "Firefox 加载页面时缓存的网页或资源",
                    actions = listOf(
                        RuleAction(
                            id = "3101",
                            title = "浏览器缓存",
                            paths = listOf(PathRule("~/Library/Caches/Firefox", level = 0)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "311",
                    title = "Microsoft Edge",
                    tips = "Edge 加载页面时缓存的一些网页或资源",
                    actions = listOf(
                        RuleAction(
                            id = "3111",
                            paths = listOf(
                                PathRule("~/Library/Caches/Microsoft Edge/Default/Cache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "312",
                    title = "下载日志",
                    tips = "不可信来源下载应用程序留下的隔离日志",
                    actions = listOf(
                        RuleAction(
                            id = "3121",
                            paths = listOf(
                                PathRule("~/Library/Preferences/com.apple.LaunchServices.QuarantineEventsV2", level = 0),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private val linuxUserCacheFilter = PathFilter(
        excludePathPrefixes = listOf(
            "~/.cache/google-chrome",
            "~/.cache/chromium",
            "~/.cache/mozilla",
            "~/.cache/microsoft-edge",
            "~/.cache/BraveSoftware",
            "~/.cache/opera",
            "~/.cache/vivaldi",
        ),
        excludeNames = setOf(
            "JetBrains", "thumbnails", "fontconfig", "mesa_shader_cache", "pip",
            "yarn", "go-build", "ccache", "flatpak",
        ),
    )

    private fun linuxRules(): List<RuleCategory> = listOf(
        RuleCategory(
            id = "1",
            title = "系统垃圾",
            tips = "清理用户缓存、临时文件与回收站。",
            items = listOf(
                RuleItem(
                    id = "1001",
                    title = "用户缓存",
                    tips = "~/.cache 下可由应用重新生成的缓存文件（已排除浏览器缓存）",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(PathRule("~/.cache", level = 1, filter = linuxUserCacheFilter)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1002",
                    title = "临时文件",
                    tips = "系统临时目录中的文件，可能包含正在运行程序使用的文件",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            cleanEmptyFolders = true,
                            paths = listOf(PathRule("SystemTempDir", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1003",
                    title = "缩略图缓存",
                    tips = "文件管理器生成的缩略图缓存，删除后会自动重新生成",
                    actions = listOf(
                        RuleAction(
                            cleanEmptyFolders = true,
                            paths = listOf(PathRule("~/.cache/thumbnails", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1004",
                    title = "会话错误日志",
                    tips = "X11 会话留下的错误日志文件",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule("~/.xsession-errors", level = 0),
                                PathRule("~/.xsession-errors.old", level = 0),
                            ),
                        ),
                    ),
                ),
            ),
        ),
        RuleCategory(
            id = "2",
            title = "应用垃圾",
            tips = "清理包管理器缓存、回收站与开发工具残留。",
            items = listOf(
                RuleItem(
                    id = "2101",
                    title = "包管理器缓存",
                    tips = "npm 与 Yarn 下载的包缓存，可重新下载",
                    actions = listOf(
                        RuleAction(
                            id = "21011",
                            title = "npm 缓存",
                            paths = listOf(PathRule("~/.npm/_cacache", level = 1)),
                        ),
                        RuleAction(
                            id = "21012",
                            title = "Yarn 缓存",
                            recommend = false,
                            paths = listOf(PathRule("~/.cache/yarn", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2102",
                    title = "Gradle 缓存",
                    tips = "Gradle 依赖缓存，清理后首次构建需要重新下载",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            paths = listOf(PathRule("~/.gradle/caches", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2103",
                    title = "回收站",
                    tips = "清理前请确认回收站中的文件都可删除",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            cleanEmptyFolders = true,
                            cleanHiddenFiles = true,
                            paths = listOf(
                                PathRule("~/.local/share/Trash/files", level = 1),
                                PathRule("~/.local/share/Trash/info", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2104",
                    title = "开发工具缓存",
                    tips = "JetBrains 与 Pip 缓存目录",
                    actions = listOf(
                        RuleAction(
                            id = "21041",
                            title = "JetBrains 缓存",
                            paths = listOf(PathRule("~/.cache/JetBrains", level = 1)),
                        ),
                        RuleAction(
                            id = "21042",
                            title = "Pip 缓存",
                            paths = listOf(PathRule("~/.cache/pip", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2105",
                    title = "构建工具缓存",
                    tips = "Cargo 与 Go 的下载、构建缓存，清理后首次构建需要重新下载",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            id = "21051",
                            title = "Cargo 缓存",
                            paths = listOf(
                                PathRule("~/.cargo/registry/cache", level = 1),
                                PathRule("~/.cargo/git/checkouts", level = 1),
                            ),
                        ),
                        RuleAction(
                            id = "21052",
                            title = "Go 构建缓存",
                            paths = listOf(PathRule("~/.cache/go-build", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2106",
                    title = "Flatpak 应用缓存",
                    tips = "Flatpak 沙箱应用存放在 ~/.var/app 下的可重建缓存",
                    actions = listOf(
                        RuleAction(
                            cleanEmptyFolders = true,
                            paths = listOf(
                                PathRule("~/.var/app/(.+)/cache", level = 1),
                                PathRule("~/.cache/flatpak", level = 1),
                            ),
                        ),
                    ),
                ),
            ),
        ),
        RuleCategory(
            id = "3",
            title = "上网垃圾",
            tips = "清理 Chrome、Chromium、Firefox、Edge、Brave、Vivaldi 与 Opera 的网页缓存。",
            items = listOf(
                RuleItem(
                    id = "301",
                    title = "Google Chrome",
                    tips = "Chrome 网页缓存、代码缓存与 GPU 缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3011",
                            paths = listOf(
                                PathRule("~/.cache/google-chrome/(.+)/Cache", level = 0),
                                PathRule("~/.cache/google-chrome/(.+)/Code Cache", level = 0),
                                PathRule("~/.cache/google-chrome/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "302",
                    title = "Chromium",
                    tips = "Chromium 网页缓存与代码缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3021",
                            paths = listOf(
                                PathRule("~/.cache/chromium/(.+)/Cache", level = 0),
                                PathRule("~/.cache/chromium/(.+)/Code Cache", level = 0),
                                PathRule("~/.cache/chromium/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "303",
                    title = "Firefox",
                    tips = "Firefox 网页缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3031",
                            paths = listOf(PathRule("~/.cache/mozilla/firefox/(.+)/cache2", level = 0)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "304",
                    title = "Microsoft Edge",
                    tips = "Edge 网页缓存与代码缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3041",
                            paths = listOf(
                                PathRule("~/.cache/microsoft-edge/(.+)/Cache", level = 0),
                                PathRule("~/.cache/microsoft-edge/(.+)/Code Cache", level = 0),
                                PathRule("~/.cache/microsoft-edge/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "305",
                    title = "Brave",
                    tips = "Brave 浏览器网页缓存、代码缓存与 GPU 缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3051",
                            paths = listOf(
                                PathRule("~/.cache/BraveSoftware/Brave-Browser/(.+)/Cache", level = 0),
                                PathRule("~/.cache/BraveSoftware/Brave-Browser/(.+)/Code Cache", level = 0),
                                PathRule("~/.cache/BraveSoftware/Brave-Browser/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "306",
                    title = "Vivaldi",
                    tips = "Vivaldi 浏览器网页缓存与代码缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3061",
                            paths = listOf(
                                PathRule("~/.cache/vivaldi/(.+)/Cache", level = 0),
                                PathRule("~/.cache/vivaldi/(.+)/Code Cache", level = 0),
                                PathRule("~/.cache/vivaldi/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "307",
                    title = "Opera",
                    tips = "Opera 浏览器网页缓存与代码缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3071",
                            paths = listOf(
                                PathRule("~/.cache/opera/(.+)/Cache", level = 0),
                                PathRule("~/.cache/opera/(.+)/Code Cache", level = 0),
                                PathRule("~/.cache/opera/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun windowsRules(): List<RuleCategory> = listOf(
        RuleCategory(
            id = "1",
            title = "系统垃圾",
            tips = "清理临时文件、缩略图缓存与 Windows 系统日志。",
            items = listOf(
                RuleItem(
                    id = "1001",
                    title = "临时文件",
                    tips = "%TEMP% 中的临时文件，可能包含正在运行程序使用的文件",
                    actions = listOf(
                        RuleAction(
                            cleanEmptyFolders = true,
                            paths = listOf(PathRule("SystemTempDir", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1002",
                    title = "缩略图缓存",
                    tips = "Windows 资源管理器生成的缩略图缓存数据库",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule(
                                    "~/AppData/Local/Microsoft/Windows/Explorer/(thumbcache_.+\\.db)",
                                    level = 0,
                                ),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1003",
                    title = "Windows 系统日志",
                    tips = "CBS、DISM 与 Windows 更新日志，清理可能需要管理员权限",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            recommend = false,
                            paths = listOf(
                                PathRule("C:/Windows/Logs/CBS", level = 1),
                                PathRule("C:/Windows/Logs/DISM", level = 1),
                                PathRule("C:/Windows/Logs/WindowsUpdate", level = 1),
                                PathRule("C:/Windows/Logs/waasmedic", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "1004",
                    title = "预读取文件",
                    tips = "Windows Prefetch 预读取缓存，清理可能需要管理员权限，可能使常用程序首次启动变慢",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            recommend = false,
                            paths = listOf(PathRule("C:/Windows/Prefetch", level = 1)),
                        ),
                    ),
                ),
            ),
        ),
        RuleCategory(
            id = "2",
            title = "应用垃圾",
            tips = "清理崩溃转储、更新缓存、错误报告与显卡着色器缓存。",
            items = listOf(
                RuleItem(
                    id = "2101",
                    title = "崩溃转储",
                    tips = "应用程序崩溃后遗留的内存转储文件",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(PathRule("~/AppData/Local/CrashDumps", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2102",
                    title = "Windows 更新缓存",
                    tips = "Windows Update 下载的更新包，清理可能需要管理员权限",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            paths = listOf(PathRule("C:/Windows/SoftwareDistribution/Download", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2103",
                    title = "开发工具缓存",
                    tips = "npm 与 Gradle 下载的依赖缓存",
                    actions = listOf(
                        RuleAction(
                            id = "21031",
                            title = "npm 缓存",
                            paths = listOf(
                                PathRule("~/AppData/Local/npm-cache", level = 1),
                                PathRule("~/.npm/_cacache", level = 1),
                            ),
                        ),
                        RuleAction(
                            id = "21032",
                            title = "Gradle 缓存",
                            recommend = false,
                            paths = listOf(PathRule("~/.gradle/caches", level = 1)),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2104",
                    title = "传递优化缓存",
                    tips = "Windows 更新传递优化缓存，清理可能需要管理员权限",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            recommend = false,
                            paths = listOf(
                                PathRule("C:/Windows/SoftwareDistribution/DeliveryOptimization", level = 1),
                                PathRule(
                                    "C:/Windows/ServiceProfiles/NetworkService/AppData/Local/Microsoft/Windows/DeliveryOptimization/Cache",
                                    level = 1,
                                ),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2105",
                    title = "Windows 错误报告",
                    tips = "Windows 错误报告的存档与排队报告",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule("~/AppData/Local/Microsoft/Windows/WER/ReportArchive", level = 1),
                                PathRule("~/AppData/Local/Microsoft/Windows/WER/ReportQueue", level = 1),
                                PathRule("~/AppData/Local/Microsoft/Windows/WER/Temp", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2106",
                    title = "系统错误报告",
                    tips = "系统级 Windows 错误报告存档与队列，清理可能需要管理员权限",
                    recommend = false,
                    actions = listOf(
                        RuleAction(
                            recommend = false,
                            paths = listOf(
                                PathRule("C:/ProgramData/Microsoft/Windows/WER/ReportArchive", level = 1),
                                PathRule("C:/ProgramData/Microsoft/Windows/WER/ReportQueue", level = 1),
                                PathRule("C:/ProgramData/Microsoft/Windows/WER/Temp", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2107",
                    title = "显卡着色器缓存",
                    tips = "DirectX、NVIDIA 与 AMD 生成的着色器缓存",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule("~/AppData/Local/D3DSCache", level = 1),
                                PathRule("~/AppData/Local/Microsoft/DirectXShaderCache", level = 1),
                                PathRule("~/AppData/Local/NVIDIA/DXCache", level = 1),
                                PathRule("~/AppData/Local/NVIDIA/GLCache", level = 1),
                                PathRule("~/AppData/Local/NVIDIA Corporation/NV_Cache", level = 1),
                                PathRule("~/AppData/Local/AMD/DxCache", level = 1),
                                PathRule("~/AppData/Local/AMD/GLCache", level = 1),
                                PathRule("~/AppData/Local/AMD/VkCache", level = 1),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "2108",
                    title = "Windows 商店应用缓存",
                    tips = "Windows 商店应用包目录中的 LocalCache 缓存",
                    actions = listOf(
                        RuleAction(
                            paths = listOf(
                                PathRule(
                                    "~/AppData/Local/Packages/([A-Za-z0-9_][A-Za-z0-9._-]*)/LocalCache",
                                    level = 0,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
        RuleCategory(
            id = "3",
            title = "上网垃圾",
            tips = "清理浏览器与 Windows Internet 的网页缓存。",
            items = listOf(
                RuleItem(
                    id = "301",
                    title = "Google Chrome",
                    tips = "Chrome 网页缓存、代码缓存与 GPU 缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3011",
                            paths = listOf(
                                PathRule("~/AppData/Local/Google/Chrome/User Data/(.+)/Cache", level = 0),
                                PathRule("~/AppData/Local/Google/Chrome/User Data/(.+)/Code Cache", level = 0),
                                PathRule("~/AppData/Local/Google/Chrome/User Data/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "302",
                    title = "Microsoft Edge",
                    tips = "Edge 网页缓存、代码缓存与 GPU 缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3021",
                            paths = listOf(
                                PathRule("~/AppData/Local/Microsoft/Edge/User Data/(.+)/Cache", level = 0),
                                PathRule("~/AppData/Local/Microsoft/Edge/User Data/(.+)/Code Cache", level = 0),
                                PathRule("~/AppData/Local/Microsoft/Edge/User Data/(.+)/GPUCache", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "303",
                    title = "Firefox",
                    tips = "Firefox 网页缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3031",
                            paths = listOf(
                                PathRule("~/AppData/Local/Mozilla/Firefox/Profiles/(.+)/cache2", level = 0),
                            ),
                        ),
                    ),
                ),
                RuleItem(
                    id = "304",
                    title = "Windows Internet 缓存",
                    tips = "Windows Internet 临时文件与 Internet Explorer 网页缓存",
                    actions = listOf(
                        RuleAction(
                            id = "3041",
                            paths = listOf(
                                PathRule("~/AppData/Local/Microsoft/Windows/INetCache", level = 1),
                                PathRule("~/AppData/Local/Microsoft/Internet Explorer/INetCache", level = 1),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )
}
