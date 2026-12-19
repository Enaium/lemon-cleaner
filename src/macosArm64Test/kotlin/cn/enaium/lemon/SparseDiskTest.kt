@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package cn.enaium.lemon

import cn.enaium.lemon.engine.FileOps
import cn.enaium.lemon.engine.analyzeDirectoryTree
import cn.enaium.lemon.platform.scanDirectoryForDisk
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.createDirectories
import io.github.vinceglb.filekit.delete
import kotlinx.coroutines.runBlocking
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputc
import platform.posix.fseek
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SparseDiskTest {
    @Test
    fun sparseVirtualDiskCountsAllocatedBlocksNotLogicalSize() = runBlocking {
        val root = "/tmp/lemon-sparse-${kotlin.random.Random.nextInt(100000, 999999)}"
        val vms = "$root/vms"
        val sparsePath = "$vms/Docker.raw"
        try {
            PlatformFile(vms).createDirectories()
            val handle = fopen(sparsePath, "wb")
            assertNotNull(handle, "Unable to create sparse test file")
            try {
                // Create a 5 GiB sparse file with only one byte written.
                assertEquals(0, fseek(handle, 5L * 1024L * 1024L * 1024L, SEEK_SET))
                fputc('L'.code, handle)
            } finally {
                fclose(handle)
            }
            val logical = FileOps.sizeOfFile(sparsePath)
            assertTrue(logical > 4L * 1024L * 1024L * 1024L, "test file should be logically 5GiB, got $logical")

            val summary = scanDirectoryForDisk(vms)
            assertNotNull(summary, "fast directory scan must work for vms")
            assertTrue(
                summary.fileBytes < 64L * 1024L * 1024L,
                "sparse virtual disk must count allocated bytes, got logical ${summary.fileBytes}",
            )
            val child = FileOps.listChildren(vms).single { it.name == "Docker.raw" }
            assertTrue(child.diskSize < 64L * 1024L * 1024L, "cached entry diskSize must be allocated bytes, got ${child.diskSize}")
            assertEquals(summary.fileBytes, child.diskSize)

            val rootEntries = analyzeDirectoryTree(root).entries
            val vmsEntry = rootEntries.single { it.name == "vms" }
            assertEquals(summary.fileBytes, vmsEntry.size, "root disk analysis must use allocated directory bytes")

            val cachedLeafEntries = analyzeDirectoryTree(vms).entries
            val fileEntry = cachedLeafEntries.single { it.name == "Docker.raw" }
            assertEquals(child.diskSize, fileEntry.size, "file disk analysis entries must use allocated bytes")
        } finally {
            PlatformFile(root).delete(mustExist = false, recursively = true)
        }
    }
}
