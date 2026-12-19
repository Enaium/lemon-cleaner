package cn.enaium.lemon.platform

import cn.enaium.sysinfo.Component
import cn.enaium.sysinfo.Components
import cn.enaium.sysinfo.Disk
import cn.enaium.sysinfo.Disks
import cn.enaium.sysinfo.Motherboard
import cn.enaium.sysinfo.MotherboardInfo
import cn.enaium.sysinfo.NetworkInterface
import cn.enaium.sysinfo.Networks
import cn.enaium.sysinfo.Product
import cn.enaium.sysinfo.ProductInfo
import cn.enaium.sysinfo.System as SysInfoSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeMark
import kotlin.time.TimeSource

data class DiskVolumeInfo(
    val name: String,
    val mountPoint: String,
    val fileSystem: String,
    val totalBytes: Long,
    val availableBytes: Long,
    val removable: Boolean,
    val readOnly: Boolean,
)

data class NetworkInterfaceInfo(
    val name: String,
    val macAddress: String,
    val mtuBytes: Int,
    val ipAddresses: List<String>,
    val state: String,
)

data class TemperatureSensorInfo(
    val label: String,
    val id: String?,
    val temperatureCelsius: Double?,
    val maxCelsius: Double?,
    val criticalCelsius: Double?,
)

/**
 * A point-in-time view of host resources produced by sysinfo-kmp.
 * Values that the host or sysinfo-kmp does not expose remain null and are
 * rendered as unavailable by the UI.
 */
data class SystemMetricsSnapshot(
    val cpuUsagePercent: Double? = null,
    val memoryUsedBytes: Long? = null,
    val memoryTotalBytes: Long? = null,
    val diskUsedBytes: Long? = null,
    val diskFreeBytes: Long? = null,
    val diskTotalBytes: Long? = null,
    val networkRxBytesPerSecond: Long? = null,
    val networkTxBytesPerSecond: Long? = null,
    val temperatureCelsius: Double? = null,
    val sampledAtEpochMillis: Long? = null,
    val systemName: String? = null,
    val osVersion: String? = null,
    val kernelVersion: String? = null,
    val distributionId: String? = null,
    val hostName: String? = null,
    val uptimeSeconds: Long? = null,
    val cpuModel: String? = null,
    val cpuVendor: String? = null,
    val cpuFrequencyMHz: Long? = null,
    val physicalCoreCount: Int? = null,
    val logicalCoreCount: Int? = null,
    val loadAverageOne: Double? = null,
    val loadAverageFive: Double? = null,
    val loadAverageFifteen: Double? = null,
    val swapUsedBytes: Long? = null,
    val swapTotalBytes: Long? = null,
    val motherboardName: String? = null,
    val motherboardVendor: String? = null,
    val productName: String? = null,
    val productVendor: String? = null,
    val diskVolumes: List<DiskVolumeInfo> = emptyList(),
    val networkInterfaces: List<NetworkInterfaceInfo> = emptyList(),
    val temperatureSensors: List<TemperatureSensorInfo> = emptyList(),
)

private fun ULong.toSafeLong(): Long =
    if (this > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else toLong()

private fun Float?.finiteDouble(): Double? =
    this?.takeIf { it.isFinite() && it >= 0f }?.toDouble()

private fun selectHomeVolume(volumes: List<DiskVolumeInfo>, home: String): DiskVolumeInfo? {
    var best: DiskVolumeInfo? = null
    var bestLength = -1
    for (volume in volumes) {
        val mount = volume.mountPoint
        if (mount.isEmpty()) continue
        val matches = when {
            mount == "/" -> home.startsWith("/")
            home == mount -> true
            home.startsWith("$mount/") -> true
            home.startsWith("$mount\\") -> true
            mount.endsWith("\\") || mount.endsWith("/") -> home.startsWith(mount, ignoreCase = true)
            else -> false
        }
        if (matches && mount.length > bestLength) {
            best = volume
            bestLength = mount.length
        }
    }
    return best ?: volumes.firstOrNull { !it.removable && !it.readOnly } ?: volumes.firstOrNull()
}

/**
 * Owns the native sysinfo-kmp handles so repeated samples refresh in place
 * instead of reallocating snapshots and enumerating processes every second.
 */
class SystemMetricsSampler : AutoCloseable {
    private var system: SysInfoSystem? = runCatching { SysInfoSystem() }.getOrNull()
    private var disks: Disks? = runCatching { Disks() }.getOrNull()
    private var networks: Networks? = runCatching { Networks() }.getOrNull()
    private var components: Components? = runCatching { Components() }.getOrNull()
    private var motherboard: MotherboardInfo? = null
    private var product: ProductInfo? = null
    private var staticInfoLoaded = false
    private var lastNetworkMark: TimeMark? = null
    private var previousReceivedTotal = 0L
    private var previousTransmittedTotal = 0L
    private var networkBaselineReady = false
    private var closed = false

    @OptIn(ExperimentalTime::class)
    fun sample(): SystemMetricsSnapshot {
        if (closed) return SystemMetricsSnapshot()
        val sampleClock = TimeSource.Monotonic.markNow()
        val systemHandle = system
        val cpuUsage = systemHandle?.let { handle ->
            runCatching {
                handle.refreshCpu()
                handle.globalCpuUsage.finiteDouble()
            }.getOrNull()
        }
        val memory = systemHandle?.let { handle ->
            runCatching {
                handle.refreshMemory()
                handle.usedMemory.toSafeLong() to handle.totalMemory.toSafeLong()
            }.getOrNull()
        }
        val swap = systemHandle?.let { handle ->
            runCatching { handle.usedSwap.toSafeLong() to handle.totalSwap.toSafeLong() }.getOrNull()
        }
        val cpus = systemHandle?.let { handle -> runCatching { handle.cpus }.getOrNull() }.orEmpty()
        val firstCpu = cpus.firstOrNull()
        val cpuModel = firstCpu?.let { it.brand.ifBlank { it.name } }?.takeIf { it.isNotBlank() }
        val cpuVendor = firstCpu?.vendorId?.takeIf { it.isNotBlank() }
        val cpuFrequency = firstCpu?.frequencyMHz?.toLong()?.takeIf { it > 0L }

        if (!staticInfoLoaded) {
            staticInfoLoaded = true
            runCatching { Motherboard.info() }.getOrNull()?.let { motherboard = it }
            runCatching { Product.info() }.getOrNull()?.let { product = it }
        }
        val board = motherboard
        val device = product

        val diskList = runCatching {
            disks?.let { handle ->
                handle.refresh(removeNotListed = false)
                handle.list
            }
        }.getOrNull().orEmpty()
        val volumes = diskList.map { disk: Disk ->
            DiskVolumeInfo(
                name = disk.name,
                mountPoint = disk.mountPoint,
                fileSystem = disk.fileSystem,
                totalBytes = disk.totalSpaceBytes.toSafeLong(),
                availableBytes = disk.availableSpaceBytes.toSafeLong(),
                removable = disk.removable,
                readOnly = disk.readOnly,
            )
        }
        val home = runCatching { homeDirectory() }.getOrNull().orEmpty()
        val homeVolume = selectHomeVolume(volumes, home)

        var rxRate: Long? = null
        var txRate: Long? = null
        val networkItems = runCatching {
            networks?.let { handle ->
                handle.refresh(removeNotListed = false)
                handle.list
            }
        }.getOrNull().orEmpty()
        if (networks != null && !closed) {
            val rxTotal = networkItems.sumOf { it.totalReceivedBytes.toSafeLong() }
            val txTotal = networkItems.sumOf { it.totalTransmittedBytes.toSafeLong() }
            val intervalMs = lastNetworkMark?.elapsedNow()?.inWholeMilliseconds
            if (networkBaselineReady && intervalMs != null && intervalMs > 0L) {
                val rxDelta = (rxTotal - previousReceivedTotal).coerceAtLeast(0L)
                val txDelta = (txTotal - previousTransmittedTotal).coerceAtLeast(0L)
                rxRate = rxDelta * 1000L / intervalMs
                txRate = txDelta * 1000L / intervalMs
            }
            previousReceivedTotal = rxTotal
            previousTransmittedTotal = txTotal
            networkBaselineReady = true
            lastNetworkMark = sampleClock
        }
        val interfaces = networkItems.map { item: NetworkInterface ->
            NetworkInterfaceInfo(
                name = item.name,
                macAddress = item.macAddress,
                mtuBytes = item.mtuBytes.toInt().coerceAtLeast(0),
                ipAddresses = item.ipAddresses,
                state = item.operationalState.name,
            )
        }

        val sensorItems = runCatching {
            components?.let { handle ->
                handle.refresh(removeNotListed = false)
                handle.list
            }
        }.getOrNull().orEmpty()
        val sensors = sensorItems.map { item: Component ->
            TemperatureSensorInfo(
                label = item.label,
                id = item.id,
                temperatureCelsius = item.temperatureCelsius?.toDouble(),
                maxCelsius = item.maxCelsius?.toDouble(),
                criticalCelsius = item.criticalCelsius?.toDouble(),
            )
        }
        val maxTemperature = sensors.mapNotNull { it.temperatureCelsius }.maxOrNull()

        val load = runCatching { SysInfoSystem.loadAverage() }.getOrNull()
        val uptime = runCatching { SysInfoSystem.uptime() }.getOrNull()?.toSafeLong()
        val systemName = runCatching { SysInfoSystem.name() }.getOrNull()?.takeIf { it.isNotBlank() }
        val osVersion = runCatching { SysInfoSystem.longOsVersion() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { SysInfoSystem.osVersion() }.getOrNull()?.takeIf { it.isNotBlank() }
        val kernelVersion = runCatching { SysInfoSystem.kernelVersion() }.getOrNull()?.takeIf { it.isNotBlank() }
        val distributionId = runCatching { SysInfoSystem.distributionId() }.getOrNull()?.takeIf { it.isNotBlank() }
        val hostName = runCatching { SysInfoSystem.hostName() }.getOrNull()?.takeIf { it.isNotBlank() }
        val physicalCores = runCatching { SysInfoSystem.physicalCoreCount() }.getOrNull()?.takeIf { it > 0 }

        return SystemMetricsSnapshot(
            cpuUsagePercent = cpuUsage,
            memoryUsedBytes = memory?.first,
            memoryTotalBytes = memory?.second,
            diskUsedBytes = homeVolume?.let { (it.totalBytes - it.availableBytes).coerceAtLeast(0L) },
            diskFreeBytes = homeVolume?.availableBytes,
            diskTotalBytes = homeVolume?.totalBytes,
            networkRxBytesPerSecond = rxRate,
            networkTxBytesPerSecond = txRate,
            temperatureCelsius = maxTemperature,
            sampledAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
            systemName = systemName,
            osVersion = osVersion,
            kernelVersion = kernelVersion,
            distributionId = distributionId,
            hostName = hostName,
            uptimeSeconds = uptime,
            cpuModel = cpuModel,
            cpuVendor = cpuVendor,
            cpuFrequencyMHz = cpuFrequency,
            physicalCoreCount = physicalCores,
            logicalCoreCount = cpus.size.takeIf { it > 0 },
            loadAverageOne = load?.one,
            loadAverageFive = load?.five,
            loadAverageFifteen = load?.fifteen,
            swapUsedBytes = swap?.first,
            swapTotalBytes = swap?.second,
            motherboardName = board?.name,
            motherboardVendor = board?.vendorName,
            productName = device?.name,
            productVendor = device?.vendorName,
            diskVolumes = volumes,
            networkInterfaces = interfaces,
            temperatureSensors = sensors,
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { system?.close() }
        runCatching { disks?.close() }
        runCatching { networks?.close() }
        runCatching { components?.close() }
        system = null
        disks = null
        networks = null
        components = null
    }
}

private val metricsMutex = Mutex()
private var sharedSampler: SystemMetricsSampler? = null

private fun sampler(): SystemMetricsSampler =
    sharedSampler ?: SystemMetricsSampler().also { sharedSampler = it }

/** Takes one bounded sample using sysinfo-kmp on a background dispatcher. */
suspend fun sampleSystemMetrics(): SystemMetricsSnapshot = withContext(Dispatchers.IO) {
    metricsMutex.withLock { sampler().sample() }
}
