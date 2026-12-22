package dev.prism

import androidx.compose.ui.state.ToggleableState
import androidx.datastore.preferences.core.*
import java.io.File
import kotlin.system.measureNanoTime
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationUpgradeTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun image(n: Int) = Item("content://media/pic/$n", "Pic$n.jpg", "image/jpeg", 1024,
        1_750_000_000_000L, location = "external_primary:DCIM/Camera/Pic$n.jpg")

    @Test fun scrollBoundariesAndLabels() {
        for (count in listOf(0, 1, 2, 10_000)) {
            assertEquals(0, scrollTarget(-1f, count))
            assertEquals((count - 1).coerceAtLeast(0), scrollTarget(1.5f, count))
            assertTrue((0..100).map { scrollTarget(it / 100f, count) }.zipWithNext().all { it.first <= it.second })
        }
        assertEquals(0f, scrollFraction(0f, 0f))
        assertEquals(.5f, scrollFraction(1f, 1f))
        assertEquals(1f, scrollFraction(50f, 0f))
        val i = image(1)
        assertEquals("P", scrollLabel(i, SortField.Name))
        assertEquals(sizeLabel(1024), scrollLabel(i, SortField.Size))
        assertEquals("JPG", scrollLabel(i, SortField.Type))
        assertTrue(scrollLabel(i, SortField.Modified).contains("2025"))
        assertEquals("Unknown date", scrollLabel(i, SortField.Added))
        assertNull(GroupIndex(emptyList()).item(0))
        val labels = GroupIndex(listOf("Today" to List(5, ::image), "Yesterday" to listOf(image(5))))
        assertEquals(9, labels.count)
        assertEquals(image(0), labels.item(0))
        assertEquals(image(4), labels.item(6))
        assertEquals(image(5), labels.item(7))
        assertEquals(image(5), labels.item(8))
    }

    @Test fun cardIdentityAndMoves() {
        assertTrue(identifiesCard(false, true, false, ROOT_SD, "Travel", true))
        assertFalse(identifiesCard(true, true, false, ROOT_SD, "SD card", false))
        assertFalse(identifiesCard(false, false, false, ROOT_SD, "SD card", false))
        assertFalse(identifiesCard(false, true, true, 0, "SD card", false))
        assertFalse(identifiesCard(false, true, false, ROOT_USB, "SD card", false))
        assertFalse(identifiesCard(false, true, false, 0, "Unknown", false))
        assertFalse(identifiesCard(false, true, false, 0, "USB SD card", true))
        assertTrue(identifiesCard(false, true, false, 0, "SD card", false))
        val mounted = setOf("abcd-1234")
        val original = image(0).copy(location = "external_primary:SD card/photo.jpg")
        val moved = original.copy(location = storageKey("ABCD-1234", "Pictures/photo.jpg"))
        assertFalse(onCard(original.location, mounted))
        assertTrue(onCard(moved.location, mounted))
        assertFalse(onCard(moved.location, emptySet()))
        assertFalse(onCard(moved.copy(location = "usb:SD card/photo.jpg").location, mounted))
        assertTrue(onCard(moved.copy(folder = true).location, mounted))
    }

    @Test fun cleanAlbumNamesAndStableOrderingAcrossPickers() {
        val folders = listOf(
            "external_primary:DCIM/zoo", "external_primary:Pictures/Camera",
            "abcd-1234:DCIM/Camera", "external_primary:Pictures/apple",
            "external_primary:DCIM/Camera", "abcd-1234:", "external_primary:Pictures/Camera",
        )
        val media = folders.mapIndexed { i, key ->
            image(i).copy(album = key, location = key + (if (key.endsWith(':')) "" else "/") + "Pic$i.jpg")
        }
        val expected = listOf("apple", "Camera", "Camera", "Storage", "zoo")
        val entries = collections(media, emptyMap(), emptySet(), "All")
        assertEquals(standardAlbums, entries.take(standardAlbums.size).map { it.id })
        val rows = entries.drop(standardAlbums.size)
        assertEquals(expected, rows.map { it.title })
        assertEquals(rows, collections(media.reversed(), emptyMap(), emptySet(), "All").drop(standardAlbums.size))
        assertEquals(folders.map(::folderCollection).toSet(), rows.map { it.id }.toSet())
        val targets = albums(media.reversed(), emptyMap(), emptySet(), physical = true)
        assertEquals(listOf("apple", "Camera", "Camera", "Camera", "Storage", "zoo"), targets.map { it.name })
        assertEquals(folders.toSet(), targets.map { it.folder }.toSet())
        for (row in rows) {
            val members = media.filter { inCollection(it, null, row.id, 0) }
            assertEquals(folders.count { folderCollection(it) == row.id }, members.size)
            assertEquals(members.size, row.count)
        }
        assertEquals("Camera", collectionTitle("bucket:external_primary:DCIM/Camera/"))
        assertEquals("Camera", collectionTitle("bucket:/storage/emulated/0/DCIM/Camera"))
    }

    @Test fun collectionKeysSurvivePreferenceChangesAndUnmount() {
        val prefs = mutablePreferencesOf(intPreferencesKey("Columns") to 2)
        assertEquals("All", savedCollection(prefs))
        val phone = image(0)
        val card = image(1).copy(location = "card:DCIM/Camera/Pic1.jpg")
        val notes = mapOf(phone.uri to Memo(phone.uri, favorite = true, album = "Camera"))
        val id = requireNotNull(card.collectionId())
        val entries = collections(listOf(phone, card), notes, setOf("Empty"), id)
        assertEquals(3, entries.count { it.title == "Camera" })
        assertEquals(0, entries.single { it.id == "custom:Empty" }.count)
        assertEquals(1, entries.single { it.id == "Favorites" }.count)
        for (key in standardAlbums + listOf(id, "custom:Camera")) {
            prefs[collectionKey] = key
            assertEquals(key, savedCollection(prefs.toPreferences()))
        }
        assertEquals(2, prefs[intPreferencesKey("Columns")])
        assertTrue(inCollection(card, null, id, 0))
        assertFalse(inCollection(phone, notes[phone.uri], id, 0))
        assertTrue(inCollection(phone, notes[phone.uri], "custom:Camera", 0))
        assertFalse(confirmedMissing(id, emptyList()))
        val root = tmp.newFolder("card").canonicalFile
        val volume = Volume("Card", root, 0, 0, "card")
        val camera = File(root, "DCIM/Camera")
        fun snapshot() = listOf(CatalogPage(listOfNotNull(camera.sharedEntry(volume)), false, volume = "card"))
        assertTrue(camera.mkdirs())
        assertFalse(confirmedMissing(id, snapshot()))
        assertTrue(camera.delete())
        assertTrue(confirmedMissing(id, snapshot()))
        prefs[collectionKey] = "invalid"
        assertEquals("All", savedCollection(prefs))
    }

    @Test fun groupsPreserveUnrelatedSelectionsAndDragOrder() {
        val all = List(10000, ::image)
        val visible = all.filterIndexed { index, _ -> index % 2 == 0 }
        val other = listOf(image(10001))
        val chosen = androidx.compose.runtime.mutableStateMapOf<String, Unit>()
        toggleGroup(other, chosen)
        assertEquals(ToggleableState.Off, selectionState(visible, chosen))
        chosen[visible[1].uri] = Unit
        assertEquals(ToggleableState.Indeterminate, selectionState(visible, chosen))
        toggleGroup(visible, chosen)
        assertEquals(5001, chosen.size)
        assertEquals(ToggleableState.On, selectionState(visible, chosen))
        assertFalse(all[1].uri in chosen)
        val range = PhotoRange(visible.map(Item::uri), chosen, 0)
        range.move(4)
        range.move(1)
        assertTrue(visible[4].uri in chosen)
        assertFalse(visible[1].uri in chosen)
        toggleGroup(visible, chosen)
        toggleGroup(visible, chosen)
        assertEquals(setOf(other.single().uri), chosen.keys.toSet())
        chosen.clear()
        val elapsed = measureNanoTime {
            toggleGroup(all, chosen)
            assertEquals(10000, chosen.size)
            toggleGroup(all, chosen)
        }
        assertTrue(chosen.isEmpty())
        println("GROUP_10K_SELECT_CLEAR_US " + elapsed / 1000)
    }
}
