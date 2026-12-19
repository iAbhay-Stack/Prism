package dev.prism

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlbumsTest {
    @Test
    fun emptyCountsCoversAndLocations() {
        assertTrue(albums(emptyList(), emptyMap(), emptySet(), false).isEmpty())
        val older =
            Item(
                "a",
                "a.png",
                "image/png",
                20L,
                10L,
                "Camera",
                location = "external_primary:DCIM/Camera/a.png",
            )
        val newer =
            Item("b", "b.mp4", "video/mp4", 30L, 20L, "Camera", location = "sd:DCIM/Camera/b.mp4")
        val entries = listOf(older, newer, newer)
        val notes = entries.associate { it.uri to Memo(it.uri, album = "Trip") }
        val list = albums(entries, notes, setOf("Empty"), false)
        assertNull(list.first().cover)
        assertEquals("Empty", list.first().label)
        assertEquals("1 photo · 1 video", list.last().label)
        assertEquals(newer, list.last().cover)
        assertEquals(2, albums(entries, notes, emptySet(), true).size)
        for (n in listOf("", "  ", ".", "..", "a/b", "All", " trip ", "a:b")) assertNotNull(
            nameProblem(n, listOf("Trip"), true)
        )
        assertNull(nameProblem("Friends", emptySet(), true))
    }

    @Test
    fun oldDatabasePersists() = runBlocking {
        val app: android.app.Application = RuntimeEnvironment.getApplication()
        fun open() = Room.databaseBuilder(app, Store::class.java, "upgrade27").build()
        suspend fun Store.runWith(block: suspend (Store) -> Unit) {
            try {
                block(this)
            } finally {
                close()
            }
        }
        val legacy = Memo("photo", true, "original note", "legacy", "Earlier")
        open().runWith { it.notes().save(legacy) }
        open().runWith { db ->
            val dao = db.notes()
            assertEquals(legacy, dao.observe().first().single())
            dao.updateSelection(listOf("photo", "video", "photo"), "Family")
            dao.updateSelection(listOf("video"), "Family")
            dao.changeKey("video", "moved")
        }
        open().runWith { db ->
            val notes = db.notes().observe().first()
            assertEquals(2, notes.size)
            assertEquals(legacy.copy(album = "Family"), notes.single { it.uri == "photo" })
            assertEquals("Family", notes.single { it.uri == "moved" }.album)
        }
    }
}
