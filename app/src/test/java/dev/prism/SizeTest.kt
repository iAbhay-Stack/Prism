package dev.prism

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class SizeTest {
    @Test
    fun labelsAndRounding() {
        for ((bytes, label) in
            listOf(
                -1L to "Unknown size",
                0L to "0 B",
                450L to "450 B",
                999L to "999 B",
                1000L to "1 KB",
                850000L to "850 KB",
                999949L to "999.9 KB",
                999950L to "1 MB",
                500 * MB to "500 MB",
                1500 * MB to "1.5 GB",
                128000 * MB to "128 GB",
                1_000_000 * MB to "1 TB",
                Long.MAX_VALUE to "9,223,372 TB",
            )) assertEquals(label, sizeLabel(bytes, Locale.US))
        assertEquals("1,5 GB", sizeLabel(1500 * MB, Locale.GERMANY))
        assertEquals("1.5 GB", sizeLabel(1500 * MB, Locale.US))
    }

    @Test
    fun rawUsageAndLimits() {
        val disk = requireNotNull(capacity(32_000 * MB, 128_000 * MB))
        assertEquals(96_000 * MB, disk.used)
        assertEquals(.75f, disk.fraction, 0f)
        assertNull(capacity(1, 0))
        assertNull(capacity(-1, 100))
        assertEquals(0L, capacity(500, 100)?.used)
        assertEquals(1f, capacity(0, Long.MAX_VALUE)!!.fraction, 0f)
        val file = Item("uri", "item.pdf", "application/pdf", 10 * MB, 0)
        assertFalse(matches(file, "PDF files larger than 10 MB"))
        assertTrue(matches(file.copy(bytes = file.bytes + 1), "PDF files larger than 10 MB"))
        assertEquals(Long.MAX_VALUE, totalBytes(listOf(file, file.copy(bytes = Long.MAX_VALUE))))
    }
}
