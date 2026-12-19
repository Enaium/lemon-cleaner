package cn.enaium.lemon

import cn.enaium.lemon.engine.DiskEntry
import cn.enaium.lemon.ui.TreemapItem
import cn.enaium.lemon.ui.TreemapSlice
import cn.enaium.lemon.ui.buildTreemapSlice
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TreemapTest {
    private fun leafShares(
        slice: TreemapSlice,
        factor: Float = 1f,
        out: MutableList<Pair<TreemapItem, Float>> = ArrayList(),
    ): List<Pair<TreemapItem, Float>> {
        when (slice) {
            TreemapSlice.Empty -> Unit
            is TreemapSlice.Leaf -> out.add(slice.item to factor)
            is TreemapSlice.RowSlice -> {
                assertTrue(abs(slice.children.sumOf { it.first.toDouble() } - 1.0) < 0.02, "row weights must sum to 1")
                for ((weight, child) in slice.children) leafShares(child, factor * weight, out)
            }
            is TreemapSlice.ColumnSlice -> {
                assertTrue(abs(slice.children.sumOf { it.first.toDouble() } - 1.0) < 0.02, "column weights must sum to 1")
                for ((weight, child) in slice.children) leafShares(child, factor * weight, out)
            }
        }
        return out
    }

    @Test
    fun squarifiedSharesMatchEntrySizes() {
        val entries = listOf(
            DiskEntry("/tmp/a", "a", 500, true),
            DiskEntry("/tmp/b", "b", 300, true),
            DiskEntry("/tmp/c", "c", 150, false),
            DiskEntry("/tmp/d", "d", 50, false),
        )
        val slice = buildTreemapSlice(entries)
        val leaves = leafShares(slice)
        assertEquals(setOf("a", "b", "c", "d"), leaves.map { it.first.name }.toSet())
        val total = 1000f
        for ((item, share) in leaves) {
            val expected = item.size.toFloat() / total
            assertTrue(abs(share - expected) < 0.01f, "${item.name} share=$share expected=$expected")
        }
    }

    @Test
    fun aggregatesEntriesBeyondLeafLimit() {
        val entries = (0 until 100).map { index ->
            DiskEntry("/tmp/item-$index", "item-$index", 1000L - index, true)
        }
        val slice = buildTreemapSlice(entries, maxLeaves = 48)
        val leaves = leafShares(slice)
        assertEquals(48, leaves.size)
        assertTrue(leaves.any { it.first.aggregate && it.first.entry == null })
        val aggregate = leaves.first { it.first.aggregate }.first
        assertEquals("其他 53 项", aggregate.name)
        assertEquals(entries.drop(47).sumOf { it.size }, aggregate.size)
        assertEquals("item-0", leaves.first().first.name)
    }

    @Test
    fun handlesEmptyAndZeroSizedEntries() {
        val empty = listOf(DiskEntry("/tmp/empty", "empty", 0, true))
        assertEquals(TreemapSlice.Empty, buildTreemapSlice(empty))
        assertEquals(TreemapSlice.Empty, buildTreemapSlice(emptyList()))
        val single = buildTreemapSlice(listOf(DiskEntry("/tmp/one", "one", 42, false)))
        assertTrue(single is TreemapSlice.Leaf)
        assertEquals(42L, (single as TreemapSlice.Leaf).item.size)
    }
}
