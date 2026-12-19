package dev.prism

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class V2Test {
    @Test
    fun independentGrants() {
        assertEquals(LibraryAccess.None, accessFor(false, false, false))
        assertEquals(LibraryAccess.Limited, accessFor(false, false, true))
        assertEquals(LibraryAccess.Limited, accessFor(false, true, false))
        assertEquals(LibraryAccess.Limited, accessFor(true, false, true))
        assertEquals(LibraryAccess.Full, accessFor(true, true, true))
    }

    @Test
    fun rootsAndEscapes() {
        val root = Files.createTempDirectory("volume").toFile().canonicalFile
        try {
            for (name in
                listOf("DCIM/Camera", "Android/media/files", ".hidden", "Android/database")) {
                assertTrue(allowedPath(root, File(root, name)))
            }
            for (name in
                listOf("../escape", "Android/data/test", "ANDROID/OBB/test", "Android/sandbox")) {
                assertFalse(allowedPath(root, File(root, name)))
            }
            val link = File(root, "alias")
            Files.createSymbolicLink(link.toPath(), requireNotNull(root.parentFile).toPath())
            assertFalse(allowedPath(root, link))
            assertFalse(allowedPath(root, File(root.absolutePath + "-sibling")))
            link.delete()
        } finally {
            root.delete()
        }
    }

    @Test
    fun categories() {
        val i = Item("test", "LOG.PDF", "application/pdf", 1500, 1)
        assertTrue(fileCategory(i, "Documents", false))
        assertFalse(fileCategory(i, "Favorites", false))
        assertTrue(fileCategory(i.copy(folder = true), "Favorites", true))
        assertTrue(fileCategory(i.copy(name = "backup.zip"), "Archives", false))
        assertFalse(fileCategory(i, "Images", true))
    }
}
