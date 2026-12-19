package dev.prism

import android.provider.DocumentsContract as Docs
import java.io.File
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
class TransferValidationTest {
    @get:Rule val temp = TemporaryFolder()
    private val roots by lazy { listOf("0", "ABCD-1234", "FA34-22BE").map { temp.newFolder(it) } }
    private val store by lazy {
        TransferStorage(
            RuntimeEnvironment.getApplication(),
            roots.mapIndexed { index, f ->
                Volume(
                    f.name,
                    f,
                    10000000,
                    20000000,
                    if (index == 0) "external_primary" else f.name,
                )
            },
        )
    }

    private fun engine(move: Boolean) = Transfers(store, move, TransferLog(temp.root))

    @Test
    fun singleFilesBothWaysAndOnSameDrive() = runBlocking {
        for (a in roots) for (b in roots) for (move in listOf(true, false)) {
            val dir = File(a, "From ${b.name} $move").apply { mkdir() }
            val dest = File(b, "To ${a.name} $move").apply { mkdir() }
            val src = File(dir, "Report + #1 %2F हिंदी.txt").apply { writeText("ordinary") }
            val result = engine(move).run(listOf(store.local(src)), store.local(dest))
            assertEquals(move, result.files.single().removed)
            assertEquals(!move, src.exists())
            assertEquals("ordinary", File(dest, src.name).readText())
            if (!move) assertEquals("ordinary", src.readText())
        }
    }

    @Test
    fun consecutiveSingleFileCopy() = runBlocking {
        val src = File(roots.first(), "ordinary.txt").apply { writeText("unchanged") }
        val copy = engine(false)
        for (root in roots) {
            val dir = File(root, "Copies").apply { mkdir() }
            val result = copy.run(listOf(store.local(src)), store.local(dir))
            assertEquals("unchanged", File(dir, src.name).readText())
            assertEquals(1, result.files.size)
            assertEquals("unchanged", src.readText())
        }
    }

    @Test
    fun consecutiveSingleFileMove() = runBlocking {
        val move = engine(true)
        var src = File(roots.first(), "ordinary.txt").apply { writeText("payload") }
        for (root in roots + roots.first()) {
            val dir = File(root, "Round ${src.parentFile!!.name}").apply { mkdir() }
            val result = move.run(listOf(store.local(src)), store.local(dir))
            assertFalse(src.exists())
            assertTrue(result.files.single().removed)
            src = File(dir, src.name)
            assertEquals("payload", src.readText())
        }
    }

    @Test
    fun threeSiblingFoldersCopyAndMove() = runBlocking {
        val dirs =
            listOf("Prism21", "Prism25", "Prism-V2").map { File(roots[0], it).apply { mkdir() } }
        File(dirs[0], "nested & more").mkdir()
        File(dirs[0], "nested & more/1.txt").writeText("one")
        File(dirs[1], "photo.jpg").writeText("two")
        // Android hides these records from the user-facing source list.
        val hidden = File(dirs[1], ".trashed-1900000000-gone.jpg").apply { writeText("protected") }
        val pending = File(dirs[1], ".pending-1900000000-camera.jpg").apply { writeText("pending") }
        for (move in listOf(false, true)) {
            val dest = if (move) roots[1] else roots[2]
            val result = engine(move).run(dirs.map(store::local), store.local(dest))
            assertEquals("one", File(dest, "Prism21/nested & more/1.txt").readText())
            assertEquals("two", File(dest, "Prism25/photo.jpg").readText())
            assertTrue(File(dest, "Prism-V2").isDirectory)
            assertEquals(listOf("photo.jpg"), File(dest, "Prism25").list()!!.toList())
            assertEquals(!move, dirs[0].exists())
            assertEquals(2, result.skipped)
            assertEquals(if (move) 1 else 0, result.retained)
            assertEquals("protected", hidden.readText())
            assertEquals("pending", pending.readText())
        }
    }

    @Test
    fun duplicateSelectionCannotMoveEvenOneSource() = runBlocking {
        val src = File(roots[0], "file.txt").apply { writeText("data") }
        val item = store.local(src)
        val error =
            runCatching { engine(true).run(listOf(item, item), store.local(roots[1])) }
                .exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("twice"))
        assertTrue(src.exists())
        assertTrue(roots[1].list()!!.isEmpty())
    }

    @Test
    fun aliasesAndAncestorsFailBeforeWriting() = runBlocking {
        val dir = File(roots[0], "Prism").apply { mkdir() }
        val file = File(dir, "file.txt").apply { writeText("data") }
        val parent = store.local(dir)
        val child = store.local(file)
        val alias =
            child.copy(
                uri =
                    Docs.buildDocumentUriUsingTree(
                            Docs.buildTreeDocumentUri(EXTERNAL, "primary:Prism"),
                            "primary:Prism/file.txt",
                        )
                        .toString()
            )
        val dst = store.local(roots[1])
        for (move in listOf(false, true)) {
            suspend fun rejected(items: List<Item>, target: Item, reason: String) {
                val e = runCatching { engine(move).run(items, target) }.exceptionOrNull()
                assertTrue(e?.message, e?.message.orEmpty().contains(reason))
            }
            rejected(listOf(alias, child), dst, "twice")
            rejected(listOf(child, parent), dst, "inside another")
            rejected(listOf(parent), parent, "itself")
            val inner = File(dir, "nested").apply { mkdir() }
            rejected(listOf(parent), store.local(inner), "inside the selected")
            assertTrue(roots[1].list()!!.isEmpty())
            assertEquals("data", file.readText())
        }
    }

    @Test
    fun externalDocumentPathsAndOpaqueIds() {
        fun key(id: String, auth: String = EXTERNAL) =
            Docs.buildDocumentUriUsingTree(
                    Docs.buildTreeDocumentUri(auth, id.substringBefore(':') + ":"),
                    id,
                )
                .documentKey()
        assertEquals("external_primary:Prism21/a%2Fb #.txt", key("PRIMARY://Prism21//a%2Fb #.txt/"))
        assertEquals("abcd-1234:Prism21", key("ABCD-1234:Prism21"))
        assertFalse(under(key("primary:Prism210"), key("primary:Prism21")))
        assertFalse(under(key("ABCD-1234:Prism21/child"), key("primary:Prism21")))
        assertTrue(under(key("abcd-1234:Prism21/child"), key("ABCD-1234:Prism21")))
        assertTrue(runCatching { key("primary:Prism21/../Prism25") }.isFailure)
        assertNotEquals(key("id:12//3", "one"), key("id:12/3", "one"))
        assertNotEquals(key("123", "one"), key("123", "two"))
        val root = treeFolder(Docs.buildTreeDocumentUri(EXTERNAL, "primary:Prism21"))
        val child = treeFolder(Docs.buildTreeDocumentUri(EXTERNAL, "primary:Prism21/child"))
        val card = treeFolder(Docs.buildTreeDocumentUri(EXTERNAL, "ABCD-1234:Prism21/child"))
        assertTrue(store.descendant(root, child))
        assertFalse(store.descendant(root, card))
    }

    @Test
    fun mixedSelectionIdenticalRelativePathsAndConflict() = runBlocking {
        val folder = File(roots[0], "Prism21").apply { mkdir() }
        File(folder, "nested.txt").writeText("inside")
        val files = roots.take(2).map { File(it, "a+b.txt").apply { writeText(it.name) } }
        val original = files + folder
        val dest = store.local(roots[2])
        val tx =
            Transfers(store, true, TransferLog(temp.root)) { clash ->
                assertFalse(clash.replace)
                Choice(Collision.Both)
            }
        val r = tx.run(original.map(store::local), dest)
        assertEquals(3, r.files.count { it.removed })
        assertTrue(original.none { it.exists() })
        assertEquals("0", File(roots[2], "a+b.txt").readText())
        assertEquals("ABCD-1234", File(roots[2], "a+b (2).txt").readText())
        assertEquals("inside", File(roots[2], "Prism21/nested.txt").readText())
    }

    @Test
    fun failedPlanCreatesNothingAndCanRetry() = runBlocking {
        val tx = engine(true)
        val parent = store.local(roots[0])
        val item = File(roots[0], "ordinary.txt").apply { writeText("first") }
        val original = store.local(item)
        val reserved = File(roots[0], ".pending-17-locked").apply { writeText("system") }
        assertTrue(
            runCatching { tx.run(listOf(original, store.local(reserved)), parent, "New") }.isFailure
        )
        assertFalse(File(roots[0], "New").exists())
        assertEquals("first", item.readText())
        assertTrue(runCatching { tx.run(listOf(original), parent) }.isFailure)
        val retry = tx.run(listOf(original), parent, "New")
        assertTrue(retry.files.single().removed)
        assertEquals("first", File(roots[0], "New/ordinary.txt").readText())
        assertEquals("system", reserved.readText())
    }

    @Test
    fun opaqueProviderCycleCannotReenterPlan() = runBlocking {
        val source = treeFolder(Docs.buildTreeDocumentUri("opaque", "folder"))
        val cyclic =
            object : TransferStorage(RuntimeEnvironment.getApplication(), store.disks) {
                override suspend fun children(dir: Item) = listOf(source)
            }
        val target = store.local(roots[0])
        val failure = runCatching {
            Transfers(cyclic, true, TransferLog(temp.root)).run(listOf(source), target)
        }
        assertTrue(failure.exceptionOrNull()?.message.orEmpty().contains("listed twice"))
        assertTrue(roots[0].list()!!.isEmpty())
    }
}
