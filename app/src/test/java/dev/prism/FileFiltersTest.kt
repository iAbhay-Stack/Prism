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
class FileFiltersTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(key: String, type: String = "application/pdf") =
        Item("content://example/" + key, key.substringAfterLast('/'), type, 9, 2, location = key)

    @Test
    fun hiddenPolicyAcrossDirectorySearchRecentAndDeltas() = runBlocking {
        val root = tmp.newFolder("USB")
        val names =
            listOf(
                "Pictures/.nomedia",
                ".thumbnails/x.jpg",
                "Download/.folder/deeper/report.pdf",
                "Download/.dot.pdf",
                "Download/plain.pdf",
                "Android/data/dev.prism/files/recycle-folders/secret.jpg",
                "Download/.prism-restore-abc/a.pdf",
                "Download/.pending-123-a.pdf",
                "Download/.trashed-456-b.pdf",
            )
        for (name in names) File(root, name).apply {
            parentFile!!.mkdirs()
            writeText("untouched")
        }
        val index =
            CategoryIndex(
                RuntimeEnvironment.getApplication(),
                listOf(Volume("USB", root, 100, 200)),
                emptyList(),
                true,
            )
        index.load(flowOf(1))
        val pages = index.pages.map { it.value }
        val dotted = file("primary:Download/.hidden/sub/added.pdf")
        val incoming = file("primary:Download/.extra.pdf")
        val edits = mapOf(incoming.location to incoming)
        for (hidden in listOf(false, true, false)) {
            val rows = categoryItems(listOf(dotted), pages, hidden, "Recent", edits)
            assertEquals(if (hidden) 7 else 1, rows.size)
            assertEquals(rows.size, recentFiles(rows, emptyMap()).size)
            assertEquals(hidden, rows.any { it.name == ".nomedia" })
            assertEquals(hidden, rows.any { it.name == "x.jpg" })
            assertEquals(
                hidden,
                fileVisible(file("primary:Download/.thumbnails").copy(folder = true), hidden),
            )
            assertEquals(hidden, fileVisible(dotted, hidden))
            assertTrue(
                rows.none { it.name == "secret.jpg" || it.name == "a.pdf" || reserved(it.name) }
            )
            val docs =
                folderListing(categoryItems(listOf(dotted), pages, hidden, "Documents", edits))
            assertEquals(if (hidden) 5 else 1, docs.files.size)
            assertEquals(hidden, docs.tabs.any { it.title == "deeper" })
        }
        for (name in names) assertEquals("untouched", File(root, name).readText())
    }

    @Test
    fun allSixCategoriesUseDirectParent() = runBlocking {
        val samples =
            listOf(
                Triple("Images", "image/jpeg", "a.jpg"),
                Triple("Videos", "video/mp4", "a.mp4"),
                Triple("Audio", "audio/mpeg", "a.mp3"),
                Triple("Downloads", "application/octet-stream", "a.bin"),
                Triple("Documents", "application/pdf", "a.pdf"),
                Triple("Archives", "application/zip", "a.zip"),
            )
        for ((category, mime, name) in samples) {
            val rows =
                listOf(
                        "primary:Download",
                        "primary:Download/Travel",
                        "primary:Download/Travel/Maps",
                        "primary:Download/Work/Travel",
                        "SD:Download/Travel",
                    )
                    .map { file("$it/$name", mime) }
            val listing =
                folderListing(categoryItems(rows, listOf(CatalogPage(rows)), false, category))
            assertEquals(rows, listing.rows(""))
            assertEquals(5, listing.tabs.size)
            assertEquals(5, listing.tabs.map { it.title }.toSet().size)
            assertEquals(listOf(rows[1]), listing.rows("external_primary:Download/Travel"))
            assertEquals(listOf(rows.last()), listing.rows("sd:Download/Travel"))
            assertEquals(rows, listing.rows("detached"))
        }
    }

    @Test
    fun filtersFollowCopyMoveRecycleAndRestore() = runBlocking {
        val original = file("external_primary:Download/one/x.pdf")
        val copy = file("sd:Download/two/x.pdf")
        val moved = file("sd:Download/three/x.pdf")
        val changes = linkedMapOf<String, Item?>()
        suspend fun current() =
            folderListing(
                categoryItems(
                    emptyList(),
                    listOf(CatalogPage(listOf(original))),
                    false,
                    "Documents",
                    changes,
                )
            )
        assertEquals(1, current().tabs.size)
        changes[copy.location] = copy
        assertEquals(2, current().tabs.size)
        changes[original.location] = null
        changes[moved.location] = moved
        assertEquals(setOf("two", "three"), current().tabs.map { it.title }.toSet())
        changes[copy.location] = null
        assertEquals("", current().selected("sd:Download/two"))
        changes[copy.location] = copy
        assertEquals(2, current().tabs.size)
        changes["sd:Download/three/"] = null
        assertEquals(listOf(copy), current().rows(""))
    }
}
