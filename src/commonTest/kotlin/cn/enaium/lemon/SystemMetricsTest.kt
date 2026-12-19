package cn.enaium.lemon

import cn.enaium.lemon.platform.sampleSystemMetrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SystemMetricsTest {
    @Test
    fun sysInfoKmpProvidesLiveHostSnapshot() = runBlocking {
        val first = sampleSystemMetrics()
        assertTrue(first.memoryTotalBytes != null && first.memoryTotalBytes!! > 0L, "memory total must come from sysinfo-kmp")
        assertTrue(first.logicalCoreCount != null && first.logicalCoreCount!! > 0, "logical CPU count must be available")
        assertTrue(first.diskVolumes.isNotEmpty(), "disk volumes must be enumerated")
        assertNotNull(first.systemName, "system name must be available")
        assertNotNull(first.cpuModel, "CPU model must be available")

        delay(1100)
        val second = sampleSystemMetrics()
        assertTrue(second.memoryUsedBytes != null, "memory usage must be sampled after refresh")
        assertTrue(second.cpuUsagePercent != null, "CPU usage must be available after refresh")
        assertTrue((second.networkRxBytesPerSecond ?: 0L) >= 0L)
        assertTrue((second.networkTxBytesPerSecond ?: 0L) >= 0L)
        assertTrue((second.diskTotalBytes ?: 0L) > 0L, "home disk volume must be selected")
        assertTrue(second.sampledAtEpochMillis != null)
    }
}
