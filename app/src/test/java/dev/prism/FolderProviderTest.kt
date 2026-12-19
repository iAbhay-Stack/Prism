package dev.prism

import android.app.Application
import android.content.*
import android.database.MatrixCursor
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract as D
import java.io.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

// Exercise ContentResolver and DocumentsContract with a disposable tree.
// The provider simulates removable storage, including loss of rename support.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FolderProviderTest {
    @get:Rule val temp = TemporaryFolder()
    private val app: Application
        get() = RuntimeEnvironment.getApplication()

    private val authority = "test.prism.removable"
    val tree = D.buildTreeDocumentUri(authority, "root")
    val root by lazy { temp.newFolder("root") }
    private val drive by lazy { temp.newFolder("drive") }
    private var failReplacement = false

    private fun file(uri: Uri) =
        File(temp.root, D.getDocumentId(uri)).also {
            check(it.canonicalFile.toPath().startsWith(root.toPath()))
        }

    @Before
    fun fixture() {
        val provider =
            object : ContentProvider() {
                override fun onCreate() = true

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    args: Array<out String>?,
                    sort: String?,
                ) =
                    MatrixCursor(projection!!).apply {
                        val f = file(uri)
                        val entries =
                            if (uri.lastPathSegment == "children") f.listFiles()!!.toList()
                            else listOf(f)
                        for (child in entries) addRow(
                            projection.map {
                                when (it) {
                                    "document_id" -> child.relativeTo(temp.root).path
                                    "_display_name" -> child.name
                                    "_size" -> child.length()
                                    "mime_type" ->
                                        if (child.isDirectory) D.Document.MIME_TYPE_DIR
                                        else "text/plain"
                                    "flags" -> D.Document.FLAG_DIR_SUPPORTS_CREATE
                                    else -> child.lastModified()
                                }
                            }
                        )
                    }

                override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
                    val uri = extras!!.getParcelable("uri", Uri::class.java)!!
                    val f = file(uri)
                    val name = extras.getString("_display_name")
                    val result =
                        when (method) {
                            "android:createDocument" ->
                                File(f, safeName(name!!)).also {
                                    check(
                                        if (
                                            extras.getString("mime_type") ==
                                                D.Document.MIME_TYPE_DIR
                                        )
                                            it.mkdir()
                                        else it.createNewFile()
                                    )
                                }
                            "android:renameDocument" ->
                                File(f.parentFile, safeName(name!!)).also {
                                    if (failReplacement && f.name.endsWith("-report.txt"))
                                        throw SecurityException("provider declined")
                                    check(!it.exists() && f.renameTo(it))
                                }
                            "android:deleteDocument" -> {
                                check(f.delete())
                                return Bundle()
                            }
                            else -> error(method)
                        }
                    return Bundle().apply {
                        putParcelable(
                            "uri",
                            D.buildDocumentUriUsingTree(tree, result.relativeTo(temp.root).path),
                        )
                    }
                }

                override fun getType(uri: Uri) = "text/plain"

                override fun openFile(uri: Uri, mode: String) =
                    ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))

                override fun delete(uri: Uri, s: String?, args: Array<out String>?) =
                    error("unexpected")

                override fun update(
                    uri: Uri,
                    v: ContentValues?,
                    s: String?,
                    args: Array<out String>?,
                ) = 0

                override fun insert(uri: Uri, v: ContentValues?): Uri? = null
            }
        provider.attachInfo(
            app,
            android.content.pm.ProviderInfo().apply {
                authority = this@FolderProviderTest.authority
            },
        )
        ShadowContentResolver.registerProviderInternal(authority, provider)
    }

    @Test
    fun searchAndDestinationRespectTreeVisibility() = runBlocking {
        for (path in listOf("Public/Sub", ".hidden/Sub", ".trashed-test", "Android/data/Vault")) {
            File(root, path).apply { mkdirs() }.resolve("fixture.txt").writeText("test")
        }
        val store = TransferStorage(app, emptyList())
        val parent = store.pickerRoot(tree)
        val index = CategoryIndex(app, emptyList(), listOf(tree), true)
        index.load(kotlinx.coroutines.flow.flowOf(0))
        val pages = index.locations.map { it.state.value }
        assertFalse(pages.single().failed)
        for (hidden in listOf(false, true, false)) {
            val targets = store.pickerFolders(parent, hidden)
            assertEquals(hidden, targets.any { it.name == ".hidden" })
            assertFalse(targets.any { reserved(it.name) })
            val android = targets.single { it.name == "Android" }
            assertTrue(store.pickerFolders(android, hidden, listOf(parent, android)).isEmpty())
            val search = FileViews().inventory(emptyList(), pages, hidden, emptyMap())
            assertEquals(if (hidden) 2 else 1, search.count { it.name == "fixture.txt" })
            assertTrue(search.none { it.name == "Vault" })
            val sub = search.first { it.name == "Sub" }
            assertEquals(3, treeShortcut(sub, pages).lines().size)
        }
    }

    @Test
    fun removableRoundTripAndRollback() = runBlocking {
        val store =
            object : TransferStorage(app, listOf(Volume("Drive", drive, 1000000, 2000000))) {
                override fun allowed(dir: Item) = if (dir.direct) super.allowed(dir) else true
            }
        val log = TransferLog(temp.root)
        val target = treeFolder(tree)
        val input = File(drive, "report.txt").apply { writeText("new content") }
        val old = File(root, input.name).apply { writeText("earlier file") }
        fun transfer() = Transfers(store, false, log) { Choice(Collision.Replace) }
        failReplacement = true
        assertTrue(runCatching { transfer().run(listOf(store.local(input)), target) }.isFailure)
        assertEquals("earlier file", old.readText())
        assertEquals(1, root.list()!!.size)
        failReplacement = false
        transfer().run(listOf(store.local(input)), target)
        assertEquals("new content", old.readText())
        assertEquals(1, root.list()!!.size)
        assertTrue(input.exists())
        val folder = store.newFolder(target, "Backups")
        Transfers(store, true, log).run(listOf(store.local(input)), folder)
        assertFalse(input.exists())
        val from = store.children(folder).single()
        val moved = Transfers(store, true, log).run(listOf(from), store.local(drive))
        assertTrue(moved.files.single().removed)
        assertEquals("new content", input.readText())
        assertTrue(store.children(folder).isEmpty())
    }

    @Test
    fun shareMixedAsVerifiedZip() = runBlocking {
        val folder = File(root, "photos").apply { mkdir() }
        File(folder, "one.txt").writeText("one")
        File(folder, ".hidden").writeText("private")
        File(root, "two.txt").writeText("two")
        val items = app.contentResolver.children(treeFolder(tree).id)
        val shared = app.shareArchive(items) { _, _ -> }
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, shared.flags)
        val uri = shared.clipData!!.getItemAt(0).uri
        assertEquals("dev.prism.archives", uri.authority)
        val zip = File(app.cacheDir, "share-zips/" + uri.lastPathSegment)
        java.util.zip.ZipFile(zip).use { z ->
            assertEquals(3, z.size())
            for ((name, expected) in mapOf("photos/one.txt" to "one", "two.txt" to "two")) {
                assertEquals(
                    expected,
                    z.getInputStream(z.getEntry(name)).bufferedReader().use { it.readText() },
                )
            }
            assertNull(z.getEntry("photos/.hidden"))
        }
        assertTrue(zip.delete())
        assertTrue(runCatching { app.shareArchive(items + items) { _, _ -> } }.isFailure)
    }
}
