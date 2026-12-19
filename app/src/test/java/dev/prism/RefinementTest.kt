package dev.prism

import android.content.Intent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.unit.IntSize
import androidx.datastore.preferences.core.*
import androidx.documentfile.provider.DocumentFile
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefinementTest {
    @get:Rule val temp = org.junit.rules.TemporaryFolder()
    private val a =
        Item(
            "content://example/a",
            "note2.TXT",
            "text/plain",
            1024,
            500,
            modified = 10,
            added = 100,
        )
    private val b =
        Item(
            "content://example/b",
            "Note10.pdf",
            "application/pdf",
            1025,
            10,
            modified = 20,
            added = 50,
        )

    @Test
    fun directionsAndMissingValues() {
        val unknown = a.copy(bytes = -1, modified = 0, added = 0)
        for (field in SortField.entries) {
            val expected =
                when (field) {
                    SortField.Added,
                    SortField.Type -> listOf(b, a)
                    else -> listOf(a, b)
                }
            assertEquals(expected, listOf(b, a).sortedWith(FileOrder(field, false)))
            assertEquals(expected.reversed(), listOf(a, b).sortedWith(FileOrder(field, true)))
            for (reverse in listOf(true, false)) {
                val order = FileOrder(field, reverse)
                if (field != SortField.Type && field != SortField.Name)
                    assertEquals(unknown, listOf(unknown, a, b).sortedWith(order).last())
                val folder = b.copy(folder = true)
                assertEquals(folder, listOf(a, folder).sortedWith(order).first())
                val twin = a.copy(uri = "content://example/twin")
                assertEquals(listOf(twin, a), listOf(twin, a).sortedWith(order))
            }
        }
        assertEquals(
            a,
            listOf(b.copy(folder = true), a).sortedWith(FileOrder(foldersFirst = false)).first(),
        )
        assertEquals(0, naturalName("IMG0002.jpg", "img2.JPG"))
        assertTrue(naturalName("B9", "b" + "1".repeat(50)) < 0)
        val rows = (10000 downTo 1).map { a.copy(name = "doc$it") }
        assertEquals("doc9999", rows.sortedWith(FileOrder())[9998].name)
    }

    @Test
    fun persistedOrderSurvivesStoreReopen() = runBlocking {
        val file = File(temp.root, "test.preferences_pb")
        val order = FileOrder(SortField.Added, false, false)
        val job = SupervisorJob()
        val first =
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        val hidden = intPreferencesKey("Hidden")
        assertEquals(0, first.data.first()[hidden] ?: 0)
        first.edit {
            order.write(it)
            it[hidden] = 1
        }
        job.cancelAndJoin()
        val again = SupervisorJob()
        try {
            val store =
                PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + again)) {
                    file
                }
            assertEquals(order, FileOrder.read(store.data.first()))
            assertEquals(1, store.data.first()[hidden])
        } finally {
            again.cancelAndJoin()
        }
    }

    @Test
    fun capabilitiesAndUriGrants() {
        val rights = FileRights(true, true)
        val zip = a.copy(name = "notes.ZIP")
        val allowed = availableActions(zip, rights)
        assertTrue(
            allowed.containsAll(
                listOf(
                    EntryAction.Zip,
                    EntryAction.Extract,
                    EntryAction.Move,
                    EntryAction.Vault,
                    EntryAction.Delete,
                    EntryAction.Trash,
                )
            )
        )
        assertFalse(EntryAction.Extract in availableActions(a, rights))
        assertFalse(EntryAction.Vault in availableActions(a.copy(bytes = limit + 1L), rights))
        val restricted = availableActions(zip, FileRights())
        assertTrue(
            restricted.none {
                it in
                    listOf(
                        EntryAction.Move,
                        EntryAction.Rename,
                        EntryAction.Delete,
                        EntryAction.Trash,
                    )
            }
        )
        val folder = availableActions(a.copy(folder = true), rights)
        assertTrue(EntryAction.Save in folder)
        assertTrue(
            folder.none {
                it in
                    listOf(
                        EntryAction.Share,
                        EntryAction.External,
                        EntryAction.Delete,
                        EntryAction.Vault,
                        EntryAction.Trash,
                    )
            }
        )
        for (send in listOf(true, false)) {
            val intent = externalFileIntent(a, send)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            assertEquals(a.id, intent.clipData!!.getItemAt(0).uri)
            assertEquals(if (send) Intent.ACTION_SEND else Intent.ACTION_VIEW, intent.action)
        }
        assertTrue(runCatching { externalFileIntent(a.copy(uri = "file:///test"), true) }.isFailure)
    }

    @Test
    fun verifiedTransferAndConflict() = runBlocking {
        val cr = RuntimeEnvironment.getApplication().contentResolver
        val f = temp.newFile("hello.txt").apply { writeText("original") }
        val item = Item(android.net.Uri.fromFile(f).toString(), f.name, "text/plain", f.length(), 0)
        val out = temp.newFolder("out")
        val dest = DocumentFile.fromFile(out)
        cr.transfer(item, dest)
        val copy = File(out, f.name)
        assertEquals("original", copy.readText())
        f.writeText("modified")
        assertTrue(runCatching { cr.transfer(item, dest) }.isFailure)
        assertEquals("original", copy.readText())
        assertEquals("modified", f.readText())
    }

    @Test
    fun focalPointAndFitBounds() {
        val point = Offset(80f, 210f)
        val center = Offset(200f, 300f)
        val motion = Offset(22f, 5f)
        val start = ZoomFrame(1.5f, Offset(30f, 12f))
        val end = start.focus(center, point, 2f, motion)
        assertEquals(
            (point - center - start.pan) / start.scale,
            (point + motion - center - end.pan) / end.scale,
        )
        val view = IntSize(400, 600)
        assertEquals(Offset(200f, 0f), ZoomFrame(2f, Offset(500f, 200f)).constrained(view, 2f).pan)
        assertEquals(ZoomFrame(), end.focus(center, point, .01f).constrained(view, 1f))
        assertEquals(8f, end.focus(center, point, 20f).scale)
    }

    @Test
    fun fastCrossingsAndEdgeAcceleration() {
        val boxes =
            List(16) {
                val x = it % 4 * 100f
                val y = it / 4 * 100f
                Rect(x, y, x + 98f, y + 98f)
            }
        fun hits(from: Offset, to: Offset) = boxes.indices.filter { crosses(from, to, boxes[it]) }
        val start = Offset(20f, 20f)
        assertEquals(listOf(0, 1, 2, 3), hits(start, Offset(370f, 20f)))
        assertEquals(listOf(0, 4, 8, 12), hits(start, Offset(20f, 370f)))
        assertEquals(listOf(0, 5, 10, 15), hits(start, Offset(370f, 370f)))
        fun speed(y: Float) = edgeSpeed(y, 60f, 750f, 70f)
        assertTrue(speed(20f) < speed(100f))
        assertEquals(0f, speed(500f))
        assertTrue(speed(755f) > speed(714f))
    }

    @Test
    fun sameVolumeMovesProtectConflictsAndChildren() {
        val root = temp.newFolder("volume").canonicalFile
        val dir = File(root, "Drafts").apply { mkdir() }
        val child = File(dir, "inner").apply { mkdir() }
        File(dir, "saved.txt").writeText("kept")
        val other = File(root, "other").apply { mkdir() }
        val conflict = File(other, "Drafts").apply { mkdir() }
        assertTrue(runCatching { moveWithin(root, dir, child) }.isFailure)
        assertTrue(runCatching { moveWithin(root, dir, other) }.isFailure)
        assertTrue(runCatching { moveWithin(root, dir, temp.newFolder("outside")) }.isFailure)
        assertTrue(conflict.delete())
        moveWithin(root, dir, other)
        assertFalse(dir.exists())
        assertEquals("kept", File(other, "Drafts/saved.txt").readText())
        assertTrue(File(other, "Drafts/inner").isDirectory)
    }

    @Test
    fun folderSnapshotCopiesAndArchivesDocuments() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val tree = android.net.Uri.parse("content://dev.prism.fixture/tree/test")
        val folder = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, "test")
        val source = temp.newFile("contents.txt").apply { writeText("sample") }
        val provider =
            object : android.content.ContentProvider() {
                override fun onCreate() = true

                override fun query(
                    uri: android.net.Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    args: Array<out String>?,
                    sort: String?,
                ) =
                    android.database.MatrixCursor(projection!!).apply {
                        if (projection.contentEquals(arrayOf("flags"))) addRow(arrayOf<Any?>(0))
                        else addRow(arrayOf<Any?>("child", "contents.txt", "text/plain", null, 12))
                    }

                override fun getType(uri: android.net.Uri) = "text/plain"

                override fun openFile(uri: android.net.Uri, mode: String) =
                    android.os.ParcelFileDescriptor.open(
                        source,
                        android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                    )

                override fun delete(
                    uri: android.net.Uri,
                    selection: String?,
                    args: Array<out String>?,
                ) = error("Unexpected deletion")

                override fun update(
                    uri: android.net.Uri,
                    values: android.content.ContentValues?,
                    selection: String?,
                    args: Array<out String>?,
                ) = 0

                override fun insert(
                    uri: android.net.Uri,
                    values: android.content.ContentValues?,
                ): android.net.Uri? = null
            }
        provider.attachInfo(
            ctx,
            android.content.pm.ProviderInfo().apply { authority = tree.authority },
        )
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
            tree.authority!!,
            provider,
        )
        val row = ctx.contentResolver.children(folder).single()
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(row.id) {
            source.inputStream()
        }
        assertEquals(-1L, row.bytes)
        assertFalse(ctx.fileRights(row).delete)
        val item = Item(folder.toString(), "Readings", "Folder", -1, 0, folder = true)
        val dir = temp.newFolder("dest")
        val dest = DocumentFile.fromFile(dir)
        ctx.exportFolder(item, dest, false) { _, _ -> }
        assertEquals("sample", File(dir, "Readings/contents.txt").readText())
        assertTrue(runCatching { ctx.exportFolder(item, dest, false) { _, _ -> } }.isFailure)
        ctx.exportFolder(item, dest, true) { _, _ -> }
        java.util.zip.ZipFile(File(dir, "Readings.zip")).use { zip ->
            assertEquals(
                "sample",
                zip.getInputStream(zip.getEntry("Readings/contents.txt")).reader().readText(),
            )
        }
        assertEquals("sample", source.readText())
    }
}
