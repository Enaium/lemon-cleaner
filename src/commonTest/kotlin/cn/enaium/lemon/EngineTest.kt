package cn.enaium.lemon

import cn.enaium.lemon.engine.CleanSafety
import cn.enaium.lemon.engine.CleanTarget
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.engine.JunkEngine
import cn.enaium.lemon.engine.analyzeDirectory
import cn.enaium.lemon.engine.deleteTargetsChecked
import cn.enaium.lemon.engine.findDuplicates
import cn.enaium.lemon.engine.scanSimilarPhotos
import cn.enaium.lemon.engine.Disposition
import cn.enaium.lemon.platform.currentPlatform
import cn.enaium.lemon.engine.isSafePrivacyDelete
import cn.enaium.lemon.engine.isSafeUninstallTarget
import cn.enaium.lemon.engine.scanBigFiles
import cn.enaium.lemon.engine.scanInstalledApps
import cn.enaium.lemon.engine.scanPrivacy
import cn.enaium.lemon.engine.uninstallApps
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.platform.cpuCount
import cn.enaium.lemon.platform.currentArch
import cn.enaium.lemon.platform.diskUsage
import cn.enaium.lemon.platform.homeDirectory
import cn.enaium.lemon.platform.userName
import cn.enaium.lemon.rules.LemonRules as RulesObject
import cn.enaium.lemon.util.formatBytes
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.createDirectories
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.parent
import io.github.vinceglb.filekit.write
import io.github.vinceglb.filekit.writeString
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EngineTest {
    private fun tempRoot(): String {
        val suffix = Random.nextInt(100000, 999999)
        return "/tmp/lemon-cleaner-test-$suffix"
    }

    private suspend fun writeFile(path: String, bytes: ByteArray = ByteArray(0)) {
        val file = PlatformFile(path)
        val parent = file.parent()
        if (parent != null) parent.createDirectories()
        file.write(bytes)
    }

    private suspend fun writeText(path: String, text: String) {
        val file = PlatformFile(path)
        val parent = file.parent()
        if (parent != null) parent.createDirectories()
        file.writeString(text)
    }

    private suspend fun cleanup(path: String) {
        val file = PlatformFile(path)
        if (file.exists()) file.delete(mustExist = false, recursively = true)
    }

    @Test
    fun formatsBytes() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1 KB", formatBytes(1024))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("1 MB", formatBytes(1024L * 1024L))
    }

    @Test
    fun buildsPlatformRuleCatalogs() {
        for (platform in LemonPlatform.entries) {
            val categories = RulesObject.forPlatform(platform)
            assertTrue(categories.isNotEmpty(), "$platform needs categories")
            assertTrue(categories.any { it.id == "1" }, "$platform needs system junk category")
            assertTrue(categories.flatMap { it.items }.isNotEmpty(), "$platform needs cleanup items")
            assertTrue(categories.flatMap { it.items }.flatMap { it.actions }.all { it.paths.isNotEmpty() })
        }
        val mac = RulesObject.forPlatform(LemonPlatform.MacOS)
        assertTrue(mac.flatMap { it.items }.any { it.id == "2101" }, "Xcode rules must be ported")
        assertTrue(mac.flatMap { it.items }.any { it.id == "307" }, "Chrome rules must be ported")
        assertTrue(mac.flatMap { it.items }.any { it.id == "1006" && !it.recommend }, "Trash must be opt-in")
        val macSafety = CleanSafety(LemonPlatform.MacOS, "/Users/tester", "/tmp", mac)
        assertFalse(macSafety.isSafe("/"))
        assertFalse(macSafety.isSafe("/Users/tester"))
        assertFalse(macSafety.isSafe("/Library/Caches"))
        assertTrue(macSafety.isSafe("/Library/Caches/com.example.cache/item"))
        assertTrue(macSafety.isSafe("/private/var/log/asl/2026.log"))
        assertFalse(macSafety.isSafe("/Users/tester/Library/Keychains/login.keychain"))
        assertFalse(macSafety.isSafe("/Users/tester/Library/Mail/Inbox.mbox"))
        assertTrue(macSafety.isSafe("/Users/tester/Library/Caches/com.example.app/cache.db"))
    }

    @Test
    fun scansAndCleansLinuxRulesWithFileKit() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        val temp = "$root/tmp"
        try {
            writeFile("$home/.cache/com.example.App/cache.bin", ByteArray(4096) { 7 })
            writeFile("$home/.cache/google-chrome/Default/Cache/data.bin", ByteArray(8192) { 3 })
            writeFile("$home/.cache/google-chrome/Default/History", ByteArray(2048) { 1 })
            writeFile("$home/.npm/_cacache/content/file.bin", ByteArray(1024) { 2 })
            writeFile("$home/.local/share/Trash/files/deleted.bin", ByteArray(2048) { 5 })
            writeFile("$home/.config/google-chrome/Default/Preferences", ByteArray(64))
            writeFile("$home/.cache/thumbnails/normal/thumb.png", ByteArray(256) { 6 })
            writeFile("$home/.cache/BraveSoftware/Brave-Browser/Default/Cache/data.bin", ByteArray(1024) { 7 })
            writeFile("$home/.cache/yarn/v6/item.bin", ByteArray(512) { 8 })
            writeFile("$home/.cache/go-build/aa/obj.o", ByteArray(384) { 9 })
            writeFile("$temp/scratch.tmp", ByteArray(512))

            val engine = JunkEngine(
                platform = LemonPlatform.Linux,
                home = home,
                tempDir = temp,
                categories = RulesObject.forPlatform(LemonPlatform.Linux),
            )
            val progress = ArrayList<Float>()
            val report = engine.scan(onProgress = { info -> progress.add(info.progress ?: 0f) })
            assertTrue(progress.isNotEmpty())
            assertTrue(report.totalSize > 0L)
            val itemIds = report.allItems.map { it.itemId }.toSet()
            assertTrue("1001" in itemIds, "user cache item must be found")
            val userCache = report.allItems.first { it.itemId == "1001" }
            val cachePaths = userCache.actions.flatMap { it.targets }.map { FileOps.canonicalize(it.path) }
            assertTrue(cachePaths.any { it.endsWith("/.cache/com.example.App") })
            assertFalse(cachePaths.any { it.contains("google-chrome") }, "browser cache belongs to its own rule")
            assertFalse(cachePaths.any { it.contains("BraveSoftware") }, "Brave cache belongs to its own rule")
            assertFalse(cachePaths.any { it.contains("thumbnails") }, "thumbnail cache has its own rule")
            assertFalse(cachePaths.any { it.contains("/yarn/") || it.contains("/go-build/") }, "dedicated tool caches must be excluded")
            assertTrue("301" in itemIds, "chrome cache must be found")
            val chromeTargets = report.allItems.first { it.itemId == "301" }.actions.flatMap { it.targets }
            assertTrue(chromeTargets.any { it.path.endsWith("/Cache") })
            assertTrue("305" in itemIds, "Brave cache must be found")
            assertTrue(report.allItems.first { it.itemId == "305" }.actions.flatMap { it.targets }.any { it.path.contains("BraveSoftware") })
            assertTrue("1003" in itemIds, "thumbnail cache must be found")
            val npmItem = report.allItems.first { it.itemId == "2101" }
            assertTrue(npmItem.actions.flatMap { it.targets }.any { it.path.contains("/yarn/") }, "Yarn cache must be found")
            assertTrue("2105" in itemIds, "build tool cache must be found")
            assertTrue(report.allItems.first { it.itemId == "2105" }.actions.flatMap { it.targets }.any { it.path.contains("go-build") })
            assertTrue(report.allItems.any { it.itemId == "1002" }, "temp item must be found")

            // Clean only the user cache item.
            val targets = userCache.actions.flatMap { it.targets }
            val cleanReport = engine.cleanTargets(targets)
            assertEquals(targets.size, cleanReport.removedCount)
            assertTrue(cleanReport.failures.isEmpty())
            assertTrue(cleanReport.freedBytes > 0L)
            assertFalse(FileOps.exists("$home/.cache/com.example.App/cache.bin"))

            // Rescan: user cache item is gone, browser cache remains untouched.
            val after = engine.scan()
            assertFalse(after.allItems.any { it.itemId == "1001" })
            assertTrue(after.allItems.any { it.itemId == "301" })

            // Safety refuses deleting protected directories even if passed directly.
            val blocked = engine.cleanTargets(listOf(CleanTarget(home, 1, true), CleanTarget("/etc", 1, true)))
            assertEquals(0, blocked.removedCount)
            assertTrue(blocked.failures.isNotEmpty())
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun scansMacRulesFromPortedCatalog() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        val temp = "$root/tmp"
        try {
            writeFile("$home/Library/Caches/com.example.App/cache.dat", ByteArray(3000) { 1 })
            writeFile("$home/Library/Caches/com.apple.Safari/protected.dat", ByteArray(1500) { 2 })
            writeFile("$home/Library/Logs/ExampleApp/app.log", ByteArray(500) { 3 })
            writeFile("$home/.Trash/old.bin", ByteArray(700) { 4 })
            writeFile("$home/.Trash/.hidden.bin", ByteArray(200) { 5 })
            writeFile("$home/Library/Caches/com.apple.dt.Xcode/XcodeCache.bin", ByteArray(400) { 6 })
            writeFile("$home/Library/Developer/Xcode/DerivedData/App-abc/Build/app.o", ByteArray(1200) { 7 })
            writeFile("$home/Library/Caches/Google/Chrome/Default/Cache/cache.bin", ByteArray(900) { 8 })

            val engine = JunkEngine(LemonPlatform.MacOS, home, temp, RulesObject.forPlatform(LemonPlatform.MacOS))
            val report = engine.scan()
            val userCache = report.allItems.firstOrNull { it.itemId == "2900" }
            assertNotNull(userCache, "general user cache item should be present")
            val userCachePaths = userCache.actions.flatMap { it.targets }.map { FileOps.canonicalize(it.path) }
            assertTrue(userCachePaths.any { it.endsWith("com.example.App") })
            assertTrue(userCachePaths.none { it.contains("com.apple.Safari") }, "Safari cache must stay protected")
            assertTrue(userCachePaths.none { it.contains("Google/Chrome") }, "Chrome cache handled by browser rule")
            assertTrue(report.allItems.any { it.itemId == "307" }, "Chrome rule present")
            assertTrue(report.allItems.any { it.itemId == "2901" }, "user logs rule present")
            val trash = report.allItems.first { it.itemId == "1006" }
            val trashNames = trash.actions.flatMap { it.targets }.map { FileOps.basename(it.path) }.toSet()
            assertTrue("old.bin" in trashNames)
            assertTrue(".hidden.bin" in trashNames, "hidden files in Trash must be scanned")
            val xcode = report.allItems.first { it.itemId == "2101" }
            val xcodeTitles = xcode.actions.map { it.title }.toSet()
            assertTrue("Xcode app缓存" in xcodeTitles)
            assertTrue("Xcode DerivedData" in xcodeTitles)

            // Default selection semantics: Trash is not recommended, user cache is.
            assertFalse(trash.recommend)
            assertTrue(userCache.recommend)
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun scansBigFilesDuplicatesAndAnalyzesDisk() = runBlocking {
        val root = tempRoot()
        try {
            val bigA = "$root/data/big-a.bin"
            val bigB = "$root/data/nested/big-b.bin"
            val small = "$root/data/small.txt"
            val dupA = "$root/dups/copy1.bin"
            val dupB = "$root/dups/sub/copy2.bin"
            val unique = "$root/dups/unique.bin"
            writeFile(bigA, ByteArray(4096) { 9 })
            writeFile(bigB, ByteArray(8192) { 8 })
            writeFile(small, ByteArray(100) { 1 })
            val duplicated = ByteArray(2048) { 42 }
            writeFile(dupA, duplicated)
            writeFile(dupB, duplicated)
            writeFile(unique, ByteArray(2048) { 99 })
            // Files larger than the 64KB fingerprint chunk: identical files match,
            // files sharing only the first chunk must not be grouped.
            val largeBase = ByteArray(160_000) { index -> (index % 251).toByte() }
            val largeMidDiff = largeBase.copyOf().also { it[100_000] = (it[100_000] + 1).toByte() }
            val largeTailDiff = largeBase.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }
            writeFile("$root/dups/large-a.bin", largeBase)
            writeFile("$root/dups/large-b.bin", largeBase)
            writeFile("$root/dups/large-diff-a.bin", largeMidDiff)
            writeFile("$root/dups/large-diff-b.bin", largeTailDiff)

            val big = scanBigFiles("$root/data", minSizeBytes = 4096)
            assertEquals(listOf(bigB, bigA), big.map { it.path })
            assertEquals(8192L, big.first().size)

            val dupGroups = findDuplicates("$root/dups", minSizeBytes = 1024)
            assertEquals(2, dupGroups.size)
            val largeGroup = dupGroups.first()
            assertEquals(160_000L, largeGroup.size)
            assertEquals(setOf("$root/dups/large-a.bin", "$root/dups/large-b.bin"), largeGroup.files.toSet())
            val group = dupGroups.last()
            assertEquals(2048L, group.size)
            assertEquals(setOf(dupA, dupB), group.files.toSet())

            val disk = analyzeDirectory("$root")
            assertEquals(setOf("data", "dups"), disk.map { it.name }.toSet())
            assertEquals("dups", disk.first().name)
            assertEquals(2048L * 3 + 160_000L * 4, disk.first().size)
            val dataEntry = disk.first { it.name == "data" }
            assertEquals(4096L + 8192L + 100L, dataEntry.size)

            // Delete the second copy and verify the duplicate group shrinks.
            val safety = CleanSafety(LemonPlatform.Linux, root, root, RulesObject.forPlatform(LemonPlatform.Linux))
            val deleteReport = deleteTargetsChecked(
                targets = listOf(CleanTarget(dupB, 2048, false)),
                guard = { safety.isSafeUserFileDelete(it, allowPrefix = root) },
                home = root,
            )
            assertEquals(1, deleteReport.removedCount)
            assertEquals(2048L, deleteReport.freedBytes)
            assertFalse(FileOps.exists(dupB))
            assertTrue(FileOps.exists(dupA))
            assertTrue(FileOps.exists(bigA))
            // Safety must refuse critical paths even with a permissive root.
            assertFalse(safety.isSafeUserFileDelete("/etc/passwd", allowPrefix = root))
            assertFalse(safety.isSafeUserFileDelete(root, allowPrefix = root))
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun scansPrivacyTracesAndCleansThem() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        try {
            writeFile("$home/.cache/google-chrome/Default/Cache/page.bin", ByteArray(1024) { 4 })
            writeFile("$home/.config/google-chrome/Default/History", ByteArray(512) { 5 })
            writeFile("$home/.config/google-chrome/Default/Cookies", ByteArray(256) { 6 })
            writeFile("$home/.config/google-chrome/Default/Preferences", ByteArray(64) { 7 })
            writeFile("$home/.cache/BraveSoftware/Brave-Browser/Default/Cache/page.bin", ByteArray(256) { 8 })
            writeFile("$home/.config/BraveSoftware/Brave-Browser/Default/History", ByteArray(128) { 9 })
            writeFile("$home/.config/BraveSoftware/Brave-Browser/Default/Cookies", ByteArray(64) { 10 })

            val entries = scanPrivacy(
                platform = LemonPlatform.Linux,
                home = home,
                tempDir = "$root/tmp",
            )
            val ids = entries.map { it.entry.id }.toSet()
            assertTrue("chrome-cache" in ids)
            assertTrue("chrome-history" in ids)
            assertTrue("chrome-cookies" in ids)
            assertTrue("brave-cache" in ids)
            assertTrue("brave-history" in ids)
            assertTrue("brave-cookies" in ids)
            val history = entries.first { it.entry.id == "chrome-history" }
            assertTrue(history.targets.any { it.path.endsWith("/Default/History") })
            assertTrue(isSafePrivacyDelete(history.targets.first().path, LemonPlatform.Linux, home))
            assertFalse(isSafePrivacyDelete(home, LemonPlatform.Linux, home))
            assertFalse(isSafePrivacyDelete("$home/.config", LemonPlatform.Linux, home))

            val targets = entries.filter { it.entry.id == "chrome-history" || it.entry.id == "chrome-cache" }
                .flatMap { it.targets }
            val report = deleteTargetsChecked(
                targets = targets,
                guard = { isSafePrivacyDelete(it, LemonPlatform.Linux, home) },
                home = home,
            )
            assertTrue(report.failures.isEmpty())
            assertFalse(FileOps.exists("$home/.config/google-chrome/Default/History"))
            assertFalse(FileOps.exists("$home/.cache/google-chrome/Default/Cache"))
            assertTrue(FileOps.exists("$home/.config/google-chrome/Default/Preferences"))
            assertTrue(FileOps.exists("$home/.config/google-chrome/Default/Cookies"))
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun scansAndUninstallsMacAppWithLeftovers() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        try {
            val appRoot = "$home/Applications"
            val appPath = "$appRoot/Fake.app"
            writeText(
                "$appPath/Contents/Info.plist",
                """
                <plist version="1.0"><dict>
                <key>CFBundleIdentifier</key><string>com.example.fake</string>
                <key>CFBundleName</key><string>Fake</string>
                </dict></plist>
                """.trimIndent(),
            )
            writeFile("$appPath/Contents/MacOS/Fake", ByteArray(4096) { 2 })
            writeFile("$home/Library/Caches/com.example.fake/cache.bin", ByteArray(1024) { 3 })
            writeFile("$home/Library/Preferences/com.example.fake.plist", ByteArray(128) { 4 })
            writeFile("$home/Library/Application Support/Fake/config.json", ByteArray(256) { 5 })
            writeFile("$home/Library/Keychains/login.keychain-db", ByteArray(64) { 6 })

            val apps = scanInstalledApps(
                platform = LemonPlatform.MacOS,
                home = home,
                appRoots = listOf(appRoot),
            )
            assertEquals(1, apps.size)
            val app = apps.first()
            assertEquals("Fake", app.name)
            assertEquals(appPath, app.appPath)
            assertTrue(app.leftovers.any { it.path.endsWith("Library/Caches/com.example.fake") })
            assertTrue(app.leftovers.any { it.path.endsWith("Preferences/com.example.fake.plist") })
            assertTrue(app.leftovers.none { it.path.contains("Keychains") })
            assertTrue(app.totalSize >= 4096 + 1024 + 128 + 256)
            assertTrue(isSafeUninstallTarget(appPath, LemonPlatform.MacOS, home))

            val report = uninstallApps(LemonPlatform.MacOS, home, listOf(app))
            assertTrue(report.failures.isEmpty(), report.failures.joinToString { it.path + ":" + it.reason })
            assertFalse(FileOps.exists(appPath))
            assertFalse(FileOps.exists("$home/Library/Caches/com.example.fake"))
            assertFalse(FileOps.exists("$home/Library/Preferences/com.example.fake.plist"))
            assertFalse(FileOps.exists("$home/Library/Application Support/Fake"))
            assertTrue(FileOps.exists("$home/Library/Keychains/login.keychain-db"))
        } finally {
            cleanup(root)
        }
    }
    @Test
    fun scansAndUninstallsLinuxDesktopAppsWithLeftovers() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        val userApps = "$home/.local/share/applications"
        val flatpakApps = "$home/.local/share/flatpak/exports/share/applications"
        val snapApps = "$home/.local/share/snapd/desktop/applications"
        try {
            val demoDesktop = "$userApps/demo.desktop"
            writeText(
                demoDesktop,
                """
                [Desktop Entry]
                Type=Application
                Name=Demo Tool
                Name[zh_CN]=演示工具
                Exec="$home/.local/bin/demo" --open %U
                Icon=demo
                """.trimIndent(),
            )
            writeFile("$home/.local/bin/demo", ByteArray(4096) { 1 })
            writeFile("$home/.config/demo/settings.conf", ByteArray(128) { 2 })
            writeFile("$home/.cache/demo/cache.bin", ByteArray(1024) { 3 })
            writeFile("$home/.local/share/demo/data.bin", ByteArray(2048) { 4 })
            writeFile("$home/.config/demo-extra/keep.txt", ByteArray(32) { 5 })
            writeText("$userApps/hidden.desktop", "[Desktop Entry]\nType=Application\nName=Hidden\nExec=/usr/bin/true\nHidden=true\n")
            writeText("$userApps/nodisplay.desktop", "[Desktop Entry]\nType=Application\nName=NoDisplay\nExec=/usr/bin/true\nNoDisplay=true\n")
            writeText("$userApps/link.desktop", "[Desktop Entry]\nType=Link\nName=Link\nURL=https://example.com\n")

            writeText(
                "$flatpakApps/org.example.Flat.desktop",
                """
                [Desktop Entry]
                Type=Application
                Name=Flat App
                Exec=/usr/bin/flatpak run --branch=stable --arch=aarch64 --command=flat org.example.Flat
                """.trimIndent(),
            )
            writeFile("$home/.var/app/org.example.Flat/data.bin", ByteArray(2048) { 6 })
            writeFile("$home/.var/app/org.example.Other/keep.bin", ByteArray(64) { 7 })

            writeText(
                "$snapApps/firefox_firefox.desktop",
                """
                [Desktop Entry]
                Type=Application
                Name=Firefox Snap
                Exec=/snap/bin/firefox %u
                """.trimIndent(),
            )
            writeFile("$home/snap/firefox/common/cache.bin", ByteArray(512) { 8 })
            writeFile("$home/snap/other/keep.bin", ByteArray(16) { 9 })

            writeText("$root/dup-a/duplicate.desktop", "[Desktop Entry]\nType=Application\nName=Duplicate\nExec=/usr/bin/true\n")
            writeText("$root/dup-b/duplicate.desktop", "[Desktop Entry]\nType=Application\nName=Duplicate\nExec=/usr/bin/true\n")

            val apps = scanInstalledApps(
                platform = LemonPlatform.Linux,
                home = home,
                appRoots = listOf(userApps, flatpakApps, snapApps, "$root/dup-a", "$root/dup-b"),
            )
            val byName = apps.associateBy { it.name }
            assertTrue("Demo Tool" in byName, "desktop app must be discovered: ${apps.map { it.name }}")
            assertFalse(apps.any { it.name == "Hidden" || it.name == "NoDisplay" || it.name == "Link" })
            assertEquals(1, apps.count { it.name == "Duplicate" }, "duplicate desktop IDs must be deduplicated")

            val demo = byName.getValue("Demo Tool")
            assertTrue(demo.leftovers.any { it.path.endsWith("/.config/demo") })
            assertTrue(demo.leftovers.any { it.path.endsWith("/.cache/demo") })
            assertTrue(demo.leftovers.any { it.path.endsWith("/.local/share/demo") })
            assertTrue(demo.leftovers.any { it.path.endsWith("/.local/bin/demo") })
            assertTrue(demo.leftovers.none { it.path.contains("demo-extra") })
            assertTrue(demo.totalSize >= 4096 + 128 + 1024 + 2048)

            val flat = byName.getValue("Flat App")
            assertTrue(flat.leftovers.any { it.path.endsWith("/.var/app/org.example.Flat") })
            val snap = byName.getValue("Firefox Snap")
            assertTrue(snap.leftovers.any { it.path.endsWith("/snap/firefox") })

            assertTrue(isSafeUninstallTarget(demoDesktop, LemonPlatform.Linux, home))
            assertTrue(isSafeUninstallTarget("$home/.var/app/org.example.Flat", LemonPlatform.Linux, home))
            assertFalse(isSafeUninstallTarget("$home/.var/app", LemonPlatform.Linux, home))
            assertFalse(isSafeUninstallTarget("$home/snap", LemonPlatform.Linux, home))
            assertTrue(isSafeUninstallTarget("/usr/local/share/applications/foo.desktop", LemonPlatform.Linux, home))
            assertTrue(isSafeUninstallTarget("/var/lib/flatpak/exports/share/applications/org.example.Flat.desktop", LemonPlatform.Linux, home))
            assertTrue(isSafeUninstallTarget("/var/lib/snapd/desktop/applications/firefox_firefox.desktop", LemonPlatform.Linux, home))
            assertFalse(isSafeUninstallTarget("/usr/bin/firefox", LemonPlatform.Linux, home))

            val report = uninstallApps(LemonPlatform.Linux, home, listOf(demo, flat, snap))
            assertTrue(report.failures.isEmpty(), report.failures.joinToString { it.path + ":" + it.reason })
            assertFalse(FileOps.exists(demoDesktop))
            assertFalse(FileOps.exists("$home/.local/bin/demo"))
            assertFalse(FileOps.exists("$home/.config/demo"))
            assertFalse(FileOps.exists("$home/.cache/demo"))
            assertFalse(FileOps.exists("$home/.local/share/demo"))
            assertFalse(FileOps.exists("$home/.var/app/org.example.Flat"))
            assertFalse(FileOps.exists("$home/snap/firefox"))
            assertTrue(FileOps.exists("$home/.config/demo-extra/keep.txt"))
            assertTrue(FileOps.exists("$home/.var/app/org.example.Other/keep.bin"))
            assertTrue(FileOps.exists("$home/snap/other/keep.bin"))
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun reportsPlatformEnvironmentAndDiskUsage() {
        val home = homeDirectory()
        assertTrue(home.isNotBlank())
        assertTrue(userName().isNotBlank())
        assertTrue(cpuCount() >= 1)
        assertTrue(currentArch().isNotBlank())
        val usage = diskUsage(home)
        assertNotNull(usage, "diskUsage must be available on the current platform")
        assertTrue(usage.totalBytes > 0L)
        assertTrue(usage.freeBytes in 0L..usage.totalBytes)
    }

    @Test
    fun progressReporterKeepsLastNonEmptyPath() {
        val events = ArrayList<cn.enaium.lemon.engine.ProgressInfo>()
        val reporter = cn.enaium.lemon.engine.ProgressReporter({ events.add(it) }, minIntervalMs = 0L)
        reporter.report(0.1f, "扫描中", "/tmp/current-file.bin", "step 1", force = true)
        reporter.report(0.5f, "扫描中", detail = "step 2", force = true)
        assertEquals("/tmp/current-file.bin", events.last().path)
        assertEquals("step 2", events.last().detail)
    }

    @Test
    fun cleanupUsesRecycleBinAndFileMovePreservesContent() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        val source = "$root/source/data.bin"
        val another = "$root/source/trash-me.bin"
        try {
            writeFile(source, ByteArray(128 * 1024) { (it % 251).toByte() })
            writeFile(another, ByteArray(2048) { 7 })
            if (currentPlatform() != LemonPlatform.Windows) {
                val trashResult = FileOps.trashPath(another, home)
                assertTrue(trashResult.isSuccess, trashResult.exceptionOrNull()?.message)
                assertFalse(FileOps.exists(another))
                val expectedTrash = if (currentPlatform() == LemonPlatform.MacOS) {
                    "$home/.Trash/trash-me.bin"
                } else {
                    "$home/.local/share/Trash/files/trash-me.bin"
                }
                assertTrue(FileOps.exists(expectedTrash), "trash must keep the file recoverable: $expectedTrash")
            }
            val destination = "$root/archive/data.bin"
            val moved = FileOps.movePath(source, destination)
            assertTrue(moved.isSuccess, moved.exceptionOrNull()?.message)
            assertFalse(FileOps.exists(source))
            assertTrue(FileOps.exists(destination))
            assertEquals(128 * 1024L, FileOps.sizeOfFile(destination))
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun groupsSimilarPhotoCandidatesWithoutSelectingByDefault() = runBlocking {
        val root = tempRoot()
        try {
            val bytes = ByteArray(4096) { ((it * 31) % 251).toByte() }
            writeFile("$root/photos/IMG_001.png", bytes)
            writeFile("$root/photos/copy/IMG_001.png", bytes)
            writeFile("$root/photos/other.png", ByteArray(4096) { ((it * 17) % 251).toByte() })
            writeFile("$root/photos/notes.txt", bytes)
            val report = scanSimilarPhotos("$root/photos")
            assertEquals(1, report.groupCount)
            val group = report.groups.single()
            assertEquals(2, group.entries.size)
            assertTrue(group.exactMatch)
            assertTrue(group.entries.all { it.path.endsWith(".png") })
        } finally {
            cleanup(root)
        }
    }

}
