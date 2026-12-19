package dev.prism

import java.io.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryTest {
    @get:Rule val temp = org.junit.rules.TemporaryFolder()
    private val bin
        get() = LocalBin(File(temp.root, "bin"))

    private fun File.entry() = Item(readerUri().toString(), name, mime(), length(), lastModified())

    private suspend fun move(f: File) {
        bin.store(f.entry(), { f.inputStream() }) { check(f.delete()) }
    }

    @Test
    fun restoreSurvivesRestartAndRefusesConflicts() = runBlocking {
        val f = temp.newFile("receipt.pdf")
        val bytes = ByteArray(215079) { it.toByte() }
        f.writeBytes(bytes)
        move(f)
        assertFalse(f.exists())
        val record = bin.list().single()
        assertEquals(f.readerUri().toString(), record.item.uri)
        assertTrue(record.deleted > 0)
        f.writeText("different")
        assertTrue(runCatching { bin.restoreFile(record, f) }.isFailure)
        assertEquals("different", f.readText())
        assertEquals(listOf(record), bin.list())
        check(f.delete())
        bin.restoreFile(record, f)
        assertArrayEquals(bytes, f.readBytes())
        assertTrue(bin.list().isEmpty())
    }

    @Test
    fun failureBeforeAndAfterPublishIsRecoverable() = runBlocking {
        val f = temp.newFile("a.zip").apply { writeText("original") }
        var opens = 0
        assertTrue(
            runCatching {
                    bin.store(
                        f.entry(),
                        { if (opens++ == 0) f.inputStream() else "modified".byteInputStream() },
                    ) {
                        f.delete()
                    }
                }
                .isFailure
        )
        assertEquals("original", f.readText())
        assertTrue(bin.list().isEmpty())
        assertTrue(
            runCatching { bin.store(f.entry(), { f.inputStream() }) { error("Access revoked") } }
                .isFailure
        )
        assertEquals("original", f.readText())
        val rec = bin.list().single()
        bin.purge(rec)
        assertTrue(bin.list().isEmpty())
        assertTrue(f.exists())
    }

    @Test
    fun restoreFailureKeepsBackup() = runBlocking {
        val f = File(temp.newFolder("external"), "archive.zip").apply { writeText("bytes") }
        move(f)
        val rec = bin.list().single()
        check(f.parentFile!!.delete())
        assertTrue(runCatching { bin.restoreFile(rec, f) }.isFailure)
        f.parentFile!!.mkdir()
        assertTrue(
            runCatching { bin.restoreFile(rec, f) { _, _ -> throw IOException("out of space") } }
                .isFailure
        )
        assertFalse(f.exists())
        File(temp.root, "bin/" + rec.key + "/data").writeText("other")
        assertTrue(runCatching { bin.restoreFile(rec, f) }.isFailure)
        assertFalse(f.exists())
        assertEquals(rec, bin.list().single())
    }

    @Test
    fun categoriesAcrossSharedAndRemovableRoots() = runBlocking {
        val internal = temp.newFolder("primary").canonicalFile
        val sd = temp.newFolder("AB1C-2345").canonicalFile
        val volumes =
            listOf(Volume("Phone", internal, 10, 20, "external_primary"), Volume("SD", sd, 10, 20))
        fun write(dir: File, path: String) =
            File(dir, path).apply {
                parentFile!!.mkdirs()
                writeText("synthetic")
            }
        write(internal, "Download/receipts/receipt.pdf")
        write(sd, "Download/bundle.zip")
        write(sd, "Music/sound.mp3")
        write(sd, "Movies/test.mp4")
        write(internal, "Pictures/test.jpg")
        write(sd, "Pictures/test.jpg")
        write(sd, ".hidden/notes.txt")
        write(internal, "Android/data/private/photo.jpg")
        write(internal, "Pictures/.trashed-1234-secret.jpg")
        val ctx = RuntimeEnvironment.getApplication()
        val indexed =
            Item(
                "content://media/external/images/media/2",
                "test.jpg",
                "image/jpeg",
                9,
                1,
                location = storageKey("primary", "Pictures/test.jpg"),
            )
        suspend fun load(hidden: Boolean): List<Item> {
            val index = CategoryIndex(ctx, volumes, emptyList(), hidden)
            index.load(kotlinx.coroutines.flow.flowOf(1))
            return categoryItems(listOf(indexed), index.pages.map { it.value }, hidden, "All")
        }
        val list = load(false)
        assertEquals(6, list.size)
        for ((label, count) in
            mapOf(
                "Documents" to 1,
                "Archives" to 1,
                "Audio" to 1,
                "Images" to 2,
                "Videos" to 1,
                "Downloads" to 2,
            )) assertEquals(label, count, list.count { fileCategory(it, label, false) })
        val hidden = load(true)
        assertEquals(7, hidden.size)
        assertTrue(hidden.any { it.name == "notes.txt" })
        assertFalse(hidden.any { reserved(it.name) })
    }

    @Test
    fun batchChangesPreserveNotesAndText() = runBlocking {
        val db =
            androidx.room.Room.inMemoryDatabaseBuilder(
                    RuntimeEnvironment.getApplication(),
                    Store::class.java,
                )
                .build()
        try {
            val dao = db.notes()
            val m = Memo("photo-0", note = "note", text = "legacy")
            dao.save(m)
            val ids = List(1001) { "photo-$it" }
            dao.updateSelection(ids, "Travel")
            dao.updateSelection(ids, null)
            val result = dao.observe().first()
            assertEquals(1001, result.size)
            assertEquals(
                m.copy(favorite = true, album = "Travel"),
                result.single { it.uri == m.uri },
            )
            assertTrue(result.all { it.favorite && it.album == "Travel" })
        } finally {
            db.close()
        }
    }

    @Test
    fun directoryRecoveryAndConflicts() {
        val privateDrive = temp.newFolder("drive")
        fun storage() = LocalBin(File(temp.root, "bin")) { privateDrive }
        val folder = temp.newFolder("album")
        val photo = File(folder, "receipt.jpg").apply { writeText("payload") }
        val item = folder.entry().copy(folder = true)
        storage().storeFolder(item, folder)
        assertFalse(folder.exists())
        val rec = storage().list().single()
        assertTrue(rec.item.folder)
        assertTrue(folder.mkdir())
        assertTrue(runCatching { storage().restoreFolder(rec, folder) }.isFailure)
        assertTrue(folder.delete())
        storage().restoreFolder(rec, folder)
        assertEquals("payload", photo.readText())
        assertTrue(storage().list().isEmpty())
        assertTrue(runCatching { bin.storeFolder(item, folder) }.isFailure)
        assertTrue(photo.exists())
        storage().purge(storage().storeFolder(item, folder))
        assertTrue(privateDrive.list()!!.isEmpty())
        assertFalse(folder.exists())
    }

    @Test
    fun orderedViewerRemovalsAndNoOp() {
        val rows = listOf("B", "C", "A").map { Item("content://test/$it", it, "image/jpeg", 1, 1) }
        val order = ViewerOrder.start(rows[0], rows)
        assertSame(order, order.afterRemoval(emptyList()))
        val last = order.afterRemoval(listOf(rows[2]))!!
        assertEquals(rows[1], last.first)
        assertEquals(rows.take(2), last.items)
        assertEquals(rows[2], order.afterRemoval(listOf(rows[1]))!!.first)
        assertNull(last.afterRemoval(rows))
    }
}
