package dev.prism

import java.io.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransfersTest {
    @get:Rule val temp = TemporaryFolder()
    private val app
        get() = RuntimeEnvironment.getApplication()

    private val a by lazy { temp.newFolder("primary") }
    private val b by lazy { temp.newFolder("external") }
    private val volumes by lazy { listOf(a, b).map { Volume(it.name, it, 100000000, 200000000) } }
    private val storage by lazy { TransferStorage(app, volumes) }
    private val log by lazy { TransferLog(temp.root) }

    private fun put(name: String, dir: File = a, text: String = "prism") =
        File(dir, name).apply { writeText(text) }

    private fun engine(move: Boolean = true, mode: Collision = Collision.Skip) =
        Transfers(storage, move, log) { Choice(mode) }

    @Test
    fun nativeAndRecursive() = runBlocking {
        val folder = File(a, "Camera").apply { mkdir() }
        val nested = File(folder, "Trips").apply { mkdir() }
        val child = put("sample.mp4", nested)
        put(".hidden", folder)
        val dst = File(a, "target").apply { mkdir() }
        val item = storage.local(folder)
        for (bad in listOf(folder, nested, a)) assertTrue(
            runCatching { engine().run(listOf(item), storage.local(bad)) }.isFailure
        )
        assertTrue(runCatching { engine(false).run(listOf(item), storage.local(nested)) }.isFailure)
        engine(false).run(listOf(item), storage.local(b))
        assertTrue(child.exists())
        assertEquals("prism", File(b, "Camera/Trips/sample.mp4").readText())
        val delivered = engine().run(listOf(item), storage.local(dst))
        assertEquals(2, delivered.files.count { it.removed })
        assertTrue(File(dst, "Camera/.hidden").exists())
        assertFalse(folder.exists())
    }

    @Test
    fun streamedBulkCrossVolume() = runBlocking {
        val n = put("clip.mp4")
        n.outputStream().use { os ->
            val block = ByteArray(1024 * 1024) { it.toByte() }
            repeat(32) { os.write(block) }
        }
        val stamp = n.lastModified()
        val expected = digest(n.inputStream())
        val items = listOf(n, put("photo.jpg")).map(storage::local)
        val updates = mutableListOf<MeterState>()
        val delivery =
            Transfers(storage, true, log, { updates.add(it) }).run(items, storage.local(b))
        assertTrue(delivery.files.all { it.removed })
        assertFalse(n.exists())
        assertEquals(stamp, File(b, n.name).lastModified())
        assertEquals(expected, digest(File(b, n.name).inputStream()))
        assertEquals(33554437L, updates.last().bytes)
        assertEquals(2, updates.last().done)
        assertNull(log.pending())
        val back = engine(false).run(delivery.files.map { it.target }, storage.local(a))
        assertEquals(2, back.files.size)
        assertEquals(expected, digest(n.inputStream()))
        assertTrue(File(b, n.name).exists())
    }

    @Test
    fun collisions() = runBlocking {
        val input =
            listOf("a.jpg", "b.jpg").map {
                put(it, b, "old")
                storage.local(put(it))
            }
        val target = storage.local(b)
        var asked = 0
        val skip =
            Transfers(storage, true, log) {
                    asked++
                    Choice(Collision.Skip, true)
                }
                .run(input, target)
        assertEquals(2, skip.skipped)
        assertEquals(1, asked)
        assertEquals("old", File(b, "a.jpg").readText())
        engine(false, Collision.Both).run(input, target)
        assertEquals("prism", File(b, "a (2).jpg").readText())
        engine(true, Collision.Replace).run(input, target)
        assertEquals("prism", File(b, "a.jpg").readText())
        assertFalse(File(a, "a.jpg").exists())
        assertTrue(
            runCatching {
                    engine(false, Collision.Replace)
                        .run(listOf(storage.local(File(b, "a.jpg"))), target)
                }
                .isFailure
        )
    }

    @Test
    fun interruptionRetainsOriginals() = runBlocking {
        val source = put("input.jpg")
        val old = put(source.name, b, "protected")
        for (fault in listOf("unplugged", "revoked", "full", "corrupt", "cancel", "changed")) {
            val faulty =
                object : TransferStorage(app, volumes) {
                    override fun space(dir: Item) = if (fault == "full") 0L else super.space(dir)

                    override fun input(i: Item): InputStream {
                        if (i.name.endsWith(".part"))
                            when (fault) {
                                "unplugged" -> throw IOException("unmounted")
                                "revoked" -> throw SecurityException("revoked")
                                "corrupt" -> return "bad".byteInputStream()
                                "cancel" -> throw CancellationException()
                                "changed" -> old.writeText("another writer")
                            }
                        return super.input(i)
                    }
                }
            assertTrue(
                fault,
                runCatching {
                        Transfers(faulty, true, log) { Choice(Collision.Replace) }
                            .run(listOf(storage.local(source)), storage.local(b))
                    }
                    .isFailure,
            )
            assertEquals("prism", source.readText())
            assertEquals(if (fault == "changed") "another writer" else "protected", old.readText())
            assertEquals(1, b.list()!!.size)
        }
        log.mark("interrupted")
        assertEquals("interrupted", TransferLog(temp.root).pending())
        assertTrue(old.exists())
        log.clear()
        assertNull(log.pending())
    }

    @Test
    fun deletionRefusedAndChangedSource() = runBlocking {
        for (change in listOf(false, true)) {
            val input = put("video$change.mp4")
            val target = File(b, input.name)
            val faulty =
                object : TransferStorage(app, volumes) {
                    override fun remove(i: Item) = false

                    override fun input(i: Item): InputStream {
                        if (change && i.name.endsWith(".part")) input.writeText("other")
                        return super.input(i)
                    }
                }
            val tx = Transfers(faulty, true, log)
            val result = runCatching { tx.run(listOf(storage.local(input)), storage.local(b)) }
            assertEquals(change, result.isFailure)
            assertFalse(tx.result.files.single().removed)
            assertTrue(tx.result.summary(true).contains("originals kept"))
            assertEquals("prism", target.readText())
            assertEquals(if (change) "other" else "prism", input.readText())
        }
    }

    @Test
    fun mediaInventoryAfterMoveAndCopy() = runBlocking {
        val f = put("scene.mp4")
        val original = storage.local(f)
        val copied = engine(false).run(listOf(original), storage.local(b)).files.single().target
        assertEquals("video/mp4", copied.type)
        val pages = listOf(CatalogPage(listOf(original)))
        val edits = mutableMapOf<String, Item?>(copied.place() to copied)
        assertEquals(2, categoryItems(emptyList(), pages, false, "Videos", edits).size)
        val dest = File(b, "New Album").apply { mkdir() }
        val moved = engine(true).run(listOf(original), storage.local(dest)).files.single()
        assertTrue(moved.removed)
        edits[original.place()] = null
        edits[moved.target.place()] = moved.target
        val fresh = categoryItems(listOf(original), pages, false, "Videos", edits)
        assertEquals(setOf(copied, moved.target), fresh.toSet())
        val collections = albums(fresh, emptyMap(), emptySet(), true)
        assertEquals(2, collections.size)
        assertTrue(collections.any { it.name == "New Album" && it.videos == 1 })
        assertFalse(f.exists())
    }

    @Test
    fun cancelMidStreamAndProtectExisting() = runBlocking {
        val src = put("bulk.jpg").apply { writeBytes(ByteArray(500000) { it.toByte() }) }
        val old = put(src.name, b, "prior")
        val partial =
            object : TransferStorage(app, volumes) {
                override fun output(i: Item): OutputStream =
                    object : FilterOutputStream(super.output(i)) {
                        override fun write(bytes: ByteArray, offset: Int, n: Int) {
                            out.write(bytes, offset, n)
                            throw CancellationException("interrupted write")
                        }
                    }
            }
        val txn = Transfers(partial, true, log) { Choice(Collision.Replace) }
        val failed = runCatching { txn.run(listOf(storage.local(src)), storage.local(b)) }
        assertTrue(failed.exceptionOrNull() is CancellationException)
        assertTrue(txn.result.files.isEmpty())
        assertEquals(500000L, src.length())
        assertEquals("prior", old.readText())
        assertEquals(1, b.list()!!.size)
        assertNull(log.pending())
    }
}
