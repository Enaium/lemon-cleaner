package cn.enaium.lemon

import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.Density
import cn.enaium.compencil.graphics.DisplayList
import cn.enaium.compencil.graphics.DrawCommand
import cn.enaium.compencil.graphics.text.BitmapTextEngine
import cn.enaium.compencil.graphics.text.TextEngine
import cn.enaium.compencil.renderer.SoftwareRenderer
import cn.enaium.compencil.ui.SemanticsNode
import cn.enaium.compencil.ui.UiComposition
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.padding
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.platform.currentPlatform
import cn.enaium.lemon.platform.loadPlatformTextEngine
import cn.enaium.lemon.ui.AppControllers
import cn.enaium.lemon.ui.LemonApp
import cn.enaium.lemon.ui.StartupItemsController
import cn.enaium.lemon.ui.StartupItemsPage
import cn.enaium.lemon.ui.StartupItemsState
import cn.enaium.lemon.platform.StartupItem
import cn.enaium.lemon.platform.StartupItemKind
import cn.enaium.lemon.platform.StartupItemScope
import cn.enaium.compencil.ui.PointerEvent
import cn.enaium.compencil.ui.PointerEventType
import cn.enaium.compencil.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import cn.enaium.lemon.engine.scanSimilarPhotos
import cn.enaium.lemon.ui.ProgressState
import cn.enaium.lemon.ui.TaskProgressPanel
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.createDirectories
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.parent
import io.github.vinceglb.filekit.write
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UiRenderTest {
    private val compactWidth = 383
    private val compactHeight = 618
    private val expandedWidth = 1000
    private val expandedHeight = 618

    private fun findNode(node: SemanticsNode?, label: String): SemanticsNode? {
        if (node == null) return null
        if (node.properties.label == label) return node
        for (child in node.children) {
            val found = findNode(child, label)
            if (found != null) return found
        }
        return null
    }

    private fun drawText(frame: DisplayList): List<String> =
        frame.commands.filterIsInstance<DrawCommand.DrawText>()
            .flatMap { it.layout.lines }
            .map { it.text }

    private fun freshComposition(engine: TextEngine?): UiComposition {
        val composition = UiComposition()
        composition.density = Density(1f, 1f)
        composition.textEngine = engine ?: BitmapTextEngine
        return composition
    }

    @Test
    fun rendersOriginalLayoutCompactHomeAndToolGrid() {
        val engine = loadPlatformTextEngine()
        val composition = freshComposition(engine)
        try {
            composition.setContent { LemonApp(resizeWindow = { _, _ -> true }) }
            repeat(2) { composition.render(compactWidth, compactHeight) }
            val compactFrame = composition.render(compactWidth, compactHeight)
            val compactTexts = drawText(compactFrame)
            assertTrue(compactTexts.any { it.contains("畅快清理，清爽一下") }, "Compact home must show original slogan: $compactTexts")
            assertTrue(compactTexts.any { it.contains("欢迎使用 Lemon Cleaner") })
            assertTrue(compactTexts.any { it.contains("开始扫描") })
            assertTrue(compactTexts.none { it.contains("大文件清理") }, "Right tool panel must be hidden by default: $compactTexts")
            writeScreenshot("build/screenshots/00-compact.png", compactFrame, compactWidth, compactHeight)

            val expand = findNode(composition.semanticsTree(), "展开功能面板")
            assertNotNull(expand, "Compact home must expose the tool panel toggle")
            expand.properties.onClick?.invoke() ?: error("Expand button has no onClick")
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            val gridFrame = composition.render(expandedWidth, expandedHeight)
            val gridTexts = drawText(gridFrame)
            for (expected in listOf(
                "大文件清理", "查找 50MB 以上的文件",
                "重复文件清理", "查找内容一样的文件",
                "相似照片清理", "快速查找相似照片",
                "启动项管理", "快速停用开机自启应用",
                "一键清理", "应用卸载", "强力卸载已安装应用",
                "隐私清理", "清理浏览器内敏感信息",
                "清理规则", "磁盘空间分析", "深度分析存储情况",
                "系统信息", "运行环境与技术支持",
            )) {
                assertTrue(gridTexts.any { it.contains(expected) }, "Tool grid must contain '$expected': $gridTexts")
            }
            writeScreenshot("build/screenshots/01-tool-grid.png", gridFrame, expandedWidth, expandedHeight)

            val tools = listOf(
                Triple("大文件清理", "扫描目录", "02-bigfiles.png"),
                Triple("重复文件清理", "扫描目录", "03-duplicates.png"),
                Triple("相似照片清理", "扫描目录", "13-similar-photos.png"),
                Triple("启动项管理", "扫描启动项", "14-startup-items.png"),
                Triple("一键清理", "腾讯柠檬清理", "04-junk.png"),
                Triple("应用卸载", "扫描应用", "05-uninstaller.png"),
                Triple("隐私清理", "清理浏览器缓存、Cookies 与历史记录", "06-privacy.png"),
                Triple("清理规则", "规则版本", "07-rules.png"),
                Triple("磁盘空间分析", "分析当前目录", "08-disk.png"),
                Triple("系统信息", "运行平台", "09-system.png"),
            )
            for ((title, marker, screenshot) in tools) {
                val tile = findNode(composition.semanticsTree(), "打开 $title")
                assertNotNull(tile, "Tile '打开 $title' must exist in tool grid")
                tile.properties.onClick?.invoke() ?: error("Tile '$title' has no onClick")
                repeat(2) { composition.render(expandedWidth, expandedHeight) }
                val pageFrame = composition.render(expandedWidth, expandedHeight)
                val pageTexts = drawText(pageFrame)
                assertTrue(pageTexts.any { it.contains(title) }, "Page '$title' title must render: $pageTexts")
                assertTrue(pageTexts.any { it.contains(marker) }, "Page '$title' must show '$marker': $pageTexts")
                writeScreenshot("build/screenshots/$screenshot", pageFrame, expandedWidth, expandedHeight)

                val back = findNode(composition.semanticsTree(), "返回工具列表")
                assertNotNull(back, "Tool page '$title' must offer back navigation")
                back.properties.onClick?.invoke() ?: error("Back button has no onClick")
                repeat(2) { composition.render(expandedWidth, expandedHeight) }
                val backTexts = drawText(composition.render(expandedWidth, expandedHeight))
                assertTrue(backTexts.any { it.contains("重复文件清理") }, "Back must return to tool grid")
            }

            val collapse = findNode(composition.semanticsTree(), "收起功能面板")
            assertNotNull(collapse, "Expanded view must offer collapse")
            collapse.properties.onClick?.invoke() ?: error("Collapse has no onClick")
            repeat(2) { composition.render(compactWidth, compactHeight) }
            val collapsedTexts = drawText(composition.render(compactWidth, compactHeight))
            assertTrue(collapsedTexts.any { it.contains("畅快清理，清爽一下") }, "Collapse must return to compact home")
            assertTrue(collapsedTexts.none { it.contains("大文件清理") })
        } finally {
            composition.close()
            engine?.close()
        }
    }

    @Test
    fun scanPageBackReturnsToToolGrid() = runBlocking {
        val root = "/tmp/lemon-nav-${kotlin.random.Random.nextInt(100000, 999999)}"
        val home = "$root/home"
        val temp = "$root/tmp"
        PlatformFile(home).createDirectories()
        PlatformFile(temp).createDirectories()
        val engine = loadPlatformTextEngine()
        val composition = freshComposition(engine)
        try {
            val controllers = AppControllers(currentPlatform(), home, temp)
            composition.setContent {
                LemonApp(resizeWindow = { _, _ -> true }, injectedControllers = controllers)
            }
            repeat(2) { composition.render(compactWidth, compactHeight) }
            val scanButton = findNode(composition.semanticsTree(), "开始扫描")
            assertNotNull(scanButton, "Compact scan button must exist")
            scanButton.properties.onClick?.invoke() ?: error("Scan button has no onClick")
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            val scanningTexts = drawText(composition.render(expandedWidth, expandedHeight))
            assertTrue(scanningTexts.any { it.contains("一键清理") }, "Scan must open junk page: $scanningTexts")
            val back = findNode(composition.semanticsTree(), "返回工具列表")
            assertNotNull(back, "Scan page must expose back navigation")
            back.properties.onClick?.invoke() ?: error("Back button has no onClick")
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            val afterBack = drawText(composition.render(expandedWidth, expandedHeight))
            assertTrue(
                afterBack.any { it.contains("大文件清理") },
                "Back from scan page must return to tool grid: $afterBack",
            )
            controllers.junk.cancelScan()
        } finally {
            composition.close()
            engine?.close()
            PlatformFile(root).delete(mustExist = false, recursively = true)
        }
    }

    @Test
    fun pageHeaderStaysFixedAboveScrolledResults() {
        val engine = loadPlatformTextEngine()
        val composition = freshComposition(engine)
        try {
            val items = (0 until 30).map { index ->
                StartupItem(
                    id = "item-$index",
                    name = "Lemon Startup ${index.toString().padStart(2, '0')}",
                    path = "/Users/demo/Library/LaunchAgents/lemon-$index.plist",
                    kind = StartupItemKind.Application,
                    scope = StartupItemScope.User,
                    enabled = true,
                    canDisable = true,
                    canRemove = true,
                    detail = "/usr/bin/true",
                )
            }
            val controller = StartupItemsController(LemonPlatform.MacOS, "/Users/demo", CoroutineScope(Dispatchers.Unconfined))
            controller.state.value = StartupItemsState(items = items, warnings = listOf("platform hint"))
            composition.setContent { MaterialTheme { StartupItemsPage("/Users/demo", controller) } }
            repeat(2) { composition.render(1000, 618) }
            val firstFrame = composition.render(1000, 618)
            val titleBefore = firstFrame.commands.filterIsInstance<DrawCommand.DrawText>()
                .first { draw -> draw.layout.lines.any { it.text.contains("启动项管理") } }
            val titleYBefore = titleBefore.origin.y

            repeat(24) {
                composition.pointerEvent(PointerEvent(PointerEventType.Scroll, Offset(500f, 350f), scrollDelta = 120f))
                composition.render(1000, 618)
            }
            val scrolledFrame = composition.render(1000, 618)
            val scrolledTexts = drawText(scrolledFrame)
            assertTrue(scrolledTexts.any { it.contains("Lemon Startup 24") || it.contains("Lemon Startup 25") }, "list must scroll: $scrolledTexts")
            val titleAfter = scrolledFrame.commands.filterIsInstance<DrawCommand.DrawText>()
                .first { draw -> draw.layout.lines.any { it.text.contains("启动项管理") } }
            assertEquals(titleYBefore, titleAfter.origin.y, "page header must stay fixed while results scroll")
            assertTrue(drawText(scrolledFrame).any { it.contains("重新扫描") }, "page header actions must remain visible")
            writeScreenshot("build/screenshots/16-startup-results-scrolled.png", scrolledFrame, 1000, 618)
        } finally {
            composition.close()
            engine?.close()
        }
    }

    @Test
    fun rendersCurrentScannedFileInProgressPanel() {
        val engine = loadPlatformTextEngine()
        val composition = freshComposition(engine)
        try {
            composition.setContent {
                MaterialTheme {
                    Box(Modifier.fillMaxSize().padding(16.dp)) {
                        TaskProgressPanel(
                            title = "正在扫描大文件",
                            progress = ProgressState(
                                active = true,
                                progress = 0.42f,
                                label = "正在扫描大文件",
                                path = "/Users/demo/Documents/projects/report.pdf",
                                detail = "已检查 64 个文件",
                            ),
                            home = "/Users/demo",
                        )
                    }
                }
            }
            repeat(2) { composition.render(560, 260) }
            val frame = composition.render(560, 260)
            val texts = drawText(frame)
            assertTrue(texts.any { it.contains("当前扫描到的文件") }, "Progress panel must label current scanned file: $texts")
            assertTrue(texts.any { it.contains("report.pdf") }, "Progress panel must highlight current file name: $texts")
            assertTrue(texts.any { it.contains("~/Documents/projects") }, "Progress panel must show the current file directory: $texts")
            assertTrue(texts.none { it.contains("当前位置") }, "Old current-position label must be gone: $texts")
            writeScreenshot("build/screenshots/12-progress-current-file.png", frame, 560, 260)
        } finally {
            composition.close()
            engine?.close()
        }
    }

    @Test
    fun rendersDiskTreemapAndNavigatesFromCache() = runBlocking {
        val root = "/tmp/lemon-treemap-ui-${kotlin.random.Random.nextInt(100000, 999999)}"
        val home = "$root/home"
        val temp = "$root/tmp"
        suspend fun write(path: String, bytes: ByteArray) {
            val file = PlatformFile(path)
            file.parent()?.createDirectories()
            file.write(bytes)
        }
        val engine = loadPlatformTextEngine()
        val composition = freshComposition(engine)
        try {
            write("$home/dirA/a.bin", ByteArray(4096) { 1 })
            write("$home/dirA/sub/s.bin", ByteArray(2048) { 2 })
            write("$home/dirB/b.bin", ByteArray(8192) { 3 })
            write("$home/top.bin", ByteArray(1024) { 4 })

            val controllers = AppControllers(LemonPlatform.Linux, home, temp)
            controllers.disk.analyze(home)
            withTimeout(15_000) {
                while (controllers.disk.state.value.scanning) delay(15)
            }
            val analyzed = controllers.disk.state.value
            assertTrue(analyzed.entries?.map { it.name } == listOf("dirB", "dirA", "top.bin"))
            assertEquals(8192L, analyzed.entries!![0].size)
            assertEquals(6144L, analyzed.entries!![1].size)

            composition.setContent { LemonApp(resizeWindow = { _, _ -> true }, injectedControllers = controllers) }
            repeat(2) { composition.render(compactWidth, compactHeight) }
            findNode(composition.semanticsTree(), "展开功能面板")!!.properties.onClick!!.invoke()
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            findNode(composition.semanticsTree(), "打开 磁盘空间分析")!!.properties.onClick!!.invoke()
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            val frame = composition.render(expandedWidth, expandedHeight)
            val texts = drawText(frame)
            assertTrue(texts.any { it.contains("TreeMap 空间分布") }, "TreeMap view must render: $texts")
            assertTrue(texts.any { it.contains("dirA") }, "directory labels must render: $texts")
            assertTrue(
                texts.none { it.contains("上级目录") || it.contains("返回上级") },
                "Root analysis must not expose a parent-directory action: $texts",
            )
            writeScreenshot("build/screenshots/10-disk-treemap.png", frame, expandedWidth, expandedHeight)

            val treemapLeaf = findNode(composition.semanticsTree(), "打开目录 dirA")
            assertNotNull(treemapLeaf, "TreeMap directory leaf must be clickable")
            treemapLeaf.properties.onClick!!.invoke()
            // Navigation must use cached directory sizes instantly, without scanning.
            assertTrue(!controllers.disk.state.value.scanning, "cache navigation must not start a scan")
            assertTrue(controllers.disk.state.value.usingCache, "navigation must reuse cached analysis")
            assertTrue(controllers.disk.state.value.currentPath.endsWith("/dirA"))
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            val childFrame = composition.render(expandedWidth, expandedHeight)
            val childTexts = drawText(childFrame)
            assertTrue(childTexts.any { it.contains("a.bin") }, "child entries must render from cache: $childTexts")
            assertTrue(childTexts.any { it.contains("sub") })
            assertTrue(childTexts.any { it.contains("上级目录") }, "Child directory must show the parent-directory action: $childTexts")
            writeScreenshot("build/screenshots/11-disk-treemap-child.png", childFrame, expandedWidth, expandedHeight)

            val up = findNode(composition.semanticsTree(), "上级目录")
            assertNotNull(up, "Child directory must expose the cached parent navigation")
            up.properties.onClick!!.invoke()
            assertTrue(!controllers.disk.state.value.scanning, "Going up must use cached analysis, not rescan")
            assertTrue(controllers.disk.state.value.usingCache)
            assertEquals(
                controllers.disk.state.value.analysisRoot,
                controllers.disk.state.value.currentPath,
            )
            repeat(2) { composition.render(expandedWidth, expandedHeight) }
            val backTexts = drawText(composition.render(expandedWidth, expandedHeight))
            assertTrue(
                backTexts.none { it.contains("上级目录") || it.contains("返回上级") },
                "Returning to the analysis root must hide parent-directory actions: $backTexts",
            )
        } finally {
            composition.close()
            engine?.close()
            val dir = PlatformFile(root)
            if (dir.exists()) dir.delete(mustExist = false, recursively = true)
        }
    }

    @Test
    fun groupsPerceptuallySimilarPngImages() = runBlocking {
        val root = "/tmp/lemon-photo-similarity-${kotlin.random.Random.nextInt(100000, 999999)}"
        try {
            val base = IntArray(64 * 64) { index ->
                val x = index % 64
                val y = index / 64
                (0xFF shl 24) or (((x * 4 + y) % 256) shl 16) or
                    (((y * 4 + 48) % 256) shl 8) or (80 + x)
            }
            val similar = base.copyOf().also { pixels ->
                pixels[100] = (0xFF shl 24) or (0x10 shl 16) or (0x20 shl 8) or 0x30
                pixels[500] = (0xFF shl 24) or (0x30 shl 16) or (0x18 shl 8) or 0x40
            }
            val different = IntArray(64 * 64) { index ->
                val x = index % 64
                val y = index / 64
                (0xFF shl 24) or ((240 - x * 3) shl 16) or ((30 + y * 2) shl 8) or (220 - y * 2)
            }
            suspend fun writePng(path: String, pixels: IntArray) {
                val file = PlatformFile(path)
                file.parent()?.createDirectories()
                file.write(encodePng(64, 64, pixels))
            }
            writePng("$root/photos/a.png", base)
            writePng("$root/photos/copy/b.png", similar)
            writePng("$root/photos/other.png", different)
            val report = scanSimilarPhotos("$root/photos")
            val group = report.groups.firstOrNull { group -> group.entries.any { it.path.endsWith("/a.png") } }
            assertNotNull(group, "similar PNGs must be grouped: ${report.groups}")
            assertTrue(group.perceptual, "decoded PNGs must use perceptual grouping")
            assertTrue(group.entries.any { it.path.endsWith("/copy/b.png") })
            assertTrue(group.entries.none { it.path.endsWith("/other.png") })
        } finally {
            val dir = PlatformFile(root)
            if (dir.exists()) dir.delete(mustExist = false, recursively = true)
        }
    }

    private fun writeScreenshot(path: String, frame: DisplayList, width: Int, height: Int) {
        val renderer = SoftwareRenderer(width, height, Color.White)
        try {
            renderer.render(frame)
            val changed = renderer.pixels.count { it != renderer.pixels.first() }
            assertTrue(changed > 2000, "$path must contain visible UI pixels (changed=$changed)")
            val file = Path(path)
            file.parent?.let { SystemFileSystem.createDirectories(it) }
            SystemFileSystem.sink(file).buffered().use { sink ->
                sink.write(encodePng(width, height, renderer.pixels))
            }
        } finally {
            renderer.close()
        }
    }

    private fun encodePng(width: Int, height: Int, argb: IntArray): ByteArray {
        val raw = ByteArray(height * (1 + width * 4))
        var cursor = 0
        for (y in 0 until height) {
            raw[cursor++] = 0
            val row = y * width
            for (x in 0 until width) {
                val color = argb[row + x]
                raw[cursor++] = ((color ushr 16) and 0xFF).toByte()
                raw[cursor++] = ((color ushr 8) and 0xFF).toByte()
                raw[cursor++] = (color and 0xFF).toByte()
                raw[cursor++] = ((color ushr 24) and 0xFF).toByte()
            }
        }
        val output = Buffer()
        output.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = Buffer()
        ihdr.writeInt(width)
        ihdr.writeInt(height)
        ihdr.write(byteArrayOf(8, 6, 0, 0, 0))
        writeChunk(output, "IHDR", ihdr.readByteArray())
        writeChunk(output, "IDAT", zlibStored(raw))
        writeChunk(output, "IEND", ByteArray(0))
        return output.readByteArray()
    }

    private fun writeChunk(buffer: Buffer, type: String, data: ByteArray) {
        buffer.writeInt(data.size)
        val typeBytes = type.encodeToByteArray()
        buffer.write(typeBytes)
        buffer.write(data)
        var crc = 0xFFFFFFFFu.toInt()
        for (byte in typeBytes) crc = crc32Update(crc, byte)
        for (byte in data) crc = crc32Update(crc, byte)
        buffer.writeInt(crc.inv())
    }

    private fun crc32Update(crc: Int, byte: Byte): Int {
        var value = crc xor (byte.toInt() and 0xFF)
        for (i in 0 until 8) {
            value = if (value and 1 != 0) (value ushr 1) xor -306674912 else value ushr 1
        }
        return value
    }

    private fun zlibStored(raw: ByteArray): ByteArray {
        val result = Buffer()
        result.write(byteArrayOf(0x78, 0x01))
        var offset = 0
        while (offset < raw.size) {
            val remaining = raw.size - offset
            val blockSize = minOf(remaining, 65535)
            val last = offset + blockSize >= raw.size
            result.write(byteArrayOf(if (last) 1 else 0))
            result.write(byteArrayOf((blockSize and 0xFF).toByte(), (blockSize ushr 8).toByte()))
            val inverse = blockSize.inv()
            result.write(byteArrayOf((inverse and 0xFF).toByte(), (inverse ushr 8).toByte()))
            result.write(raw, offset, offset + blockSize)
            offset += blockSize
        }
        var a = 1
        var b = 0
        for (byte in raw) {
            a = (a + (byte.toInt() and 0xFF)) % 65521
            b = (b + a) % 65521
        }
        result.writeInt((b shl 16) or a)
        return result.readByteArray()
    }
}

private fun Buffer.writeInt(value: Int) {
    write(byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()))
}
