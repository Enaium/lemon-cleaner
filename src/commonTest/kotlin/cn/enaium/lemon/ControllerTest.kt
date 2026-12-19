package cn.enaium.lemon

import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.Density
import cn.enaium.compencil.graphics.DisplayList
import cn.enaium.compencil.graphics.DrawCommand
import cn.enaium.compencil.graphics.text.BitmapTextEngine
import cn.enaium.compencil.graphics.text.TextEngine
import cn.enaium.compencil.renderer.SoftwareRenderer
import cn.enaium.compencil.thorvg.loadDesktopTextEngine
import cn.enaium.compencil.ui.SemanticsNode
import cn.enaium.compencil.ui.UiComposition
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.engine.ProgressInfo
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.ui.AppControllers
import cn.enaium.lemon.ui.LemonApp
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.createDirectories
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.parent
import io.github.vinceglb.filekit.write
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ControllerTest {
    private fun tempRoot(): String = "/tmp/lemon-cleaner-ctrl-${Random.nextInt(100000, 999999)}"

    private suspend fun writeFile(path: String, bytes: ByteArray) {
        val file = PlatformFile(path)
        file.parent()?.createDirectories()
        file.write(bytes)
    }

    private suspend fun cleanup(path: String) {
        val file = PlatformFile(path)
        if (file.exists()) file.delete(mustExist = false, recursively = true)
    }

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

    @Test
    fun scanContinuesInBackgroundAndSelectionDefaultsToEmpty() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        val temp = "$root/tmp"
        try {
            writeFile("$home/.cache/com.example.App/cache.bin", ByteArray(4096) { 7 })
            writeFile("$home/.cache/google-chrome/Default/Cache/data.bin", ByteArray(8192) { 3 })
            writeFile("$home/.npm/_cacache/content/file.bin", ByteArray(1024) { 2 })
            writeFile("$home/.local/share/Trash/files/old.bin", ByteArray(2048) { 1 })
            val duplicateBytes = ByteArray(2048) { 42 }
            writeFile("$home/dups/a.bin", duplicateBytes)
            writeFile("$home/dups/sub/b.bin", duplicateBytes)

            val controllers = AppControllers(LemonPlatform.Linux, home, temp)
            // Fake Linux platform rules against the temp home.
            assertEquals(LemonPlatform.Linux, controllers.platform)

            val engine = controllers.engine
            val progressList = ArrayList<ProgressInfo>()
            val report = engine.scan(onProgress = { progressList.add(it) })
            assertTrue(report.allItems.isNotEmpty())
            assertTrue(progressList.any { it.label.isNotEmpty() })
            assertTrue(progressList.any { it.path.contains(home) }, "scan progress must include current path")

            // Controllers default to nothing selected after scanning.
            val junkStart = controllers.junk.state.value
            assertTrue(junkStart.selected.isEmpty())

            controllers.junk.scan()
            withTimeout(15_000) {
                while (controllers.junk.state.value.scanning) delay(20)
            }
            val junkDone = controllers.junk.state.value
            assertNotNull(junkDone.report)
            assertTrue(junkDone.report!!.allItems.isNotEmpty())
            assertTrue(junkDone.selected.isEmpty(), "junk scan must not pre-select items")
            assertTrue(junkDone.scanProgress.path.isNotEmpty() || junkDone.report != null)
            assertTrue(controllers.junk.selectedTargets().isEmpty())

            // Duplicates default to nothing selected as well.
            controllers.duplicates.setRoot(home)
            controllers.duplicates.scan()
            withTimeout(15_000) {
                while (controllers.duplicates.state.value.scanning) delay(20)
            }
            val dupDone = controllers.duplicates.state.value
            assertEquals(1, dupDone.groups?.size ?: 0)
            assertTrue(dupDone.selected.isEmpty(), "duplicate scan must not pre-select copies")
        } finally {
            cleanup(root)
        }
    }

    @Test
    fun uiCollapseDuringScanKeepsProgressAndResults() = runBlocking {
        val root = tempRoot()
        val home = "$root/home"
        val temp = "$root/tmp"
        val engine = loadDesktopTextEngine()
        val composition = UiComposition()
        try {
            writeFile("$home/.cache/com.example.App/cache.bin", ByteArray(4096) { 7 })
            writeFile("$home/.cache/app-two/cache.bin", ByteArray(2048) { 8 })
            writeFile("$home/.npm/_cacache/content/file.bin", ByteArray(1024) { 2 })

            val controllers = AppControllers(LemonPlatform.Linux, home, temp)
            composition.density = Density(1f, 1f)
            composition.textEngine = engine ?: BitmapTextEngine
            composition.setContent { LemonApp(resizeWindow = { _, _ -> true }, injectedControllers = controllers) }
            repeat(2) { composition.render(383, 618) }

            val expand = findNode(composition.semanticsTree(), "展开功能面板")
            assertNotNull(expand)
            expand.properties.onClick?.invoke()
            repeat(2) { composition.render(1000, 618) }

            val junkTile = findNode(composition.semanticsTree(), "打开 一键清理")
            assertNotNull(junkTile)
            junkTile.properties.onClick?.invoke()
            repeat(2) { composition.render(1000, 618) }

            // Start scan via header button, then immediately collapse the panel.
            val scanButton = findNode(composition.semanticsTree(), "开始扫描")
            assertNotNull(scanButton)
            scanButton.properties.onClick?.invoke()
            composition.render(1000, 618)
            val collapse = findNode(composition.semanticsTree(), "收起功能面板")
            assertNotNull(collapse)
            collapse.properties.onClick?.invoke()
            repeat(2) { composition.render(383, 618) }

            // While collapsed, scan must continue in the background.
            withTimeout(15_000) {
                while (controllers.junk.state.value.scanning) {
                    composition.render(383, 618)
                    delay(25)
                }
            }
            val finished = controllers.junk.state.value
            assertNotNull(finished.report)
            assertTrue(finished.report!!.allItems.isNotEmpty(), "background scan must keep results")
            assertTrue(finished.selected.isEmpty())

            // Re-open the panel and the Junk page: results are still there.
            val expandAgain = findNode(composition.semanticsTree(), "展开功能面板")
            assertNotNull(expandAgain)
            expandAgain.properties.onClick?.invoke()
            repeat(2) { composition.render(1000, 618) }
            val junkTileAgain = findNode(composition.semanticsTree(), "打开 一键清理")
            assertNotNull(junkTileAgain)
            junkTileAgain.properties.onClick?.invoke()
            repeat(2) { composition.render(1000, 618) }
            val frame = composition.render(1000, 618)
            val texts = drawText(frame)
            assertTrue(texts.any { it.contains("用户缓存") }, "results must survive panel collapse: $texts")
            assertTrue(texts.any { it.contains("默认未勾选任何项目") }, "selection must default to empty: $texts")
            assertTrue(rendererNonEmpty(frame), "UI must render results")
        } finally {
            composition.close()
            engine?.close()
            cleanup(root)
        }
    }

    private fun rendererNonEmpty(frame: DisplayList): Boolean {
        val renderer = SoftwareRenderer(1000, 618, Color.White)
        return try {
            renderer.render(frame)
            renderer.pixels.count { it != renderer.pixels.first() } > 2000
        } finally {
            renderer.close()
        }
    }
}
