package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.rememberScrollState
import cn.enaium.compencil.foundation.verticalScroll
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.material3.HorizontalDivider
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.LaunchedEffect
import cn.enaium.compencil.runtime.mutableStateOf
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
import cn.enaium.compencil.ui.width
import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.platform.cpuCount
import cn.enaium.lemon.platform.currentArch
import cn.enaium.lemon.platform.SystemMetricsSnapshot
import cn.enaium.lemon.platform.currentPlatform
import cn.enaium.lemon.platform.diskUsage
import cn.enaium.lemon.platform.sampleSystemMetrics
import cn.enaium.lemon.platform.homeDirectory
import cn.enaium.lemon.platform.tempDirectory
import cn.enaium.lemon.platform.userName
import cn.enaium.lemon.rules.LemonRules
import cn.enaium.lemon.util.formatBytes
import cn.enaium.lemon.util.getValue
import cn.enaium.lemon.util.quickDirectories
import cn.enaium.lemon.util.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun SystemInfoPage() {
    var metrics by remember { mutableStateOf<SystemMetricsSnapshot?>(null) }
    LaunchedEffect(Unit) {
        while (isActive) {
            metrics = runCatching { sampleSystemMetrics() }.getOrNull()
            delay(1000)
        }
    }
    val platform = remember { currentPlatform() }
    val arch = remember { currentArch() }
    val home = remember { homeDirectory() }
    val temp = remember { tempDirectory() }
    val user = remember { userName() }
    val cores = remember { cpuCount() }
    val disk = remember { diskUsage(home) }
    val liveDiskTotal = metrics?.diskTotalBytes ?: disk?.totalBytes
    val liveDiskFree = metrics?.diskFreeBytes ?: disk?.freeBytes
    val liveDiskUsed = metrics?.diskUsedBytes ?: disk?.usedBytes
    val cpuCoreHint = metrics?.let { snapshot ->
        val logical = snapshot.logicalCoreCount
        val physical = snapshot.physicalCoreCount
        val coreText = when {
            physical != null && logical != null -> "$physical 物理核 / $logical 逻辑核"
            logical != null -> "$logical 逻辑核"
            else -> "$cores 核"
        }
        coreText + if (snapshot.cpuUsagePercent != null) " · 实时" else " · 正在采样"
    } ?: "$cores 核 · 正在采样"
    val categories = remember { LemonRules.forPlatform(platform) }
    val dirs = remember { quickDirectories(home) }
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
                title = "系统信息",
                subtitle = "当前运行环境、清理规则库与技术栈",
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = HorizontalArrangement.spacedBy(12.dp)) {
                StatCard(
                    "运行平台",
                    platform.displayName,
                    "架构 $arch",
                    modifier = Modifier.weight(1f),
                )
                StatCard(
                    "CPU 使用率",
                    metrics?.cpuUsagePercent?.let { "${it.toInt()}%" } ?: "不可用",
                    cpuCoreHint,
                    accent = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f),
                )
                val memoryUsed = metrics?.memoryUsedBytes
                val memoryTotal = metrics?.memoryTotalBytes
                StatCard(
                    "内存",
                    memoryUsed?.let(::formatBytes) ?: memoryTotal?.let(::formatBytes) ?: "不可用",
                    when {
                        memoryUsed != null && memoryTotal != null -> "共 ${formatBytes(memoryTotal)}"
                        memoryTotal != null -> "总计 ${formatBytes(memoryTotal)} · 已用数据不可用"
                        else -> "当前平台未暴露内存接口"
                    },
                    accent = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f),
                )
                if (liveDiskTotal != null && liveDiskFree != null && liveDiskUsed != null) {
                    StatCard(
                        "磁盘空间",
                        formatBytes(liveDiskUsed) + " 已用",
                        "可用 ${formatBytes(liveDiskFree)} / 共 ${formatBytes(liveDiskTotal)}",
                        accent = LemonPositive,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    StatCard(
                        "磁盘空间",
                        "不可用",
                        "当前平台未暴露磁盘容量接口",
                        accent = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            InfoCard {
                Text("设备与目录", style = MaterialTheme.typography.titleMedium)
                HorizontalDivider()
                InfoRow("平台", platform.displayName)
                InfoRow("架构", arch)
                InfoRow("系统版本", metrics?.osVersion ?: unavailableMetric())
                InfoRow("内核版本", metrics?.kernelVersion ?: unavailableMetric())
                InfoRow("发行版", metrics?.distributionId ?: unavailableMetric())
                InfoRow("主机名", metrics?.hostName ?: unavailableMetric())
                InfoRow("运行时间", formatUptime(metrics?.uptimeSeconds))
                InfoRow("平均负载", formatLoadAverage(metrics))
                InfoRow("用户名", user)
                InfoRow("主目录", home)
                InfoRow("临时目录", temp)
                InfoRow(
                    "常用目录",
                    dirs.joinToString("  ·  ") { "${it.label}: ${FileOps.displayPath(it.path, home)}" },
                )
            }

            InfoCard {
                Text("硬件信息", style = MaterialTheme.typography.titleMedium)
                HorizontalDivider()
                InfoRow("CPU 型号", metrics?.cpuModel ?: unavailableMetric())
                InfoRow("CPU 厂商", metrics?.cpuVendor ?: unavailableMetric())
                InfoRow("CPU 主频", metrics?.cpuFrequencyMHz?.let { "$it MHz" } ?: unavailableMetric())
                InfoRow(
                    "核心数量",
                    metrics?.let { snapshot ->
                        val physical = snapshot.physicalCoreCount
                        val logical = snapshot.logicalCoreCount
                        when {
                            physical != null && logical != null -> "$physical 物理核 / $logical 逻辑核"
                            logical != null -> "$logical 逻辑核"
                            physical != null -> "$physical 物理核"
                            else -> unavailableMetric()
                        }
                    } ?: unavailableMetric(),
                )
                InfoRow("主板", joinNonBlank(metrics?.motherboardVendor, metrics?.motherboardName) ?: unavailableMetric())
                InfoRow("设备型号", joinNonBlank(metrics?.productVendor, metrics?.productName) ?: unavailableMetric())
            }

            InfoCard {
                Text("实时资源", style = MaterialTheme.typography.titleMedium)
                HorizontalDivider()
                InfoRow("CPU 使用率", metrics?.cpuUsagePercent?.let { "${it.toInt()}%" } ?: unavailableMetric())
                val memoryUsed = metrics?.memoryUsedBytes
                val memoryTotal = metrics?.memoryTotalBytes
                InfoRow(
                    "内存",
                    if (memoryUsed != null && memoryTotal != null) {
                        "${formatBytes(memoryUsed)} 已用 / ${formatBytes(memoryTotal)} 总计"
                    } else unavailableMetric(),
                )
                val swapUsed = metrics?.swapUsedBytes
                val swapTotal = metrics?.swapTotalBytes
                InfoRow(
                    "交换空间",
                    if (swapUsed != null && swapTotal != null) {
                        "${formatBytes(swapUsed)} 已用 / ${formatBytes(swapTotal)} 总计"
                    } else unavailableMetric(),
                )
                InfoRow("网络接收", metrics?.networkRxBytesPerSecond?.let { "${formatBytes(it)}/s" } ?: unavailableMetric())
                InfoRow("网络发送", metrics?.networkTxBytesPerSecond?.let { "${formatBytes(it)}/s" } ?: unavailableMetric())
                InfoRow("网络接口", formatNetworkInterfaces(metrics))
                InfoRow(
                    "磁盘卷",
                    metrics?.diskVolumes?.takeIf { it.isNotEmpty() }?.joinToString("；") { volume ->
                        val total = formatBytes(volume.totalBytes)
                        val free = formatBytes(volume.availableBytes)
                        "${volume.mountPoint.ifBlank { volume.name }} [$total，可用 $free]"
                    } ?: unavailableMetric(),
                )
                InfoRow("温度", metrics?.temperatureCelsius?.let { "${it.toInt()} °C" } ?: unavailableMetric())
                InfoRow("温度传感器", formatTemperatureSensors(metrics))
            }

            InfoCard {
                Text("清理规则库", style = MaterialTheme.typography.titleMedium)
                HorizontalDivider()
                InfoRow("规则版本", LemonRules.RULE_VERSION)
                InfoRow("规则概览", "${categories.size} 个分类 · $itemCount 个清理项 · $actionCount 个动作 · $pathCount 个路径规则")
                for (category in categories) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalArrangement = VerticalArrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Center,
                        ) {
                            Text(
                                category.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${category.items.size} 项", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            category.items.joinToString("、") { it.title },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            InfoCard {
                Text("技术栈", style = MaterialTheme.typography.titleMedium)
                HorizontalDivider()
                InfoRow("语言与构建", "Kotlin 2.5.0 · Kotlin Multiplatform 纯 Native · Gradle 9.9.4")
                InfoRow("界面框架", "Compencil 0.1.1（Material 3）")
                InfoRow("文件处理", "FileKit 0.17.1（filekit-core）")
                InfoRow("系统信息", "sysinfo-kmp 1.0.2-fixed.0.40.5（Rust sysinfo）")
                InfoRow("目标平台", "macosArm64 · linuxArm64 · linuxX64 · mingwX64")
                InfoRow("开源协议", "移植自 Tencent Lemon Cleaner（GPLv3）")
            }
        }
    }
}

private fun unavailableMetric(): String = "不可用（当前平台未提供）"

private fun joinNonBlank(vararg values: String?): String? =
    values.mapNotNull { it?.trim()?.takeIf { value -> value.isNotEmpty() } }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(" ")

private fun formatUptime(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return unavailableMetric()
    val days = seconds / 86400L
    val hours = (seconds % 86400L) / 3600L
    val minutes = (seconds % 3600L) / 60L
    return when {
        days > 0L -> "${days}天 ${hours}小时 ${minutes}分钟"
        hours > 0L -> "${hours}小时 ${minutes}分钟"
        else -> "${minutes}分钟"
    }
}

private fun formatLoadAverage(metrics: SystemMetricsSnapshot?): String {
    val one = metrics?.loadAverageOne
    val five = metrics?.loadAverageFive
    val fifteen = metrics?.loadAverageFifteen
    if (one == null && five == null && fifteen == null) return unavailableMetric()
    fun format(value: Double?): String = value?.let { ((it * 10.0).toLong() / 10.0).toString() } ?: "-"
    return "${format(one)} / ${format(five)} / ${format(fifteen)}（1/5/15 分钟）"
}

private fun formatNetworkInterfaces(metrics: SystemMetricsSnapshot?): String {
    val interfaces = metrics?.networkInterfaces.orEmpty().filter { it.name.isNotBlank() }.take(6)
    if (interfaces.isEmpty()) return unavailableMetric()
    return interfaces.joinToString("；") { iface ->
        val addresses = iface.ipAddresses.filter { it.isNotBlank() }
        if (addresses.isNotEmpty()) "${iface.name} (${addresses.joinToString(",")})" else iface.name
    }
}

private fun formatTemperatureSensors(metrics: SystemMetricsSnapshot?): String {
    val sensors = metrics?.temperatureSensors.orEmpty()
        .filter { it.temperatureCelsius != null }
        .take(6)
    if (sensors.isEmpty()) return unavailableMetric()
    return sensors.joinToString("；") { sensor ->
        val label = sensor.label.ifBlank { sensor.id ?: "传感器" }
        "$label ${sensor.temperatureCelsius!!.toInt()} °C"
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Center,
        horizontalArrangement = HorizontalArrangement.spacedBy(12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(120.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}
