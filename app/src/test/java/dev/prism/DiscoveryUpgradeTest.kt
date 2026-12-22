package dev.prism

import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiscoveryUpgradeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val now = 1_750_000_000_000L

    private fun row(path: String, modified: Long = now, type: String = "application/pdf") =
        Item("content://drive/$path", path.substringAfterLast('/'), type, 42, modified,
            location = storageKey("primary", path))

    @Test fun timesDoNotUseCaptureOrAccess() {
        assertEquals(now, catalogMillis(now / 1000, true))
        assertEquals(now, catalogMillis(now / 1000))
        assertEquals(now, catalogMillis(now, true))
        assertEquals(now, catalogMillis(now * 1000))
        assertEquals(now, catalogMillis(now * 1000000))
        assertEquals(0L, catalogMillis(-1))
        val old = row("read.pdf", now - 100).copy(time = now + 200)
        val modified = row("modified.pdf")
        val download = row("download.apk", 0).copy(added = now + 1)
        val invalid = row("invalid", Long.MAX_VALUE).copy(added = -1)
        val broken = row("valid-added", Long.MAX_VALUE).copy(added = now - 50)
        val files = listOf(old, invalid, download, modified, broken, row("zero", 0))
        assertEquals(listOf(download, modified, broken, old), recentFiles(files))
        assertEquals(old.uri, recentFiles(files + old.copy(modified = now + 2), 1).single().uri)
        assertEquals(emptyList<Item>(), recentFiles(files, 0))
        val tied = listOf(row("b"), row("a"), row("sub/a"))
        assertEquals(recentFiles(tied), recentFiles(tied.reversed()))
    }

    @Test fun openingDoesNotChangeOrderAndRealWriteDoes() = runBlocking {
        val dir = tmp.newFolder("recent").canonicalFile
        val volume = Volume("Internal storage", dir, 0, 0, "external_primary")
        val a = File(dir, "a.pdf").apply { writeText("old"); check(setLastModified(now - 60000)) }
        val b = File(dir, "b.pdf").apply { writeText("new"); check(setLastModified(now)) }
        fun latest() = recentFiles(listOfNotNull(a.sharedEntry(volume), b.sharedEntry(volume))).first().name
        assertEquals("b.pdf", latest())
        assertEquals("old", a.readText())
        assertEquals("b.pdf", latest())
        a.appendText(" real change")
        assertEquals("a.pdf", latest())
    }

    @Test fun datesTabsAndPreviewShareTheSameSnapshot() = runBlocking {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2025, 5, 6)
        val t = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val files = listOf(row("Download/one.pdf", t), row("Other/two.pdf", t - 1),
            row("Download/three.pdf", t - 86400001), row("Other/old.pdf", t - 900000000))
        val media = files.first().copy(uri = "content://media/external/file/2", added = t + 1)
        val pages = listOf(CatalogPage(files, false))
        val views = FileViews()
        suspend fun snapshot() = views.recent(listOf(media), pages, false, emptyMap())
        val listing = snapshot()
        assertEquals(4, listing.files.size)
        assertEquals(2, listing.tabs.size)
        assertEquals(2, listing.rows("external_primary:Download").size)
        assertEquals(listing.files.take(3), snapshot().rows("").take(3))
        val groups = recentGroups(listing.files, today, zone)
        assertEquals("Today", groups[0].first)
        assertEquals("Yesterday", groups[1].first)
        assertTrue(groups[2].first.contains("2025"))
        assertEquals(4, groups.flatMap { it.second }.size)
        val stale = media.copy(location = "external_primary:missing.pdf")
        assertTrue(categoryItems(listOf(stale), listOf(CatalogPage(emptyList(), false, false,
            "external_primary")), false, "Recent").isEmpty())
    }

    @Test fun nestedMarkersHiddenAndManagedMedia() = runBlocking {
        val root = tmp.newFolder("volume").canonicalFile
        val drive = Volume("Phone", root, 0, 0, "external_primary")
        val paths = listOf(
            "Download/private/.nomedia", "Download/private/a/b/hidden.jpg",
            "Download/private/a/b/sound.mp3", "Download/private/a/clip.mp4",
            "Download/private/keep.pdf", "Download/private/keep.zip",
            "Download/.dotted/show.pdf", "Download/cache/discard.jpg",
            "Download/.thumbnails/secret.jpg", "Download/file.tmp", "Download/work.crdownload",
            "Android/data/dev.prism/files/recycle-folders/trash.jpg", ".Trash/trash.jpg",
            "Download/.prism-restore-123/secret.jpg", "Download/.trashed-17-photo.png",
            "Android/media/com.whatsapp/WhatsApp/Images/chat.jpg",
            "Android/media/com.whatsapp/WhatsApp/Stickers/kept.webp",
            "WhatsApp/Media/a.jpg", "Pictures/Saved/sticker.webp",
            "Android/media/another.app/store/picture.jpg", "DCIM/negative.jpg",
        )
        paths.forEach { path -> File(root, path).apply { parentFile!!.mkdirs(); writeText("fixture") } }
        val index = CategoryIndex(RuntimeEnvironment.getApplication(), listOf(drive), emptyList(), true)
        index.load(flowOf(1))
        val pages = index.pages.map { it.value }
        fun indexed(path: String) = row(path, type = "image/webp").copy(uri = "content://media/$path")
        val published = listOf(indexed(paths[16]), indexed(paths[17]), indexed(paths[1]),
            indexed(paths.last()).copy(unindexed = true))
        for (hidden in listOf(true, false)) {
            suspend fun names(category: String) =
                categoryItems(published, pages, hidden, category).filterNot { it.folder }.map { it.name }.toSet()
            val docs = if (hidden) setOf("keep.pdf", "show.pdf") else setOf("keep.pdf")
            val media = setOf("kept.webp", "sticker.webp", "a.jpg")
            assertEquals(media, names("Images"))
            assertEquals(emptySet<String>(), names("Audio"))
            assertEquals(emptySet<String>(), names("Videos"))
            assertEquals(docs, names("Documents"))
            assertEquals(setOf("keep.zip"), names("Archives"))
            assertEquals(docs + "keep.zip", names("Downloads"))
            for (category in listOf("Search", "Recent"))
                assertEquals(media + docs + "keep.zip", names(category))
        }
        val manual = requireNotNull(File(root, paths[1]).sharedEntry(drive))
        assertTrue(fileVisible(manual, false))
        paths.forEach { assertEquals("fixture", File(root, it).readText()) }
    }

    @Test fun aliasesAndOverlaysCannotBypassExclusions() = runBlocking {
        val marker = row("Pictures/.nomedia")
        val item = row("Pictures/A/jpeg.jpg", type = "image/jpeg")
        val roots = listOf(CatalogPage(listOf(marker), false))
        val edits = mapOf(item.location to item)
        for (category in listOf("Search", "Images", "Recent")) {
            assertTrue(categoryItems(emptyList(), roots, true, category, edits).isEmpty())
        }
        assertTrue(categoryItems(listOf(row("bad").copy(uri = "")), emptyList(), true, "Recent").isEmpty())
    }

    @Test fun cachedTreeRespondsToAddedMarkerAndNewFiles() = runBlocking {
        val root = tmp.newFolder("updated").canonicalFile
        val pictures = File(root, "Pictures").apply { mkdir() }
        File(pictures, "first.jpg").writeText("sample")
        val index = CategoryIndex(RuntimeEnvironment.getApplication(),
            listOf(Volume("Internal", root, 0, 0)), emptyList(), false)
        suspend fun names(revision: Int): List<String> {
            index.load(flowOf(revision))
            return categoryItems(emptyList(), index.pages.map { it.value }, false, "Recent").map { it.name }
        }
        assertEquals(listOf("first.jpg"), names(1))
        val marker = File(pictures, ".nomedia").apply { writeText("") }
        File(pictures, "report.pdf").writeText("test")
        check(pictures.setLastModified(now))
        assertEquals(listOf("report.pdf"), names(2))
        check(marker.delete())
        check(pictures.setLastModified(now + 10000))
        assertEquals(setOf("first.jpg", "report.pdf"), names(3).toSet())
    }
}
