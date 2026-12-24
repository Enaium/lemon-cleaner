package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.LazyColumn
import cn.enaium.compencil.foundation.LazyListScope
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.Insets
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.AlertDialog
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.ButtonDefaults
import cn.enaium.compencil.material3.LinearProgressIndicator
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedTextField
import cn.enaium.compencil.material3.Surface
import cn.enaium.compencil.material3.TextButton
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.SemanticsRole
import cn.enaium.compencil.ui.Spacer
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.background
import cn.enaium.compencil.ui.clickable
import cn.enaium.compencil.ui.clip
import cn.enaium.compencil.ui.clipToBounds
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.height
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.size
import cn.enaium.compencil.ui.semantics
import cn.enaium.compencil.ui.weight
import cn.enaium.compencil.ui.width
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.util.formatPercent
import cn.enaium.lemon.ui.compencil.FileSearchLine
import cn.enaium.lemon.util.middleEllipsis
import cn.enaium.compencil.graphics.CircleShape
import cn.enaium.compencil.graphics.RoundedCornerShape

@Composable
fun PageHeader(
    title: String,
    subtitle: String,
    actions: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Center,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        Row(
            horizontalArrangement = HorizontalArrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Center,
        ) {
            actions()
        }
    }
}

/**
 * Page layout with a fixed title/actions area above a clipped, scrollable list.
 * Keeping the header outside the lazy list prevents scrolled items from drawing
 * over (or behind) the page title on every page that scans into a long result list.
 */
@Composable
fun PageScaffold(
    title: String,
    subtitle: String,
    actions: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, top = 18.dp, end = 24.dp, bottom = 18.dp),
    ) {
        PageHeader(title = title, subtitle = subtitle, actions = actions)
        Spacer(Modifier.height(12.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
            content = content,
        )
    }
}

@Composable
fun LemonCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)) {
        content()
    }
}

@Composable
fun InfoCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    LemonCard(
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
fun StatCard(
    label: String,
    value: String,
    hint: String? = null,
    accent: Color = LemonAccent,
    modifier: Modifier = Modifier,
) {
    LemonCard(
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = VerticalArrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.Center) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent)) {}
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            if (hint != null) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun Tag(text: String, container: Color, content: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(container)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = content)
    }
}

@Composable
fun TaskProgressPanel(
    title: String,
    progress: ProgressState,
    home: String,
    onCancel: (() -> Unit)? = null,
) {
    LemonCard(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Center) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (progress.label.isNotEmpty()) {
                        Text(
                            progress.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (progress.progress != null) {
                    Text(
                        formatPercent(progress.progress),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (onCancel != null) {
                    TextButton(onClick = onCancel) { Text("停止") }
                }
            }
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                progress = progress.progress,
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            if (progress.detail.isNotEmpty()) {
                Text(
                    progress.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (progress.path.isNotEmpty()) {
                CurrentScanFile(path = progress.path, home = home)
            }
        }
    }
}

@Composable
private fun CurrentScanFile(path: String, home: String) {
    val fallback = FileOps.displayPath(path, home)
    val name = FileOps.basename(path).ifEmpty { fallback }
    val parent = FileOps.dirname(path)
    val parentDisplay = if (parent.isNotEmpty() && parent != path) FileOps.displayPath(parent, home) else ""
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Center,
            horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
        ) {
            CachedIcon(
                image = AppIcons.FileSearchLine,
                size = 18.dp,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(1.dp)) {
                Text(
                    "当前扫描到的文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    middleEllipsis(name, 72),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                if (parentDisplay.isNotEmpty()) {
                    Text(
                        middleEllipsis(parentDisplay, 72),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

enum class BannerTone { Info, Success, Error }

@Composable
fun Banner(message: String, detail: String? = null, tone: BannerTone = BannerTone.Info) {
    val scheme = MaterialTheme.colorScheme
    val container = when (tone) {
        BannerTone.Info -> scheme.primaryContainer
        BannerTone.Success -> scheme.secondaryContainer
        BannerTone.Error -> scheme.errorContainer
    }
    val content = when (tone) {
        BannerTone.Info -> scheme.onPrimaryContainer
        BannerTone.Success -> scheme.onSecondaryContainer
        BannerTone.Error -> scheme.onErrorContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = VerticalArrangement.spacedBy(4.dp),
        ) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = content)
            if (!detail.isNullOrBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = content)
            }
        }
    }
}

@Composable
fun EmptyPanel(title: String, subtitle: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = VerticalArrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(18.dp).clip(CircleShape).background(LemonAccent)) {}
            }
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun LabeledPathField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = label,
        singleLine = true,
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String = "取消",
    danger: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            if (danger) {
                Button(elevation = 0.dp, 
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(confirmLabel)
                }
            } else {
                Button(elevation = 0.dp, onClick = onConfirm) { Text(confirmLabel) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

@Composable
fun SelectableRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .semantics {
                role = SemanticsRole.Checkbox
                this.label = label
                this.checked = checked
                disabled = !enabled
                onClick = { if (enabled) onCheckedChange(!checked) }
            },
        verticalAlignment = Alignment.Center,
    ) {
        content()
    }
}
