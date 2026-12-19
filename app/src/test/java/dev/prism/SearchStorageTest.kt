package dev.prism

import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchStorageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun volume(id: String) = Volume(id, tmp.newFolder(id).canonicalFile, 0, 0)
    private fun put(v: Volume, name: String) = File(v.root, name).apply {
        parentFile!!.mkdirs()
        writeText("synthetic")
    }

    @Test
    fun hiddenAncestorsAndProtectedDestinations() = runBlocking {
        for (v in listOf(volume("primary"), volume("SD"), volume("USB"))) {
            val store = TransferStorage(ctx, listOf(v))
            val blocked = listOf("Android/data/dev.prism/files/recycle-folders",
                "Android/data/dev.prism/files/vault", "Android/obb", "Android/sandbox",
                ".pending-stage", ".trashed-old", ".Trash", ".Trashes", ".prism-restore-temp")
            for (path in blocked + listOf(".dot/normal", "visible/.nested", "visible/sub"))
                put(v, "$path/doc.txt")
            val top = store.local(v.root)
            val nested = store.local(File(v.root, ".dot/normal"))
            val visible = store.local(File(v.root, "visible"))
            for (hidden in listOf(false, true, false)) {
                val names = store.pickerFolders(top, hidden).map(Item::name)
                assertEquals(hidden, ".dot" in names)
                assertTrue("visible" in names)
                assertFalse(names.any { it in blocked })
                assertEquals(hidden, destinationVisible(nested, hidden))
                assertEquals(hidden, store.pickerFolders(visible, hidden).any { it.name == ".nested" })
                assertTrue(store.pickerFolders(store.local(File(v.root, "Android")), hidden).isEmpty())
                assertFalse(names.any { reserved(it) || it.startsWith(".prism-") })
            }
        }
    }

    @Test
    fun globalFileTypesAndPermissionBoundaries() = runBlocking {
        val disks = listOf(volume("primary"), volume("SD"))
        val types = listOf("Photo.JPG", "Video.mp4", "Report.PDF", "Doc.docx", "Sound.mp3",
            "Archive.zip", "App.apk", "Unknown.xyz", "README")
        for (disk in disks) {
            for (name in types) put(disk, "Projects/Deep/$name")
            for (dir in listOf(".dot/normal", "Android/data/dev.prism/files/vault",
                "Android/data/dev.prism/files/recycle-folders", ".trashed-old", ".prism-restore-stage"))
                put(disk, "$dir/private.pdf")
        }
        val index = CategoryIndex(ctx, disks, emptyList(), true)
        index.load(flowOf(1))
        val pages = index.locations.map { it.state.value }
        assertTrue(pages.none { it.loading || it.failed })
        val views = FileViews()
        val data = views.inventory(emptyList(), pages, false, emptyMap())
        suspend fun find(q: String) = searchFiles(data, q, emptyMap(), FileOrder())
        for (name in types) assertEquals(name, 2, find(name.lowercase()).size)
        val item = data.first()
        val saved = Memo(item.uri, true, "pinnednote", "oldpayload", "familyalbum")
        suspend fun byMemo(q: String) =
            searchFiles(data, q, mapOf(item.uri to saved), FileOrder())
        for (term in listOf("pinnednote", "familyalbum", "favorites")) {
            assertEquals(item.uri, byMemo(term).single().uri)
        }
        assertTrue(byMemo("oldpayload").isEmpty())
        assertEquals(2, find("epoR").size)
        assertEquals(2, find(".pDf").size)
        val dir = android.net.Uri.fromFile(File(disks.first().root, "Projects"))
        val scoped = folderMatches("epoRt.pDf", emptyList(), data, dir, disks, FileOrder())
        assertEquals("external_primary:Projects/Deep/Report.PDF", scoped.single().location)
        assertEquals(scoped, folderMatches(".PDF", scoped, data, dir, disks, FileOrder()))
        assertTrue(find("deep").all { it.folder })
        assertEquals(2, find("deep").size)
        assertTrue(find("private").isEmpty())
        val expanded = views.inventory(emptyList(), pages, true, emptyMap())
        assertEquals(2, expanded.count { it.name == "private.pdf" })
        assertEquals(0, expanded.count { "Android/data" in it.location })
        assertTrue(views.inventory(emptyList(), emptyList(), true, emptyMap()).isEmpty())
        val denied = CatalogSource { _, _, _ -> throw SecurityException("denied") }
        denied.load(1)
        assertTrue(denied.state.value.failed)
        assertTrue(denied.state.value.items.isEmpty())
    }

    @Test
    fun changesDeduplicateRenameCopyMoveDeleteAndRestore() = runBlocking {
        val disk = volume("primary")
        val original = requireNotNull(put(disk,"A/Test.pdf").sharedEntry(disk))
        val media = original.copy(uri = "content://media/external/file/33")
        val page = CatalogPage(listOf(original), false)
        val views = FileViews()
        suspend fun rows(vararg edits: Pair<String, Item?>) =
            views.inventory(listOf(media), listOf(page), false, mapOf(*edits))
        assertEquals(1, rows().size)
        val copy = requireNotNull(put(disk,"B/Test.pdf").sharedEntry(disk))
        assertEquals(2, rows(copy.location to copy).size)
        assertEquals(listOf(copy), rows(original.location to null, copy.location to copy))
        val renamed = copy.copy(name = "Final.pdf", uri = "content://example/final",
            location = "external_primary:B/Final.pdf")
        assertEquals(listOf(renamed), rows(original.location to null, renamed.location to renamed))
        assertTrue(rows(original.location to null).isEmpty())
        assertEquals(listOf(original), rows(original.location to original))
        assertTrue(rows("external_primary:A/" to null).isEmpty())
        val fresh = CategoryIndex(ctx, listOf(disk), emptyList(), false)
        assertTrue(File(disk.root,"A/Test.pdf").renameTo(File(disk.root,"A/New.txt")))
        fresh.load(flowOf(2))
        val refreshed = views.inventory(listOf(media), fresh.locations.map { it.state.value }, false, emptyMap())
        assertTrue(refreshed.none { it.location == original.location })
        assertTrue(refreshed.any { it.name == "New.txt" })
    }

    @Test
    fun cachedSearchAndCancellation() = runBlocking {
        val views = FileViews()
        val pages = listOf(CatalogPage(List(10000) {
            Item("content://example/$it", "Invoice-$it.pdf", "application/pdf", 12, 100,
                location = "sd:Files/Invoice-$it.pdf")
        }, false))
        val data = views.inventory(emptyList(), pages, false, emptyMap())
        val rt = Runtime.getRuntime()
        val start = rt.totalMemory() - rt.freeMemory()
        val samples = List(11) {
            val before = System.nanoTime()
            assertSame(data, views.inventory(emptyList(), pages, false, emptyMap()))
            assertEquals(111, searchFiles(data, "Invoice-99", emptyMap(), FileOrder()).size)
            (System.nanoTime() - before) / 1000
        }
        val delta = rt.totalMemory() - rt.freeMemory() - start
        File("build/search17.txt").writeText("10000 records, samples us $samples, heap delta bytes $delta")
        val scanning = CompletableDeferred<Unit>()
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = object : AbstractList<Item>() {
            override val size = data.size
            override fun get(index: Int): Item {
                if (index == 1) {
                    scanning.complete(Unit)
                    gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                }
                check(index < 10) { "Cancelled search continued iterating" }
                return data[index]
            }
        }
        val task = launch(Dispatchers.Default) { searchFiles(slow, ".pdf", emptyMap(), FileOrder()) }
        withTimeout(5000) { scanning.await() }
        task.cancel()
        gate.countDown()
        task.join()
        assertTrue(task.isCancelled)
    }
}
