package cn.enaium.lemon.ui

import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.Dp
import cn.enaium.compencil.geometry.Matrix
import cn.enaium.compencil.graphics.Brush
import cn.enaium.compencil.graphics.DisplayListBuilder
import cn.enaium.compencil.graphics.FilterQuality
import cn.enaium.compencil.graphics.ImageBitmap
import cn.enaium.compencil.graphics.ImageVector
import cn.enaium.compencil.graphics.Path
import cn.enaium.compencil.graphics.PathFillType
import cn.enaium.compencil.graphics.Stroke
import cn.enaium.compencil.graphics.VectorGroup
import cn.enaium.compencil.graphics.VectorNode
import cn.enaium.compencil.graphics.VectorPath
import cn.enaium.compencil.graphics.strokeOutline
import cn.enaium.compencil.graphics.transformed
import cn.enaium.compencil.graphics.trimPath
import cn.enaium.compencil.renderer.SoftwareRenderer
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.ui.Image
import cn.enaium.compencil.ui.LocalDensity
import cn.enaium.compencil.ui.Modifier

private data class IconCacheKey(val image: ImageVector, val sizePx: Int, val tint: ULong)

private val iconCache = HashMap<IconCacheKey, ImageBitmap>()

/**
 * Rasterizes a single-tint vector icon once per pixel size and tint.
 * Drawing the cached bitmap keeps software-rendered windows responsive even for
 * large vector artwork such as the home logo.
 */
@Composable
fun CachedIcon(
    image: ImageVector,
    size: Dp,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val density = LocalDensity.current
    val sizePx = with(density) { size.roundToPx() }.coerceAtLeast(1)
    val bitmap = remember(image, sizePx, tint.value) {
        iconCache.getOrPut(IconCacheKey(image, sizePx, tint.value)) {
            rasterizeIcon(image, sizePx, tint)
        }
    }
    Image(
        image = bitmap,
        contentDescription = contentDescription,
        modifier = modifier,
        filterQuality = FilterQuality.None,
    )
}

private fun rasterizeIcon(image: ImageVector, sizePx: Int, tint: Color): ImageBitmap {
    val builder = DisplayListBuilder()
    val matrix = Matrix.scale(
        sizePx / image.viewportWidth,
        sizePx / image.viewportHeight,
    )
    drawVectorGroup(image.root, matrix, 1f, builder)
    val renderer = SoftwareRenderer(sizePx, sizePx, Color.Transparent)
    renderer.render(builder.build())
    val source = renderer.pixels
    val pixels = IntArray(source.size) { index ->
        val coverage = (source[index] ushr 24) and 0xFF
        if (coverage == 0) {
            0
        } else {
            val alpha = coverage * tint.alpha / 255
            (alpha shl 24) or (tint.red shl 16) or (tint.green shl 8) or tint.blue
        }
    }
    return ImageBitmap(sizePx, sizePx, pixels)
}

private fun drawVectorGroup(
    group: VectorGroup,
    parent: Matrix,
    parentAlpha: Float,
    builder: DisplayListBuilder,
) {
    val groupMatrix = Matrix.translation(group.translationX, group.translationY) *
        Matrix.translation(group.pivotX, group.pivotY) *
        Matrix.rotation(group.rotation) *
        Matrix.scale(group.scaleX, group.scaleY) *
        Matrix.translation(-group.pivotX, -group.pivotY)
    val matrix = parent * groupMatrix
    val alpha = parentAlpha * group.alpha
    if (alpha <= 0f) return
    for (child in group.children) {
        when (child) {
            is VectorGroup -> drawVectorGroup(child, matrix, alpha, builder)
            is VectorPath -> drawVectorPath(child, matrix, alpha, builder)
        }
    }
}

private fun drawVectorPath(
    vectorPath: VectorPath,
    matrix: Matrix,
    alpha: Float,
    builder: DisplayListBuilder,
) {
    var path = Path().apply {
        fillType = vectorPath.pathFillType
        addPathNodes(vectorPath.pathData)
    }
    if (vectorPath.trimPathStart != 0f || vectorPath.trimPathEnd != 1f || vectorPath.trimPathOffset != 0f) {
        path = path.trimPath(vectorPath.trimPathStart, vectorPath.trimPathEnd, vectorPath.trimPathOffset)
    }
    if (vectorPath.fill != null) {
        builder.drawPath(
            path.transformed(matrix),
            Brush.Solid(Color.White),
            alpha * vectorPath.fillAlpha,
            vectorPath.pathFillType,
        )
    }
    if (vectorPath.stroke != null && vectorPath.strokeLineWidth > 0f) {
        val stroke = Stroke(
            width = vectorPath.strokeLineWidth,
            miter = vectorPath.strokeLineMiter,
            cap = vectorPath.strokeLineCap,
            join = vectorPath.strokeLineJoin,
        )
        val outline = path.strokeOutline(stroke)
        builder.drawPath(
            outline.transformed(matrix),
            Brush.Solid(Color.White),
            alpha * vectorPath.strokeAlpha,
            PathFillType.NonZero,
        )
    }
}
