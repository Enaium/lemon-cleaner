package cn.enaium.lemon.ui

import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.Dp
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.graphics.RoundedCornerShape
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.Shapes
import cn.enaium.compencil.material3.lightColorScheme
import cn.enaium.compencil.runtime.Composable

val LemonColorScheme = lightColorScheme(
    primary = Color.parse("#B07A00"),
    onPrimary = Color.White,
    primaryContainer = Color.parse("#FFF0BF"),
    onPrimaryContainer = Color.parse("#352600"),
    secondary = Color.parse("#2E7D32"),
    onSecondary = Color.White,
    secondaryContainer = Color.parse("#D9F2DA"),
    onSecondaryContainer = Color.parse("#0C3B12"),
    tertiary = Color.parse("#006874"),
    onTertiary = Color.White,
    tertiaryContainer = Color.parse("#97F0FF"),
    onTertiaryContainer = Color.parse("#001F24"),
    error = Color.parse("#BA1A1A"),
    onError = Color.White,
    errorContainer = Color.parse("#FFDAD6"),
    onErrorContainer = Color.parse("#410002"),
    background = Color.parse("#FFFCF3"),
    onBackground = Color.parse("#211C10"),
    surface = Color.parse("#FFFCF3"),
    onSurface = Color.parse("#211C10"),
    surfaceVariant = Color.parse("#EFE6D0"),
    onSurfaceVariant = Color.parse("#5B5546"),
    surfaceContainer = Color.parse("#F8EFDC"),
    surfaceContainerHigh = Color.parse("#F2E8D2"),
    outline = Color.parse("#8C8473"),
    outlineVariant = Color.parse("#D8D0BC"),
    inverseSurface = Color.parse("#373025"),
    inverseOnSurface = Color.parse("#FDF3E2"),
    inversePrimary = Color.parse("#F5C400"),
    scrim = Color.Black,
)

val LemonAccent = Color.parse("#D99A00")
val LemonPositive = Color.parse("#2E7D32")

@Composable
fun LemonTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LemonColorScheme,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(6.dp),
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp),
            large = RoundedCornerShape(16.dp),
            extraLarge = RoundedCornerShape(24.dp),
        ),
        content = content,
    )
}
