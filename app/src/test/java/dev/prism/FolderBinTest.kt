package dev.prism

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderBinTest {
    @get:Rule val tmp = TemporaryFolder()
    private val source by lazy {
        File(tmp.root, "Download/Local send/create").apply { check(mkdirs()) }
    }
    private val item
        get() = Item(source.readerUri().toString(), "create", "Folder", 0, 0, folder = true)

    private fun alias(name: String): File {
        val real = tmp.newFolder("$name-real")
        return Files.createSymbolicLink(File(tmp.root, name).toPath(), real.toPath()).toFile()
    }

    @Test
    fun externalAliasShouldUseFallback() {
        val alternate = alias("volume")
        val bin = LocalBin(File(tmp.root, "private"), true) { File(alternate, "recovery") }
        repeat(2) {
            val rec = bin.storeFolder(item, source)
            assertFalse(source.exists())
            assertEquals(0, rec.fileCount)
            assertFalse(rec.checksum.isEmpty())
            bin.restoreFolder(rec, source)
            assertTrue(source.isDirectory)
        }
    }

    @Test
    fun privateParentAliasAfterDeniedRelocation() {
        val base = alias("app")
        val bin = LocalBin(File(base, "recycle"), true) { throw IOException("EXDEV") }
        val nested = File(source, "nested/empty").apply { mkdirs() }
        val file = File(source, "nested/note.txt").apply { writeText("original") }
        val rec = bin.storeFolder(item, source)
        assertFalse(source.exists())
        assertEquals(1, rec.fileCount)
        bin.restoreFolder(bin.list().single(), source)
        assertTrue(nested.isDirectory)
        assertEquals("original", file.readText())
        assertTrue(bin.list().isEmpty())
    }

    @Test
    fun failedRestoreCleansOnlyItsOwnStage() {
        val root = tmp.newFolder("private")
        val bin = LocalBin(root, true) { throw IOException("EXDEV") }
        File(source, "item").writeText("original")
        val rec = bin.storeFolder(item, source)
        val other = File(source.parentFile, ".prism-restore-other").apply { mkdir() }
        assertThrows(IOException::class.java) {
            bin.restoreFolder(rec, source, report = { _, _ -> throw IOException("stop") })
        }
        assertEquals(listOf(other), source.parentFile!!.listFiles()!!.toList())
        assertEquals(rec.key, bin.list().single().key)
        bin.restoreFolder(rec, source)
        assertEquals("original", File(source, "item").readText())
    }

    @Test
    fun unequalLengthDoesNotRemoveSource() {
        val root = tmp.newFolder("private")
        val bin = LocalBin(root, true) { throw IOException("EXDEV") }
        val file = File(source, "item").apply { writeText("original") }
        val failure =
            runCatching {
                    bin.storeFolder(
                        item,
                        source,
                        report = { _, _ ->
                            File(root.listFiles()!!.single(), "data/item").writeText("x")
                        },
                    )
                }
                .exceptionOrNull()
        assertNotNull(failure)
        assertEquals("original", file.readText())
        assertTrue(root.listFiles()!!.isEmpty())
        assertNotEquals("Check failed.", failure!!.message)
    }
}
