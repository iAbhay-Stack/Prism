package dev.prism

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraDestinationTest {
    @get:Rule val temp = TemporaryFolder()

    private fun media(folder: String, n: Int, video: Boolean = false): Item {
        val name = if (video) "same.mp4" else "same.jpg"
        return Item("content://media/external/file/$n", name,
            if (video) "video/mp4" else "image/jpeg", 24, n.toLong(), location = "$folder/$name")
    }

    private fun tiles(items: List<Item>) = albumDestinations(albums(items, emptyMap(), emptySet(), true))

    @Test fun equivalentCameraFoldersUsePhotosIdentityAndCountUniqueFiles() {
        val first = media("primary:DCIM/Camera", 1)
        val alias = media("external_primary:DCIM/Camera", 2)
        val second = media("external_primary:Pictures/camera", 3)
        val latest = media("external_primary:Trips/CAMERA", 4, video = true)
        val records = listOf(first, alias, second, latest, latest, second.copy(location = "primary:Stale/Camera/same.jpg"))
        val tile = tiles(records).single()
        assertEquals(first.collectionId(), tile.id)
        assertEquals("Camera", tile.name)
        assertEquals("2 photos · 1 video", tile.label)
        assertEquals(latest, tile.cover)
        assertEquals(3, tile.members.size)
        assertNull(tile.resolve(null))
        assertNull(tile.resolve("external_primary:Other/Camera"))
        assertNull(tile.resolve("card:DCIM/Camera"))
        assertEquals(second, tile.resolve("external_primary:Pictures/camera")?.cover)
        assertEquals("external_primary:DCIM/Camera", tiles(listOf(first, alias)).single().resolve(null)?.folder)
    }

    @Test fun cameraDestinationsRespectVolumeAndBadgeEvidence() {
        val records = listOf(
            media("primary:DCIM/Camera", 1), media("ABCD-1234:Photos/CAMERA", 2),
            media("abcd-1234:DCIM/camera", 3), media("usb:SD card/Camera", 4),
            media("ABCD-5678:Pictures/camera", 5),
        )
        val cards = setOf("abcd-1234", "abcd-5678")
        val result = tiles(records)
        assertEquals(4, result.size)
        assertEquals(records.map { it.collectionId() }.toSet(), result.map { it.id }.toSet())
        assertEquals(2, result.count { onCard(requireNotNull(it.badgeLocation), cards) })
        assertEquals(3, result.mapNotNull { it.hint }.distinct().size)
        assertTrue(result.all { it.name == "Camera" })
        val firstCard = result.single { it.id == "album:abcd-1234:camera" }
        assertNull(firstCard.resolve("external_primary:DCIM/Camera"))
        assertEquals(2, firstCard.members.size)
        assertFalse(onCard(requireNotNull(firstCard.badgeLocation), emptySet()))
        assertEquals(result.map { it.id }, tiles(records.reversed()).map { it.id })
        val phoneAndUsb = tiles(listOf(records.first(), records[3]))
        assertNull(phoneAndUsb.first().displayHint(cards))
        assertEquals("External storage", phoneAndUsb.last().displayHint(cards))
        assertNull(tiles(listOf(records[1])).single().displayHint(cards))
    }

    @Test fun nonCameraFoldersAndVirtualAlbumsAreUnchanged() {
        val items = listOf(media("primary:Trip/Family", 1), media("primary:Photos/FAMILY", 2),
            media("primary:camera", 3), media("primary:Apple", 4), media("primary:Camera Roll", 5))
        val result = tiles(items)
        // Code 21 breaks equal-title ties by full folder key (Photos before Trip).
        assertEquals(listOf("Apple", "Camera", "Camera Roll", "FAMILY", "Family"), result.map { it.name })
        assertTrue(result.all { it.resolve(null) != null })
        assertEquals(2, result.count { it.hint != null })
        val virtual = albumDestinations(albums(items, emptyMap(), setOf("camera"), false)).single()
        assertEquals("camera", virtual.name)
        assertNull(virtual.badgeLocation)
        assertNull(virtual.resolve(null)?.folder)
        assertEquals("custom:camera", virtual.id)
    }

    @Test fun copyPhotoToChosenCameraFolder() = verifyTransfer(move = false)

    @Test fun moveVideoToChosenCameraFolder() = verifyTransfer(move = true)

    private fun verifyTransfer(move: Boolean) = runBlocking {
        val roots = listOf(temp.newFolder("Phone"), temp.newFolder("Card"))
        val volumes = roots.mapIndexed { n, f ->
            Volume(f.name, f, 10_000_000, 20_000_000, if (n == 0) "external_primary" else "abcd-1234")
        }
        val store = TransferStorage(RuntimeEnvironment.getApplication(), volumes)
        val folders = roots.flatMap { root ->
            listOf("DCIM/Camera", "Pictures/camera").map { File(root, it).apply { mkdirs() } }
        }
        val initial = folders.map { dir -> File(dir, "same.jpg").apply { writeText("original") } }
        val source = File(roots.first(), if (move) "clip.mp4" else "image.jpg").apply { writeText("test data") }
        val input = store.local(source)
        val volume = if (move) "abcd-1234" else "external_primary"
        val target = folders[if (move) 2 else 1]
        val id = logicalAlbum(volume, "Camera")
        val before = tiles(initial.map(store::local) + input).single { it.id == id }
        assertNull(before.resolve(null))
        val selectedKey = store.local(target).location
        val selected = requireNotNull(before.resolve(selectedKey))
        val dir = requireNotNull(store.directory(requireNotNull(selected.folder), emptyList()))
        assertEquals(selectedKey, dir.place())
        val txn = Transfers(store, move, TransferLog(temp.root))
        val delivered = txn.run(listOf(input), dir).files.single()
        assertEquals(move, delivered.removed)
        assertEquals(!move, source.exists())
        assertEquals("test data", File(target, source.name).readText())
        assertTrue(folders.filterNot { it == target }.none { File(it, source.name).exists() })
        assertTrue(initial.all { it.readText() == "original" })
        val refreshed = folders.flatMap { it.listFiles()!!.map(store::local) }
        val after = tiles(refreshed + delivered.target)
        assertEquals(3, after.single { it.id == id }.members.sumOf { it.count })
        assertEquals(2, after.single { it.id != id }.members.sumOf { it.count })
        assertEquals(3, PhotoIndex(uniquePhotos(refreshed)).items(id).size)
    }
}
