package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.rememberScrollState
import cn.enaium.compencil.foundation.verticalScroll
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.HorizontalDivider
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.weight
import cn.enaium.lemon.platform.currentPlatform
import cn.enaium.lemon.rules.LemonRules

@Composable
fun RulesPage() {
    val platform = remember { currentPlatform() }
    val categories = remember { LemonRules.forPlatform(platform) }
    val itemCount = categories.sumOf { it.items.size }
    val actionCount = categories.sumOf { category -> category.items.sumOf { it.actions.size } }
    val pathCount = categories.sumOf { category -> category.items.sumOf { item -> item.actions.sumOf { it.paths.size } } }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(28.dp),
            verticalArrangement = VerticalArrangement.spacedBy(16.dp),
        ) {
            PageHeader(
                title = "清理规则",
                subtitle = "${platform.displayName} · 内置规则库总览",
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                StatCard("规则版本", LemonRules.RULE_VERSION, "本地 Kotlin DSL 规则", modifier = Modifier.weight(1f))
                StatCard(
                    "规则规模",
                    "$itemCount 项",
                    "${categories.size} 个分类 · $actionCount 个动作 · $pathCount 个路径",
                    accent = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f),
                )
            }

            for (category in categories) {
                InfoCard {
                    Text("${category.title} · ${category.items.size} 项", style = MaterialTheme.typography.titleMedium)
                    if (category.tips.isNotEmpty()) {
                        Text(
                            category.tips,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider()
                    for (item in category.items) {
                        Column(verticalArrangement = VerticalArrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f),
                                )
                                Tag(
                                    if (item.recommend) "默认选中" else "手动勾选",
                                    if (item.recommend) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    if (item.recommend) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (item.tips.isNotEmpty()) {
                                Text(
                                    item.tips,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            for (action in item.actions) {
                                val label = action.title ?: item.title
                                Text(
                                    "• $label：" + action.paths.joinToString("、") { it.pattern },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
