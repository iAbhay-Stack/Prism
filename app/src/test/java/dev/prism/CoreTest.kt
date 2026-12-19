package dev.prism

import java.time.*
import javax.crypto.*
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private val today = LocalDate.of(2026, 12, 12)
    private val photo =
        Item(
            "a",
            "Screenshot.png",
            "image/png",
            3,
            today.minusWeeks(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )

    @Test
    fun screenshots() {
        assertTrue(matches(photo, "Screenshots from last week", today = today))
        assertTrue(matches(photo, "Screenshots containing exam", "Exam tomorrow"))
        assertTrue(matches(photo, "Photos from December"))
        assertFalse(matches(photo, "Videos from yesterday"))
    }

    @Test
    fun pdf() {
        val pdf = photo.copy(name = "sheet.pdf", type = "application/pdf")
        assertFalse(matches(pdf, "PDF files larger than 10 MB"))
        assertTrue(matches(pdf.copy(bytes = 10485761), "PDF files larger than 10 MB"))
    }

    @Test
    fun paths() {
        listOf("../x", "/root", "x/../../a", "x\\evil", "C:/abs", "x//file", "x/./a", "\u0000")
            .forEach { path ->
                assertThrows(IllegalArgumentException::class.java) { archivePath(path) }
            }
        assertEquals(listOf("folder", "image.jpg"), archivePath("folder/image.jpg"))
    }

    @Test
    fun collision() {
        val files =
            listOf(
                photo,
                photo.copy(uri = "b"),
                photo.copy(uri = "c"),
                photo.copy(uri = "d", bytes = 4),
            )
        val result =
            duplicates(files) {
                check(it.uri != "d")
                (if (it.uri == "b") "xyz" else "abc").byteInputStream()
            }
        assertEquals(listOf(files[2]), result)
        assertTrue(duplicates(emptyList()) { error("read") }.isEmpty())
    }

    @Test
    fun interrupted() {
        assertThrows(java.io.EOFException::class.java) {
            duplicates(listOf(photo, photo.copy(uri = "b"))) { "ab".byteInputStream() }
        }
    }

    @Test
    fun authenticated() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val plain = "secret".toByteArray()
        val data = seal(key, "one", plain)
        assertArrayEquals(plain, unseal(key, "one", data))
        assertFalse(data.contentEquals(seal(key, "one", plain)))
        assertThrows(AEADBadTagException::class.java) { unseal(key, "two", data) }
        data[14]++
        assertThrows(AEADBadTagException::class.java) { unseal(key, "one", data) }
    }
}

class EdgeTest {
    @Test
    fun largeStream() {
        val data = ByteArray(2 * 1024 * 1024 + 1) { it.toByte() }
        val item = Item("first", "a", "binary", data.size.toLong(), 0)
        val other = item.copy(uri = "second")
        assertEquals(listOf(other), duplicates(listOf(item, other)) { data.inputStream() })
        assertEquals(emptyList<Item>(), duplicates(listOf(item, item)) { error("repeated") })
    }

    @Test
    fun malformedNames() {
        listOf("", ".", "..", "\r", "a/b", "a\\b").forEach {
            assertThrows(IllegalArgumentException::class.java) { safeName(it) }
        }
        assertEquals("résumé.pdf", safeName("résumé.pdf"))
        assertThrows(IllegalArgumentException::class.java) { archivePath("d/".repeat(34)) }
    }

    @Test
    fun dateBoundary() {
        val monday = java.time.LocalDate.of(2026, 12, 7)
        fun item(day: java.time.LocalDate) =
            Item(
                "1",
                "Screen_shot",
                "video/mp4",
                5,
                day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
            )
        assertFalse(matches(item(monday), "last week", today = monday))
        assertTrue(matches(item(monday.minusDays(1)), "videos from yesterday", today = monday))
        assertTrue(matches(item(monday.minusDays(7)), "screenshots from last week", today = monday))
    }
}
