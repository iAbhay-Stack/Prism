package dev.prism

import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

class StorageTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    // Run on Android's actual mounted app-specific storage. This needs no
    // broad grants and never writes outside newly created fixture directories.
    @Test
    fun repeatedMountedFileTransfers() = runBlocking {
        val mounts = mutableListOf<File>()
        try {
            for (root in ctx.getExternalFilesDirs(null).filterNotNull().filter { it.canWrite() }) {
                mounts.add(
                    java.nio.file.Files.createTempDirectory(
                            root.canonicalFile.toPath(),
                            "prism-transfer",
                        )
                        .toFile()
                )
            }
            assumeTrue("No writable external storage", mounts.isNotEmpty())
            val store =
                TransferStorage(
                    ctx,
                    mounts.mapIndexed { index, f ->
                        Volume(f.name, f, f.usableSpace, f.totalSpace, "drive$index")
                    },
                )
            val log = TransferLog(mounts[0])
            val move = Transfers(store, true, log)
            val copy = Transfers(store, false, log)
            for (from in mounts) for (to in mounts) {
                val input = File(from, "test + #1.txt").apply { writeText("check") }
                val dir =
                    java.nio.file.Files.createTempDirectory(to.toPath(), "destination").toFile()
                val original = store.local(input)
                val dst = store.local(dir)
                copy.run(listOf(original), dst)
                val delivered = File(dir, input.name)
                assertEquals("check", input.readText())
                assertEquals("check", delivered.readText())
                assertTrue(delivered.delete())
                assertTrue(move.run(listOf(original), dst).files.single().removed)
                assertFalse(input.exists())
                assertEquals("check", delivered.readText())
            }
        } finally {
            mounts.forEach { it.deleteRecursively() }
        }
    }

    @Test
    fun extensionlessVideoThumbnail() = runBlocking {
        val dir =
            java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "bin-fixture").toFile()
        val loader = coil.ImageLoader(ctx)
        try {
            val bin = LocalBin(dir)
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            val item = Item("synthetic", "sample.mp4", "video/mp4", -1, 0)
            bin.store(item, { assets.open("test-motion.mp4") }) {}
            val rec = bin.list().single()
            val result = loader.execute(binRequest(ctx, bin.previewUri(rec), rec, 128))
            assertTrue(result is coil.request.SuccessResult)
            assertEquals(rec, bin.list().single())
        } finally {
            loader.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun albumAndFavorite() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ctx, Store::class.java).build()
        try {
            val memo = Memo("test", favorite = true, note = "test", album = "Travel")
            db.notes().save(memo)
            assertEquals(memo, db.notes().observe().first().single())
            db.notes().save(memo.copy(album = ""))
            assertEquals("", db.notes().observe().first().single().album)
        } finally {
            db.close()
        }
    }

    @Test
    fun providerCopyConflictAndTraversal() {
        val folder =
            java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "operations").toFile()
        try {
            val dir = DocumentFile.fromFile(File(folder, "dest").apply { mkdir() })
            val src = File(folder, "item.txt").apply { writeText("original") }
            val i =
                Item(
                    android.net.Uri.fromFile(src).toString(),
                    src.name,
                    "text/plain",
                    src.length(),
                    0,
                )
            val cr = ctx.contentResolver
            val copy = runBlocking { cr.transfer(i, dir) }
            assertEquals(
                "original",
                cr.openInputStream(copy.uri)!!.bufferedReader().use { it.readText() },
            )
            assertThrows(IllegalStateException::class.java) { runBlocking { cr.transfer(i, dir) } }
            ZipOutputStream(src.outputStream()).use {
                it.putNextEntry(ZipEntry("../escaped"))
                it.write(0)
            }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { cr.unpack(i, dir) } }
            assertFalse(File(folder, "dest/escaped").exists())
        } finally {
            folder.deleteRecursively()
        }
    }
}
