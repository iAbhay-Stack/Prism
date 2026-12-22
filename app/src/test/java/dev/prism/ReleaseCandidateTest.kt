package dev.prism

import android.Manifest.permission.*
import android.content.Intent
import android.net.Uri
import java.io.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseCandidateTest {
    @get:Rule val temp = TemporaryFolder()
    private val drive by lazy { temp.newFolder("sd") }
    private val store by lazy {
        TransferStorage(
            RuntimeEnvironment.getApplication(),
            listOf(Volume("Card", drive, 1000000, 2000000)),
        )
    }

    private fun fallback() = LocalBin(File(temp.root, "bin"), true) { throw IOException("EXDEV") }

    @Test
    fun deniedAtomicMoveRestoresMultipleTrees() {
        val parent = File(drive, "albums").apply { mkdir() }
        val folders = listOf("empty", "Trips", "Events").map { File(parent, it).apply { mkdir() } }
        for (dir in folders.drop(1)) {
            File(dir, "nested").mkdir()
            File(dir, "nested/note.txt").writeText(dir.name)
        }
        // Windows can finish updating a parent timestamp after the first directory
        // enumeration. Start with settled fixtures before verifying the source tree.
        if (File.separatorChar == '\\') {
            for (entry in parent.walkBottomUp()) {
                assertTrue(entry.setLastModified(1_700_000_000_000L))
            }
        }
        for (dir in folders) fallback().storeFolder(store.local(dir), dir)
        assertTrue(parent.delete())
        val saved = fallback().list()
        assertEquals(3, saved.size)
        assertEquals(2, saved.sumOf { it.fileCount })
        for (rec in saved) {
            val dst = File(parent, rec.item.name)
            fallback().restoreFolder(rec, dst)
            assertTrue(dst.isDirectory)
            if (dst.name != "empty") assertEquals(dst.name, File(dst, "nested/note.txt").readText())
        }
        assertTrue(fallback().list().isEmpty())
    }

    @Test
    fun failedCopyAndTamperProtectSource() {
        val src = File(drive, "src").apply { mkdir() }
        val data = File(src, "data").apply { writeText("hello") }
        val bin = fallback()
        assertThrows(IOException::class.java) {
            bin.storeFolder(store.local(src), src, report = { _, _ -> throw IOException("full") })
        }
        assertTrue(bin.list().isEmpty())
        assertEquals("hello", data.readText())
        val rec = bin.storeFolder(store.local(src), src)
        val copy = File(temp.root, "bin/${rec.key}/data/data")
        copy.writeText("wrong")
        assertThrows(IOException::class.java) { bin.restoreFolder(rec, src) }
        assertFalse(src.exists())
        assertTrue(copy.exists())
        assertTrue(bin.list().isNotEmpty())
    }

    @Test
    fun informationRefreshAndDirectDelete() = runBlocking {
        val a = File(drive, "A").apply { mkdir() }
        val b = File(drive, "B").apply { mkdir() }
        val from = store.local(a)
        val to = store.local(b)
        val cache = FolderCache()
        var scans = 0
        suspend fun scan(rev: Int) =
            cache.get(to, rev) {
                scans++
                folderTotals(store, to)
            }
        repeat(2) { assertEquals(FolderTotals(0, 0, 0, false), scan(0)) }
        assertEquals(1, scans)
        File(a, "nested").mkdir()
        File(a, "nested/1").writeText("hello")
        val log = TransferLog(temp.root)
        Transfers(store, false, log).run(listOf(from), to)
        assertEquals(FolderTotals(5, 1, 2, false), scan(1))
        val file = File(a, "2.txt").apply { writeText("news") }
        Transfers(store, true, log).run(listOf(store.local(file)), to)
        cache.clear()
        assertEquals(FolderTotals(9, 2, 2, false), scan(1))
        val list = availableActions(to, FileRights(true, true, false, true))
        assertTrue(list.indexOf(EntryAction.Info) in 0..2)
        assertEquals(EntryAction.Delete, list.last())
        val nested = File(b, "A")
        deleteTree(nested, treeEntries(nested))
        assertEquals(FolderTotals(4, 1, 0, false), scan(2))
        assertTrue(a.exists())
    }

    @Test
    fun largeFolderAndLinkProtection() = runBlocking {
        repeat(2000) { File(drive, "$it.txt").writeText("x") }
        val link = File(drive, "cycle")
        java.nio.file.Files.createSymbolicLink(link.toPath(), drive.toPath())
        assertEquals(FolderTotals(2000, 2000, 0, true), folderTotals(store, store.local(drive)))
        assertThrows(IllegalStateException::class.java) { treeEntries(drive) }
        assertTrue(link.delete())
    }

    @Test
    fun imageSharesRequireExternalReadGrant() {
        val image = Uri.parse("content://sender/photo")
        val intent =
            Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, image)
        assertNull(incomingImage(intent))
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(image, incomingImage(intent))
        for (bad in
            listOf(
                "file:///private",
                "content://0@dev.prism.shared/photo",
                "content://dev.prism.archives/data",
                "https://sender/photo",
            )) {
            assertNull(incomingImage(intent.putExtra(Intent.EXTRA_STREAM, Uri.parse(bad))))
        }
        assertNull(incomingImage(intent.putExtra(Intent.EXTRA_STREAM, image).setType("text/plain")))
    }

    @Test
    fun viewRoutingAndPermissions() {
        for (type in listOf("audio/mp4", "video/mp4", "image/png", "application/pdf")) {
            val intent =
                Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://sender/1"), type)
            assertNull(viewType(intent, type))
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertEquals(type, viewType(intent, type))
            assertNull(viewType(intent, "text/html"))
            for (bad in
                listOf(
                    "file:///private",
                    "content://dev.prism.shared/foo",
                    "content://dev.prism.archives/data",
                    "https://sender/media",
                )) {
                intent.setDataAndType(Uri.parse(bad), type)
                assertNull(viewType(intent, type))
            }
        }
        assertEquals(listOf(READ_EXTERNAL_STORAGE), missingMedia(29) { false })
        assertTrue(missingMedia(34) { it == READ_MEDIA_VISUAL_USER_SELECTED }.isEmpty())
        assertEquals(listOf(READ_MEDIA_VIDEO), missingMedia(33) { it == READ_MEDIA_IMAGES })
        assertEquals(READ_MEDIA_AUDIO, audioPermission(34))
    }

    @Test
    fun albumsAndRecency() {
        val now = System.currentTimeMillis()
        val i =
            Item(
                "a",
                "Screenshot.png",
                "image/png",
                20,
                now,
                location = "primary:DCIM/Camera/Screenshot.png",
            )
        val j =
            i.copy(uri = "b", name = "film.mp4", type = "video/mp4", album = "Films", modified = 1,
                location = "primary:Movies/Films/film.mp4")
        val note = Memo("a", favorite = true, album = "Camera")
        val counts = collections(listOf(i, j), mapOf("a" to note), setOf("Saved empty"), "All", now)
            .associate { it.id to it.count }
        assertEquals(0, counts["custom:Saved empty"])
        assertEquals(1, counts["custom:Camera"])
        assertEquals(1, counts["Favorites"])
        assertEquals(1, counts["Videos"])
        assertEquals(2, counts["All"])
        val pdf = i.copy(uri = "doc", name = "paper.pdf", type = "application/pdf")
        val hidden = i.copy(name = ".trashed-17-photo.png")
        assertEquals(
            listOf(i, pdf),
            recentFiles(listOf(pdf, j, i, hidden), 2),
        )
    }

    @Test
    fun externalChooserColdAndWarmDispatch() {
        val app: android.app.Application = RuntimeEnvironment.getApplication()
        fun intent(type: String) =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse("content://sender/file"), type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .setPackage(app.packageName)
        for (type in listOf("application/pdf", "image/png", "audio/mpeg", "video/mp4")) {
            assertEquals(
                OpenActivity::class.java.name,
                intent(type).resolveActivity(app.packageManager)?.className,
            )
        }
        assertNull(intent("application/zip").resolveActivity(app.packageManager))
        val controller =
            Robolectric.buildActivity(OpenActivity::class.java, intent("image/png")).setup()
        try {
            assertEquals("image/png", controller.get().intent.type)
            controller.newIntent(intent("application/pdf"))
            assertEquals("application/pdf", controller.get().intent.type)
            assertEquals("image/jpeg", viewType(intent("image/*"), "image/jpeg"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun interruptedRemovalRetainsVerifiedTree() {
        val src = File(drive, "trip").apply { mkdir() }
        val original = File(src, "2026.jpg").apply { writeText("original") }
        val bin = fallback()
        assertThrows(IOException::class.java) {
            bin.storeFolder(
                store.local(src),
                src,
                active = { if (!original.exists()) throw IOException("detached") },
            )
        }
        val rec = bin.list().single()
        assertTrue(src.delete())
        bin.restoreFolder(rec, src)
        assertEquals("original", original.readText())
    }

    @Test
    fun continuousRangeAcrossRows() {
        val ids = (1..25).map { it.toString() }
        for (cols in 2..5) {
            val selected = mutableMapOf("24" to Unit, "4" to Unit)
            val range = PhotoRange(ids, selected, 1)
            range.move(cols * 2 - 1)
            assertTrue(ids.subList(1, cols * 2).all { it in selected })
            range.move(2)
            assertEquals(setOf("2", "3", "4", "24"), selected.keys)
            range.move(0)
            assertEquals(setOf("1", "2", "4", "24"), selected.keys)
        }
    }
}
