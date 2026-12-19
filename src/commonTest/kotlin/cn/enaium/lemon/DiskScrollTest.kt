package cn.enaium.lemon

import cn.enaium.compencil.foundation.ScrollState
import cn.enaium.compencil.geometry.Density
import cn.enaium.compencil.geometry.Offset
import cn.enaium.compencil.graphics.text.BitmapTextEngine
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.ui.PointerEvent
import cn.enaium.compencil.ui.PointerEventType
import cn.enaium.compencil.ui.SemanticsNode
import cn.enaium.compencil.ui.UiComposition
import cn.enaium.lemon.engine.DiskEntry
import cn.enaium.lemon.ui.DiskAnalyzerPage
import cn.enaium.lemon.ui.DiskController
import cn.enaium.lemon.ui.DiskUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiskScrollTest {
    private fun findNode(node: SemanticsNode?, label: String): SemanticsNode? {
        if (node == null) return null
        if (node.properties.label == label) return node
        for (child in node.children) {
            val found = findNode(child, label)
            if (found != null) return found
        }
        return null
    }

    private fun createController(home: String, count: Int): DiskController {
        val controller = DiskController(home, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        val entries = (0 until count).map { index ->
            DiskEntry(
                path = "$home/item-${index.toString().padStart(3, '0')}",
                name = "item-${index.toString().padStart(3, '0')}",
                size = (count - index).toLong() * 1024L * 1024L,
                isDirectory = index % 2 == 0,
            )
        }
        controller.state.value = DiskUiState(
            currentPath = home,
            entries = entries,
            analysisRoot = home,
            usingCache = false,
        )
        return controller
    }

    @Test
    fun diskPageScrollsMonotonicallyWithoutBounce() {
        val home = "/tmp/disk-scroll-home"
        val controller = createController(home, 80)
        val scroll = ScrollState()
        val composition = UiComposition()
        try {
            composition.density = Density(1f, 1f)
            composition.textEngine = BitmapTextEngine
            composition.setContent { MaterialTheme { DiskAnalyzerPage(home, controller, scroll) } }
            repeat(2) { composition.render(600, 500) }
            var previous = scroll.value
            repeat(30) {
                composition.pointerEvent(
                    PointerEvent(PointerEventType.Scroll, Offset(300f, 250f), scrollDelta = 100f),
                )
                composition.render(600, 500)
                assertTrue(scroll.value >= previous, "Wheel down jumped backwards: $previous -> ${scroll.value}")
                previous = scroll.value
            }
            assertTrue(previous > 1000, "Disk page should scroll down, got $previous")
            assertTrue(scroll.maxValue >= previous)

            repeat(80) {
                composition.pointerEvent(
                    PointerEvent(PointerEventType.Scroll, Offset(300f, 250f), scrollDelta = -100f),
                )
                composition.render(600, 500)
                assertTrue(scroll.value <= previous, "Wheel up jumped forwards (bounce): $previous -> ${scroll.value}")
                previous = scroll.value
            }
            assertEquals(0, previous, "Scrolling up should return to the top without bouncing")
        } finally {
            composition.close()
        }
    }

    @Test
    fun diskPageLoadsMoreEntriesInPages() {
        val home = "/tmp/disk-page-home"
        val controller = createController(home, 150)
        val scroll = ScrollState()
        val composition = UiComposition()
        try {
            composition.density = Density(1f, 1f)
            composition.textEngine = BitmapTextEngine
            composition.setContent { MaterialTheme { DiskAnalyzerPage(home, controller, scroll) } }
            repeat(2) { composition.render(600, 500) }
            scroll.scrollTo(scroll.maxValue)
            composition.render(600, 500)
            val more = findNode(composition.semanticsTree(), "显示更多目录项")
            assertNotNull(more, "Large directory should expose load-more action")
            assertTrue(composition.semanticsTree()?.let { findNode(it, "进入文件夹 item-148") } == null)
            more.properties.onClick!!.invoke()
            repeat(2) { composition.render(600, 500) }
            scroll.scrollTo(scroll.maxValue)
            composition.render(600, 500)
            assertNull(findNode(composition.semanticsTree(), "显示更多目录项"), "All entries should be visible after loading more")
            assertNotNull(findNode(composition.semanticsTree(), "进入文件夹 item-148"))
        } finally {
            composition.close()
        }
    }
}
