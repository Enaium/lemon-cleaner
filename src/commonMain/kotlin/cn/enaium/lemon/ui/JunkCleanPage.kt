package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.LazyColumn
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Insets
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.Button
import cn.enaium.compencil.material3.Checkbox
import cn.enaium.compencil.material3.HorizontalDivider
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedButton
import cn.enaium.compencil.material3.TextButton
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.clickable
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.Spacer
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.weight
import cn.enaium.compencil.ui.width
import cn.enaium.lemon.engine.ActionScanResult
import cn.enaium.lemon.engine.ItemScanResult
import cn.enaium.lemon.engine.JunkEngine
import cn.enaium.lemon.engine.JunkScanReport
import cn.enaium.lemon.util.formatBytes

@Composable
fun JunkCleanPage(engine: JunkEngine, controller: JunkController) {
    val state = controller.state.value
    val report = state.report
    val selectedItems = report?.allItems?.filter { it.itemId in state.selected }.orEmpty()
    val selectedTargets = controller.selectedTargets()
    val selectedSize = selectedItems.sumOf { it.size }
    val allIds = report?.allItems?.map { it.itemId }?.toSet().orEmpty()
    val allSelected = allIds.isNotEmpty() && state.selected.containsAll(allIds)
    val recommendedIds = report?.allItems?.filter { it.recommend }?.map { it.itemId }?.toSet().orEmpty()
    val recommendedSelected = recommendedIds.isNotEmpty() && state.selected.containsAll(recommendedIds)
    val busy = state.scanning || state.cleaning

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = VerticalArrangement.spacedBy(12.dp),
            contentPadding = Insets(bottom = 24.dp),
        ) {
            item(key = "header") {
                PageHeader(
                    title = "一键清理",
                    subtitle = "${engine.platform.displayName} · 扫描并清理系统、应用与上网垃圾",
                    actions = {
                        when {
                            state.scanning -> OutlinedButton(onClick = { controller.cancelScan() }) { Text("停止扫描") }
                            state.cleaning -> OutlinedButton(onClick = { controller.cancelClean() }) { Text("停止清理") }
                            else -> Button(elevation = 0.dp, onClick = { controller.scan() }) { Text(if (report == null) "开始扫描" else "重新扫描") }
                        }
                    },
                )
            }

            if (state.scanning) {
                item(key = "scan-progress") {
                    TaskProgressPanel(
                        title = "正在扫描垃圾文件",
                        progress = state.scanProgress,
                        home = engine.home,
                        onCancel = { controller.cancelScan() },
                    )
                }
            }
            if (state.cleaning) {
                item(key = "clean-progress") {
                    TaskProgressPanel(
                        title = "正在清理垃圾文件",
                        progress = state.cleanProgress,
                        home = engine.home,
                        onCancel = { controller.cancelClean() },
                    )
                }
            }

            state.error?.let { message ->
                item(key = "error") { Banner("操作失败", message, BannerTone.Error) }
            }
            state.info?.let { message ->
                item(key = "info") { Banner(message, "扫描结果已保留，可随时继续查看或重新扫描。", BannerTone.Info) }
            }
            state.lastClean?.let { cleanReport ->
                val failureDetail = if (cleanReport.failures.isEmpty()) {
                    "所有选中的项目均已删除。"
                } else {
                    "成功 ${cleanReport.removedCount} 项，失败或跳过 ${cleanReport.failures.size} 项：\n" +
                        cleanReport.failures.take(3).joinToString("\n") { "· ${it.path}（${it.reason}）" }
                }
                item(key = "last-clean") {
                    Banner(
                        "已清理 ${cleanReport.removedCount} 项，释放 ${formatBytes(cleanReport.freedBytes)}",
                        failureDetail,
                        if (cleanReport.failures.isEmpty()) BannerTone.Success else BannerTone.Info,
                    )
                }
            }

            if (report == null && !busy) {
                item(key = "hero") {
                    InfoCard {
                        Text("腾讯柠檬清理 · Kotlin Multiplatform 原生移植", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "基于移植自 Lemon Cleaner 的规则引擎，覆盖系统缓存、应用残留、开发工具与浏览器缓存；扫描在后台进行，切换到其他功能或收起面板不会丢失进度。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        HorizontalDivider()
                        Text("• 规则版本 ${cn.enaium.lemon.rules.LemonRules.RULE_VERSION}", style = MaterialTheme.typography.bodyMedium)
                        Text("• 支持 macOS arm64、Linux arm64/x64 与 Windows x64", style = MaterialTheme.typography.bodyMedium)
                        Text("• 扫描结果默认不勾选任何项目，避免误删重要文件", style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = HorizontalArrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { controller.scan() }) { Text("立即扫描") }
                        }
                    }
                }
            }

            if (report != null) {
                item(key = "stats") {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                        StatCard(
                            label = "已选项目",
                            value = "${selectedItems.size} 项",
                            hint = "共发现 ${report.allItems.size} 项可清理内容",
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            label = "可释放空间",
                            value = formatBytes(selectedSize),
                            hint = "扫描到 ${formatBytes(report.totalSize)} · ${report.targetCount} 个目标",
                            accent = LemonPositive,
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            label = "规则分类",
                            value = "${engine.categories.size} 类",
                            hint = "点击条目下方“详情”查看清理位置",
                            accent = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                item(key = "actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Center,
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (report.isEmpty) "扫描完成，未发现可清理的垃圾" else "默认未勾选任何项目，请确认后再清理",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (!busy && report.allItems.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    if (recommendedSelected) controller.clearSelection() else controller.selectRecommended()
                                },
                                enabled = recommendedIds.isNotEmpty(),
                            ) { Text(if (recommendedSelected) "取消推荐" else "仅选推荐") }
                            TextButton(
                                onClick = { if (allSelected) controller.clearSelection() else controller.selectAll() },
                                enabled = allIds.isNotEmpty(),
                            ) { Text(if (allSelected) "取消全选" else "全选") }
                        }
                        Button(elevation = 0.dp, 
                            onClick = { controller.requestClean() },
                            enabled = selectedSize > 0L && !busy,
                        ) { Text("清理选中 (${formatBytes(selectedSize)})") }
                    }
                }
                if (report.isEmpty) {
                    item(key = "empty") {
                        EmptyPanel("没有发现可清理的垃圾", "当前平台的规则库没有匹配到缓存、日志或残留文件。")
                    }
                } else {
                    for (category in report.categories) {
                        item(key = "cat-${category.id}") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.Center,
                            ) {
                                Text(
                                    category.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    category.tips,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    formatBytes(category.size),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        items(category.items, key = { item -> "item-${item.itemId}" }) { item ->
                            JunkItemCard(
                                item = item,
                                home = engine.home,
                                checked = item.itemId in state.selected,
                                enabled = !busy,
                                expanded = item.itemId in state.expanded,
                                onCheckedChange = { checked -> controller.setItemSelected(item.itemId, checked) },
                                onToggleExpand = { controller.toggleExpanded(item.itemId) },
                            )
                        }
                    }
                }
            }
        }

        if (state.showConfirm) {
            ConfirmDialog(
                title = "确认清理",
                message = "将选中的 ${selectedTargets.size} 个目标移入系统废纸篓（约 ${formatBytes(selectedSize)}）。\n所有目标都已通过安全白名单校验，是否继续？",
                confirmLabel = "清理",
                onConfirm = { controller.confirmClean() },
                onDismiss = { controller.dismissConfirm() },
            )
        }
    }
}

@Composable
private fun JunkItemCard(
    item: ItemScanResult,
    home: String,
    checked: Boolean,
    enabled: Boolean,
    expanded: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onToggleExpand: () -> Unit,
) {
    LemonCard(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = VerticalArrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Center,
                horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onCheckedChange(it) },
                    enabled = enabled,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.Center, horizontalArrangement = HorizontalArrangement.spacedBy(8.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        if (item.recommend) {
                            Tag("推荐", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                        } else {
                            Tag("谨慎清理", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                    if (item.tips.isNotEmpty()) {
                        Text(
                            item.tips,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
                Column(
                    verticalArrangement = VerticalArrangement.spacedBy(2.dp),
                    horizontalAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        formatBytes(item.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (item.size > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (expanded) "收起" else "详情",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(enabled = true) { onToggleExpand() },
                    )
                }
            }
            if (expanded) {
                HorizontalDivider()
                for ((index, action) in item.actions.withIndex()) {
                    ActionDetailRow(action, home)
                    if (index != item.actions.lastIndex) HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ActionDetailRow(action: ActionScanResult, home: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.TopStart,
        horizontalArrangement = HorizontalArrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(2.dp)) {
            Text(action.title, style = MaterialTheme.typography.bodyMedium)
            for (target in action.targets.take(3)) {
                val display = home.takeIf { target.path.startsWith(it) }
                    ?.let { "~" + target.path.removePrefix(it) }
                    ?: target.path
                Text(
                    display,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (action.targets.size > 3) {
                Text(
                    "… 共 ${action.targets.size} 个目标",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(formatBytes(action.size), style = MaterialTheme.typography.bodySmall)
    }
}
