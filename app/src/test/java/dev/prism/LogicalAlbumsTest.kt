package dev.prism

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlin.system.measureNanoTime
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogicalAlbumsTest {
    private fun photo(n: Int, folder: String, volume: String = "external_primary", video: Boolean = false): Item {
        val name = if (video) "clip.mp4" else "same.jpg"
        return Item("content://media/external/file/$n", name, if (video) "video/mp4" else "image/jpeg",
            100, n.toLong(), "Stale bucket", location = "$volume:$folder/$name")
    }
    private val internal = "album:external_primary:camera"
    private val camera = listOf(photo(1, "DCIM/Camera"), photo(3, "Other/camera"),
        photo(2, "Pictures/CAMERA", video = true))
    private fun complete(items: List<Item>) = CatalogPage(items, false, volume = "external_primary")
    private fun index(items: List<Item>) = PhotoIndex(uniquePhotos(items))

    @Test fun caseVariantsCombineAndPreserveTimeAndVideos() {
        val items = camera + photo(4, "Trips/aLPs") + photo(5, "Album/Alps") + photo(6, "zoo")
        val gallery = index(items)
        val rows = gallery.rows("All")
        assertEquals(standardAlbums, rows.take(5).map { it.id })
        assertEquals(listOf("Alps", "Camera", "zoo"), rows.drop(5).map { it.title })
        assertEquals(listOf(3L, 2L, 1L), gallery.items(internal).map { it.time })
        assertEquals(1, gallery.items("Videos").size)
        assertEquals(2, gallery.items("album:external_primary:alps").size)
        for (row in rows) assertEquals(gallery.items(row.id).size, row.count)
        assertEquals(rows, index(items.reversed()).rows("All"))
    }

    @Test fun volumesAndCardEvidenceStayIndependent() {
        val cards = setOf("abcd-1234", "abcd-5432")
        val media = camera + photo(4, "DCIM/CAMERA", "ABCD-1234") +
            photo(5, "Backup/Camera", "abcd-5432") + photo(6, "SD card/Camera", "USB")
        val gallery = index(media)
        val rows = gallery.rows("All").drop(5)
        assertEquals(4, rows.size)
        assertEquals(4, rows.map { it.title }.distinct().size)
        assertEquals(2, rows.count { onCard("${it.volume}:", cards) })
        assertEquals(3, gallery.items(internal).size)
        assertFalse(onCard("usb:SD card/Camera", cards))
        assertTrue(rows.none { ':' in it.title || '/' in it.title || "abcd" in it.title })
    }

    @Test fun duplicateDiscoveryPreservesDistinctPathsAndMemoUri() {
        val first = camera.first()
        val mirror = first.copy(uri = "content://dev.prism.shared/1", location = "primary:DCIM/Camera/same.jpg")
        val other = first.copy(uri = "content://dev.prism.shared/2", location = "external_primary:Pictures/Camera/same.jpg")
        val separate = other.copy(uri = "content://dev.prism.shared/3", location = "external_primary:Pictures/Camera/SAME.jpg")
        val pages = listOf(CatalogPage(emptyList(), false), complete(listOf(mirror, other, separate)))
        val items = uniquePhotos(listOf(first, first, first.copy(uri = "content://media/alternate")), pages)
        assertEquals(listOf(first, other, separate), items)
        val gallery = PhotoIndex(items, mapOf(first.uri to Memo(first.uri, favorite = true)))
        assertEquals(listOf(first), gallery.items("Favorites"))
        assertEquals(3, gallery.items(internal).size)
    }

    @Test fun missingPathUsesBucketWithoutInventingADestination() {
        assertEquals("external_primary:DCIM/Camera/p.jpg", mediaLocation("primary", "DCIM/Camera", "p.jpg"))
        assertEquals("", mediaLocation("card", null, "p.jpg"))
        val partial = camera.first().copy(location = "", album = "Camera", mediaVolume = "primary")
        val other = partial.copy(uri = "content://media/another")
        assertEquals(2, index(listOf(partial, other, other)).items(internal).size)
        assertTrue(albums(listOf(partial), emptyMap(), emptySet(), true).isEmpty())
    }

    @Test fun blockedAndUnpublishedRecordsCannotReenterThroughSupplement() {
        val marker = Item("content://dev.prism.shared/marker", ".nomedia", "", 0, 0,
            location = "external_primary:Pictures/.nomedia")
        val blocked = camera.last()
        val raw = listOf("Pictures/CAMERA", ".Hidden/Camera", "Android/data/app/Camera",
            "Android/media/app/Camera", ".prism-restore-1/Camera", "cache/Camera",
            ".Trash/Camera", "Private/Camera", "Public/Camera").mapIndexed { i, folder ->
                photo(10+i, folder).copy(uri = "content://dev.prism.shared/$i")
            }
        val negative = raw[7].copy(unindexed = true, uri = "content://media/negative")
        val files = CatalogPage(listOf(negative), false)
        val full = complete(raw + marker)
        assertEquals(listOf(raw.last()), uniquePhotos(listOf(blocked), listOf(files, full)))
        assertTrue(uniquePhotos(emptyList(), listOf(files.copy(failed = true), full)).isEmpty())
        assertTrue(uniquePhotos(emptyList(), listOf(files, full.copy(loading = true))).isEmpty())
    }

    @Test fun migrationReinsertionAndDeletionDoNotCrossVolumes() {
        val prefs = mutablePreferencesOf(collectionKey to "folder:AbCd-1234:Backup/CAMERA")
        val id = savedCollection(prefs)
        assertEquals("album:abcd-1234:camera", id)
        prefs[collectionKey] = id
        val card = photo(10, "DCIM/Camera", "abcd-1234")
        assertEquals(listOf(card), index(camera + card).items(savedCollection(prefs)))
        assertEquals(0, index(camera).rows(id).single { it.id == id }.count)
        assertFalse(confirmedMissing(id, listOf(complete(emptyList()))))
        val page = CatalogPage(emptyList(), false, volume = "abcd-1234")
        assertFalse(confirmedMissing(id, listOf(page.copy(failed = true))))
        assertFalse(confirmedMissing(id, listOf(page.copy(loading = true))))
        assertFalse(confirmedMissing(id, listOf(page.copy(items = listOf(
            card.copy(folder = true, location = "abcd-1234:Another/camera"))))))
        assertEquals(listOf(card), index(camera + card).items(savedCollection(prefs)))
    }

    @Test fun physicalDestinationsRemainExactAndIndividuallyLabeled() {
        val all = camera + photo(4, "DCIM/Camera", "ABCD-1234")
        val targets = albums(all, emptyMap(), emptySet(), physical = true)
        assertEquals(4, targets.size)
        assertEquals(4, targets.map { it.destinationHint }.distinct().size)
        for (album in targets) {
            assertEquals(folderOf(requireNotNull(album.cover).photoKey()), album.folder)
            assertEquals(1, album.count)
            assertFalse(requireNotNull(album.destinationHint).contains(':'))
        }
        assertEquals("external_primary:Pictures/CAMERA",
            targets.single { it.destinationHint == "Internal storage › Pictures" }.folder)
    }

    @Test fun countsAfterAddCopyMoveTrashRestoreAndRescan() {
        val original = camera.first()
        val copy = photo(4, "Copy/camera")
        val moved = photo(5, "Trips")
        fun count(records: List<Item>, removed: Map<String, Item?> = emptyMap()): Int {
            val gallery = PhotoIndex(uniquePhotos(records, changes = removed))
            val row = gallery.rows(internal).single { it.id == internal }
            assertEquals(gallery.items(internal).size, row.count)
            return row.count
        }
        assertEquals(1, count(listOf(original)))
        assertEquals(2, count(listOf(original, copy)))
        assertEquals(1, count(listOf(original, copy, moved), mapOf(original.location to null)))
        assertEquals(0, count(listOf(copy, moved), mapOf(copy.uri to null)))
        assertEquals(1, count(listOf(moved, copy, copy)))
        assertEquals(0, count(listOf(moved, copy), mapOf("external_primary:Copy/" to null)))
    }

    @Test fun tenThousandItemsAndOverlappingSources() {
        val items = List(10_000) { i -> photo(i, "Folder$i/" + if (i % 2 == 0) "Camera" else "CAMERA") }
        val duplicates = items.map { it.copy(uri = "content://dev.prism.shared/${it.time}") }
        val elapsed = measureNanoTime {
            val gallery = PhotoIndex(uniquePhotos(items, listOf(CatalogPage(emptyList(), false), complete(duplicates))))
            assertEquals(10_000, gallery.items(internal).size)
            assertEquals(10_000, gallery.rows("All").last().count)
            assertEquals(9999L, gallery.items(internal).first().time)
        }
        println("ALBUM_10K_US " + elapsed / 1000)
    }
}
