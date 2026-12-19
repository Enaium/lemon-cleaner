package cn.enaium.lemon.ui

import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.graphics.RoundedCornerShape
import cn.enaium.compencil.graphics.text.FontWeight
import cn.enaium.compencil.graphics.text.TextStyle
import cn.enaium.compencil.graphics.text.sp
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.SemanticsRole
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.background
import cn.enaium.compencil.ui.clickable
import cn.enaium.compencil.ui.clip
import cn.enaium.compencil.ui.fillMaxHeight
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.semantics
import cn.enaium.compencil.ui.weight
import cn.enaium.lemon.engine.DiskEntry
import cn.enaium.lemon.util.formatBytes

data class TreemapItem(
    val entry: DiskEntry?,
    val name: String,
    val size: Long,
    val color: Color,
    val aggregate: Boolean = false,
)

sealed interface TreemapSlice {
    data object Empty : TreemapSlice
    data class Leaf(val item: TreemapItem) : TreemapSlice
    data class RowSlice(val children: List<Pair<Float, TreemapSlice>>) : TreemapSlice
    data class ColumnSlice(val children: List<Pair<Float, TreemapSlice>>) : TreemapSlice
}

private data class WeightedItem(val item: TreemapItem, val weight: Double)

private val treemapPalette = listOf(
    Color.parse("#FCE6A6"),
    Color.parse("#BFE8CE"),
    Color.parse("#C5DFF7"),
    Color.parse("#F8D1BF"),
    Color.parse("#DFD1F5"),
    Color.parse("#C9EAE5"),
    Color.parse("#F4DAB0"),
    Color.parse("#D6E4BF"),
)

/**
 * Builds a squarified treemap slice tree. Weights are normalized to the parent
 * slice, so the rendered layout fills any container width while keeping areas
 * proportional to entry sizes.
 */
fun buildTreemapSlice(entries: List<DiskEntry>, maxLeaves: Int = 48): TreemapSlice {
    val positive = entries.filter { it.size > 0L }.sortedByDescending { it.size }
    if (positive.isEmpty() || maxLeaves <= 0) return TreemapSlice.Empty
    val weighted = ArrayList<WeightedItem>()
    val limit = maxLeaves.coerceAtLeast(1)
    if (positive.size > limit) {
        val shownCount = (limit - 1).coerceAtLeast(0)
        for (index in 0 until shownCount) {
            val entry = positive[index]
            weighted.add(
                WeightedItem(
                    TreemapItem(
                        entry = entry,
                        name = entry.name,
                        size = entry.size,
                        color = treemapPalette[index % treemapPalette.size],
                    ),
                    entry.size.toDouble(),
                ),
            )
        }
        val rest = positive.drop(shownCount)
        val restSize = rest.sumOf { it.size }
        if (restSize > 0L) {
            weighted.add(
                WeightedItem(
                    TreemapItem(
                        entry = null,
                        name = "其他 ${rest.size} 项",
                        size = restSize,
                        color = Color.parse("#E5E5E5"),
                        aggregate = true,
                    ),
                    restSize.toDouble(),
                ),
            )
        }
    } else {
        for ((index, entry) in positive.withIndex()) {
            weighted.add(
                WeightedItem(
                    TreemapItem(
                        entry = entry,
                        name = entry.name,
                        size = entry.size,
                        color = treemapPalette[index % treemapPalette.size],
                    ),
                    entry.size.toDouble(),
                ),
            )
        }
    }
    if (weighted.isEmpty()) return TreemapSlice.Empty
    return layoutSlice(weighted, 568f, 280f)
}

private fun worstAspectRatio(areas: List<Double>, totalArea: Double, side: Float): Double {
    if (totalArea <= 0.0 || side <= 0f) return Double.MAX_VALUE
    val thickness = totalArea / side
    if (thickness <= 0.0) return Double.MAX_VALUE
    var worst = 0.0
    for (area in areas) {
        if (area <= 0.0) continue
        val length = area / thickness
        if (length <= 0.0) continue
        val ratio = maxOf(length / thickness, thickness / length)
        if (ratio > worst) worst = ratio
    }
    return worst
}

private fun layoutSlice(items: List<WeightedItem>, width: Float, height: Float): TreemapSlice {
    if (items.isEmpty()) return TreemapSlice.Empty
    if (items.size == 1) return TreemapSlice.Leaf(items[0].item)
    if (width <= 0f || height <= 0f) return TreemapSlice.Leaf(items[0].item)
    val totalWeight = items.sumOf { it.weight }
    if (totalWeight <= 0.0) return TreemapSlice.Empty
    val totalArea = width.toDouble() * height.toDouble()
    val areas = items.map { it.weight / totalWeight * totalArea }
    val shortSide = minOf(width, height)

    val rowItems = ArrayList<WeightedItem>()
    val rowAreas = ArrayList<Double>()
    var rowArea = 0.0
    var bestRatio = Double.MAX_VALUE
    var index = 0
    while (index < items.size) {
        val area = areas[index]
        val candidateAreas = ArrayList<Double>(rowAreas.size + 1)
        candidateAreas.addAll(rowAreas)
        candidateAreas.add(area)
        val candidateSum = rowArea + area
        val ratio = worstAspectRatio(candidateAreas, candidateSum, shortSide)
        if (rowItems.isEmpty() || ratio <= bestRatio) {
            rowItems.add(items[index])
            rowAreas.add(area)
            rowArea = candidateSum
            bestRatio = ratio
            index++
        } else {
            break
        }
    }
    val remaining = if (index < items.size) items.subList(index, items.size) else emptyList()
    val rowFractions = rowAreas.map { (it / rowArea).toFloat().coerceAtLeast(0.00001f) }

    if (width >= height) {
        val columnWidth = (rowArea / height).toFloat().coerceIn(0.00001f, width)
        val column = TreemapSlice.ColumnSlice(
            rowItems.mapIndexed { i, item -> rowFractions[i] to TreemapSlice.Leaf(item.item) },
        )
        if (remaining.isEmpty()) return column
        val columnShare = (columnWidth / width).coerceIn(0.00001f, 0.99999f)
        val rest = layoutSlice(remaining, (width - columnWidth).coerceAtLeast(1f), height)
        return TreemapSlice.RowSlice(
            listOf(
                columnShare to column,
                (1f - columnShare) to rest,
            ),
        )
    } else {
        val rowHeight = (rowArea / width).toFloat().coerceIn(0.00001f, height)
        val row = TreemapSlice.RowSlice(
            rowItems.mapIndexed { i, item -> rowFractions[i] to TreemapSlice.Leaf(item.item) },
        )
        if (remaining.isEmpty()) return row
        val rowShare = (rowHeight / height).coerceIn(0.00001f, 0.99999f)
        val rest = layoutSlice(remaining, width, (height - rowHeight).coerceAtLeast(1f))
        return TreemapSlice.ColumnSlice(
            listOf(
                rowShare to row,
                (1f - rowShare) to rest,
            ),
        )
    }
}

@Composable
fun DiskTreemap(
    slice: TreemapSlice,
    onOpenDirectory: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        TreemapSliceView(
            slice = slice,
            share = 1f,
            onOpenDirectory = onOpenDirectory,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun TreemapSliceView(
    slice: TreemapSlice,
    share: Float,
    onOpenDirectory: (String) -> Unit,
    modifier: Modifier,
) {
    when (slice) {
        TreemapSlice.Empty -> Box(modifier = modifier) {}
        is TreemapSlice.Leaf -> {
            val item = slice.item
            val entry = item.entry
            val canOpen = entry?.isDirectory == true
            var cell = modifier
                .padding(1.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(item.color)
            if (canOpen && entry != null) {
                cell = cell
                    .clickable { onOpenDirectory(entry.path) }
                    .semantics {
                        role = SemanticsRole.Button
                        label = "打开目录 ${item.name}"
                        onClick = { onOpenDirectory(entry.path) }
                    }
            }
            Box(
                modifier = cell.padding(5.dp),
                contentAlignment = Alignment.TopStart,
            ) {
                if (share >= 0.012f) {
                    Column(verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                        Text(
                            item.name,
                            style = TextStyle(
                                fontSize = if (share >= 0.06f) 13.sp else 11.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = if (share >= 0.06f) 16.sp else 13.sp,
                            ),
                            color = Color.parse("#20242B"),
                            maxLines = 2,
                        )
                        if (share >= 0.045f) {
                            val suffix = if (canOpen) " · 点击进入" else ""
                            Text(
                                formatBytes(item.size) + suffix,
                                style = TextStyle(fontSize = 10.sp),
                                color = Color.parse("#4D5258"),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        is TreemapSlice.RowSlice -> {
            Row(
                modifier = modifier,
                horizontalArrangement = HorizontalArrangement.Start,
            ) {
                for ((weight, child) in slice.children) {
                    val safeWeight = weight.coerceAtLeast(0.00001f)
                    TreemapSliceView(
                        slice = child,
                        share = share * safeWeight,
                        onOpenDirectory = onOpenDirectory,
                        modifier = Modifier.weight(safeWeight).fillMaxHeight(),
                    )
                }
            }
        }
        is TreemapSlice.ColumnSlice -> {
            Column(
                modifier = modifier,
                verticalArrangement = VerticalArrangement.Top,
            ) {
                for ((weight, child) in slice.children) {
                    val safeWeight = weight.coerceAtLeast(0.00001f)
                    TreemapSliceView(
                        slice = child,
                        share = share * safeWeight,
                        onOpenDirectory = onOpenDirectory,
                        modifier = Modifier.weight(safeWeight).fillMaxWidth(),
                    )
                }
            }
        }
    }
}
