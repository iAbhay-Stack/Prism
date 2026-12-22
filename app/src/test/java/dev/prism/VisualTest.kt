package dev.prism

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.allViews
import androidx.datastore.preferences.core.*
import androidx.media3.ui.PlayerView
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-hdpi")
class VisualTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    // Robolectric shares the process-wide preferences delegate across activity fixtures.
    @Before
    fun startWithDefaultFilesLayout() {
        kotlinx.coroutines.runBlocking {
            rule.activity.settings.edit {
                it[setupDone] = true
                it.remove(intPreferencesKey("Theme"))
                it.remove(intPreferencesKey("Files"))
                it.remove(stringPreferencesKey("files.order"))
                it.remove(booleanPreferencesKey("files.descending"))
                it.remove(booleanPreferencesKey("files.foldersFirst"))
            }
        }
        rule.waitForIdle()
    }

    fun shot(name: String, waitForColor: Boolean = false) {
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.waitUntil(25000) {
            // Advance the paused Robolectric main queue for asynchronous Coil decodes.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(32))
            rule.runOnIdle { view.draw(android.graphics.Canvas(bitmap)) }
            !waitForColor ||
                (0 until bitmap.height step 15).sumOf { y ->
                    (0 until bitmap.width step 15).count { x ->
                        val c = bitmap.getPixel(x, y)
                        android.graphics.Color.red(c) - android.graphics.Color.blue(c) > 55
                    }
                } > 20
        }
        val dir = File("build/prism-screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test
    fun firstLaunch() {
        for (theme in 1..2) {
            kotlinx.coroutines.runBlocking {
                rule.activity.settings.edit {
                    it.remove(setupDone)
                    it[intPreferencesKey("Theme")] = theme
                }
            }
            rule.waitUntil(5000) {
                rule.onAllNodesWithText("Welcome to Prism").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("100% offline · No tracking · No ads").assertExists()
            shot(if (theme == 1) "SetupLight" else "SetupDark")
        }
        rule.onNodeWithText("Set up later").performScrollTo().performClick()
        rule.waitUntil(5000) {
            rule.onAllNodesWithText("Photos").fetchSemanticsNodes().isNotEmpty()
        }
        Assert.assertTrue(
            kotlinx.coroutines.runBlocking { rule.activity.settings.data.first()[setupDone] } ==
                true
        )
    }

    @Test
    fun destinations() {
        for (label in tabs) {
            rule.onAllNodesWithText(label).onLast().performClick()
            shot(label)
            if (label == "Files") {
                rule.onNodeWithText("Shared storage").performClick()
                rule.onNodeWithText("Open All Files Access").assertExists()
                shot("Access")
                rule.onNodeWithContentDescription("Close panel").performClick()
            }
        }
        rule.onNodeWithContentDescription("Settings").performClick()
        shot("Settings")
        rule.onNodeWithText("Clear thumbnail cache").performScrollTo()
        rule.onNode(hasStateDescription("Collapsed")).assertExists()
        shot("SettingsScrolled")
        rule.onNodeWithText("Prism ${BuildConfig.VERSION_NAME}", substring = true).performScrollTo()
        rule.onNodeWithText("About Prism").assertIsDisplayed()
        shot("BloomAbout")
        rule.onNodeWithText("Theme").performScrollTo()
        rule.onNodeWithText("Dark").performClick()
        rule.waitUntil(5000) {
            rule.onAllNodes(hasText("Dark") and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
        shot("Settings-dark")
        rule.onNodeWithText("Prism ${BuildConfig.VERSION_NAME}", substring = true).performScrollTo()
        rule.onNodeWithText("About Prism").assertIsDisplayed()
        shot("BloomAboutDark")
        rule.onNodeWithContentDescription("Close").performClick()
        for (label in tabs) {
            rule.onAllNodesWithText(label).onLast().performClick()
            shot(label + "-dark")
        }
        rule.onNodeWithContentDescription("Vault").performClick()
        rule.onNodeWithText("Private vault").assertExists()
    }

    @Test
    fun browseAndConfirmBin() {
        val ctx = rule.activity
        val lib = androidx.lifecycle.ViewModelProvider(ctx)[Library::class.java]
        rule.waitUntil(15000) { !lib.loading.value }
        val bin = lib.recoveryStore
        val data = "receipt".toByteArray()
        val name = "invoice.pdf"
        val item =
            Item(
                "content://dev.prism.shared/Download/" + name,
                name,
                "application/pdf",
                data.size.toLong(),
                1000,
            )
        kotlinx.coroutines.runBlocking { bin.store(item, { data.inputStream() }) {} }
        lib.photos.value =
            listOf(
                item.copy(
                    uri = "content://example/index/1",
                    location = "external_primary:Download/" + name,
                )
            )
        rule.onNodeWithText("Files").performClick()
        rule.onNodeWithText("Documents").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(name).assertIsDisplayed()
        shot("Documents")
        rule.onNodeWithText(name).performTouchInput { longClick() }
        rule.onNodeWithText("1 selected").assertExists()
        rule.onNodeWithContentDescription("Cancel selection").performClick()
        rule.onNodeWithContentDescription("Back to locations").performClick()
        rule.onNodeWithText("Recycle Bin").performScrollTo().performClick()
        rule.waitUntil(10000) {
            rule.onAllNodesWithText("Kept in Prism").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Kept in Prism").performClick()
        rule.onNodeWithText("Restore (1)").assertIsDisplayed()
        shot("Bin")
        rule.onNodeWithText("Delete permanently").performClick()
        rule.onNodeWithText("Cancel").performClick()
        Assert.assertEquals(1, bin.list().size)
        rule.onNodeWithText("Empty bin").performClick()
        rule.onNodeWithText("Empty Recycle Bin").assertExists()
        Assert.assertEquals(1, bin.list().size)
        rule.onNode(hasText("Delete permanently") and hasAnyAncestor(isDialog())).performClick()
        // Pump the host looper for the IO -> viewModelScope -> Compose refresh,
        // including when this test follows the playback and theme tests.
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        rule.waitUntil(15000) {
            main.idleFor(java.time.Duration.ofMillis(32))
            !lib.busy.value
        }
        Assert.assertEquals("", lib.message.value)
        Assert.assertTrue(
            "Confirmed deletion must remove the synthetic payload",
            bin.list().isEmpty(),
        )
        rule.waitUntil(15000) {
            main.idleFor(java.time.Duration.ofMillis(32))
            rule.onAllNodesWithText("Recycle Bin is empty").fetchSemanticsNodes().isNotEmpty()
        }
        shot("BinEmpty")
        rule.onNodeWithContentDescription("Close Recycle Bin").performClick()
    }

    @Test
    fun binPreviewDoesNotRestore() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val bin = vm.recoveryStore
        val bytes =
            java.io
                .ByteArrayOutputStream()
                .apply {
                    Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
                        .apply { eraseColor(android.graphics.Color.RED) }
                        .compress(Bitmap.CompressFormat.PNG, 100, this)
                }
                .toByteArray()
        val original =
            Item(
                "content://dev.prism.shared/DCIM/sun.png",
                "sun.png",
                "image/png",
                bytes.size.toLong(),
                10,
            )
        kotlinx.coroutines.runBlocking {
            bin.store(original, { bytes.inputStream() }) {}
            for (n in 1..10) bin.store(
                original.copy(name = "sample-$n.zip", type = "application/zip"),
                { bytes.inputStream() },
            ) {}
            bin.store(original.copy(name = "lake.png"), { bytes.inputStream() }) {}
        }
        val synthetic = bin.list().filter { it.item.uri == original.uri }
        try {
            rule.onNodeWithText("Files").performClick()
            rule.onNodeWithText("Recycle Bin").performScrollTo().performClick()
            fun waitLoaded(label: String) {
                rule.waitUntil(20000) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                        .idleFor(java.time.Duration.ofMillis(32))
                    rule
                        .onAllNodes(hasContentDescription(label) and hasStateDescription("Loaded"))
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
            }
            waitLoaded("Preview lake.png")
            rule.onNodeWithText("lake.png").performClick()
            rule.onNodeWithText("Restore (1)").assertExists()
            shot("BinPreview", true)
            rule.onNodeWithContentDescription("Preview lake.png").performClick()
            waitLoaded("Deleted image preview")
            rule.onNodeWithContentDescription("Close preview").performClick()
            rule.onNodeWithText("Restore (1)").assertExists()
            Assert.assertEquals(
                synthetic.toSet(),
                bin.list().filter { it.item.uri == original.uri }.toSet(),
            )
            rule
                .onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("lake.png")))
                .performScrollToIndex(12)
            rule.onNode(hasStateDescription("Collapsed")).assertExists()
            rule.onNodeWithContentDescription("Close Recycle Bin").performClick()
        } finally {
            synthetic.forEach { bin.purge(it) }
        }
    }

    @Test
    fun searchAndPickerVisibility() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val root = java.nio.file.Files.createTempDirectory("search").toFile().canonicalFile
        val pref = intPreferencesKey("Hidden")
        fun visible(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        fun hidden(value: Boolean) = kotlinx.coroutines.runBlocking {
            rule.activity.settings.edit { it[pref] = if (value) 1 else 0 }
        }
        try {
            hidden(false)
            val file = File(root, "Reports/QA17.PDF").apply {
                parentFile!!.mkdirs()
                writeText("fixture")
            }
            File(root, ".private/Nested").mkdirs()
            val volume = Volume("QA drive", root, 100, 200)
            vm.manager.value = true
            vm.roots.value = listOf(volume)
            rule.onAllNodesWithText("Search").onLast().performClick()
            rule.onNode(hasSetTextAction()).performTextInput("qa17.pdf")
            pumpUntil { visible("QA17.PDF") }
            rule.onNodeWithText("QA17.PDF").assertExists()
            for (method in listOf(Method.Copy, Method.Move)) {
                vm.actions.show(listOf(requireNotNull(file.sharedEntry(volume))), method = method)
                fun activate(label: String) {
                    rule.onNodeWithText(label)
                        .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                pumpUntil { visible("Choose storage with Android") && visible("QA drive") }
                activate("QA drive")
                pumpUntil { visible("Reports") }
                rule.onNodeWithText(".private").assertDoesNotExist()
                hidden(true)
                pumpUntil { visible(".private") }
                activate(".private")
                pumpUntil { visible("Nested") }
                hidden(false)
                pumpUntil { visible("Reports") && !visible(".private") }
                rule.onNodeWithText("Nested").assertDoesNotExist()
                rule.onNodeWithText(".private").assertDoesNotExist()
                activate("Cancel")
                pumpUntil { !visible("Choose folder") && visible("QA17.PDF") }
            }
        } finally {
            hidden(false)
            root.deleteRecursively()
        }
    }

    @Test
    fun settingsHiddenAndSources() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val root = java.nio.file.Files.createTempDirectory("storage").toFile().canonicalFile
        try {
            for (path in
                listOf("Download/Travel/a.pdf", "Download/Work/b.pdf", "Download/.hide/c.pdf")) {
                File(root, path).apply {
                    parentFile!!.mkdirs()
                    writeText("sample")
                }
            }
            vm.roots.value = listOf(Volume("USB", root, 100, 200))
            vm.manager.value = true
            rule.onNodeWithText("Files").performClick()
            rule.onNodeWithText("Documents").performScrollTo().performClick()
            fun shown(label: String) {
                pumpUntil { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            }
            shown("Travel")
            shown("b.pdf")
            rule.onNodeWithText(".hide").assertDoesNotExist()
            rule.onNodeWithText("Travel").performClick()
            pumpUntil { rule.onAllNodesWithText("b.pdf").fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithText("Travel").assertIsSelected()
            rule.onNodeWithText("a.pdf").assertExists()
            shot("FolderTabs")
            rule.onNodeWithText("All").performClick()
            shown("b.pdf")
            rule.onNodeWithContentDescription("Settings").performClick()
            val toggle = rule.onNodeWithText("Show hidden files")
            toggle.performScrollTo().assertIsOff().performClick()
            pumpUntil { rule.onAllNodes(isOn()).fetchSemanticsNodes().isNotEmpty() }
            val pref = intPreferencesKey("Hidden")
            Assert.assertEquals(
                1,
                kotlinx.coroutines.runBlocking { rule.activity.settings.data.first()[pref] },
            )
            rule.onNodeWithText("Theme").performScrollTo()
            rule.onNodeWithText("Dark").performClick()
            toggle.performScrollTo().assertIsOn()
            shot("HiddenFiles")
            rule.onNodeWithContentDescription("Close").performClick()
            shown(".hide")
            rule.onNodeWithText(".hide").performClick()
            shown("c.pdf")
            shot("FolderTabsDark")
            rule.onNodeWithContentDescription("Settings").performClick()
            toggle.performScrollTo().assertIsOn().performClick()
            pumpUntil { rule.onAllNodes(isOff()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("Close").performClick()
            shown("a.pdf")
            rule.onNodeWithText("All").assertIsSelected()
            rule.onNodeWithText("c.pdf").assertDoesNotExist()
        } finally {
            kotlinx.coroutines.runBlocking {
                rule.activity.settings.edit { it.remove(intPreferencesKey("Hidden")) }
            }
            root.deleteRecursively()
        }
    }

    @org.robolectric.annotation.Implements(android.os.Environment::class)
    class GrantedStorage : org.robolectric.shadows.ShadowEnvironment() {
        companion object {
            @JvmStatic
            @org.robolectric.annotation.Implementation
            fun isExternalStorageManager() = true
        }
    }

    @Test
    fun storageHeadersAndCapacity() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val drives =
            listOf("Internal storage", "SD card", "USB drive", "Archive").mapIndexed { n, title ->
                Volume(title, File("/storage/drive$n"), 256, 1024)
            }
        vm.roots.value = drives
        vm.manager.value = true
        rule.onNodeWithText("Files").performClick()
        rule.onNodeWithText("SD card").performScrollTo()
        rule
            .onAllNodes(
                hasText(" used of ", substring = true) and hasText(" available", substring = true)
            )
            .assertCountEquals(drives.size)
        rule
            .onAllNodes(
                hasProgressBarRangeInfo(
                    androidx.compose.ui.semantics.ProgressBarRangeInfo(0.75f, 0f..1f)
                )
            )
            .assertCountEquals(drives.size)
        for ((n, drive) in drives.withIndex()) {
            val root = androidx.documentfile.provider.DocumentFile.fromFile(drive.root)
            for (depth in 0..1) {
                vm.path =
                    if (depth == 0) listOf(root)
                    else
                        listOf(
                            root,
                            androidx.documentfile.provider.DocumentFile.fromFile(
                                File(drive.root, "Music")
                            ),
                        )
                vm.crumbs.value = vm.path.map { it.name!! }
                val name = "track-$n-$depth.mp3"
                vm.files.value =
                    listOf(Item("content://example/$name", name, "audio/mpeg", 100, 1000))
                pumpUntil { rule.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText("Contents").assertIsDisplayed()
                rule.onNodeWithContentDescription("Parent folder").assertIsDisplayed()
                if (n >= 2) {
                    rule.onNodeWithText("Recent").assertIsDisplayed()
                } else {
                    for (label in listOf("All", "Recent", "Favorites", "Documents")) rule
                        .onNodeWithText(label)
                        .assertDoesNotExist()
                    val header = rule.onNodeWithText("Contents").getUnclippedBoundsInRoot()
                    val parent =
                        rule
                            .onNodeWithContentDescription("Parent folder")
                            .getUnclippedBoundsInRoot()
                    Assert.assertTrue((header.top - parent.bottom).value < 40f)
                }
                if (n == 1 && depth == 1) shot("Storage22")
            }
        }
    }

    @Test
    @Config(shadows = [GrantedStorage::class])
    fun folderDeleteAndUndo() {
        val root = java.nio.file.Files.createTempDirectory("phone").toFile().canonicalFile
        val app = rule.activity.application
        val storage =
            org.robolectric.Shadows.shadowOf(
                app.getSystemService(android.os.storage.StorageManager::class.java)
            )
        storage.addStorageVolume(
            org.robolectric.shadows
                .StorageVolumeBuilder(
                    "primary",
                    root,
                    "Phone",
                    android.os.Process.myUserHandle(),
                    android.os.Environment.MEDIA_MOUNTED,
                )
                .setIsPrimary(true)
                .build()
        )
        try {
            val source = File(root, "Download/Local send/create")
            val empty = File(source, "nested/empty").apply { mkdirs() }
            val data = File(source, "nested/hello.txt").apply { writeText("folder contents") }
            val sibling = File(source.parentFile, "other").apply { mkdir() }
            val vm = fileRows(app.directItems(source.parentFile!!))
            vm.openShared(source.parentFile!!)
            for (multiple in listOf(false, true)) {
                pumpUntil { rule.onAllNodesWithText("create").fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText("create").performTouchInput { longClick() }
                if (multiple) rule.onNodeWithContentDescription("Select other").performClick()
                rule.onNodeWithContentDescription("Delete").performClick()
                pumpUntil {
                    vm.message.value.isNotEmpty() ||
                        (!vm.busy.value &&
                            rule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty())
                }
                Assert.assertEquals("", vm.message.value)
                Assert.assertFalse(source.exists())
                Assert.assertEquals(!multiple, sibling.exists())
                Assert.assertEquals(if (multiple) 2 else 1, vm.recoveryStore.list().size)
                if (!multiple) {
                    rule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
                    shot("FolderUndo")
                }
                rule.onNodeWithText("Undo").performClick()
                pumpUntil { vm.message.value.isNotEmpty() || (!vm.busy.value && source.exists()) }
                Assert.assertEquals("", vm.message.value)
                Assert.assertEquals("folder contents", data.readText())
                Assert.assertTrue(empty.isDirectory && sibling.isDirectory)
                Assert.assertTrue(vm.recoveryStore.list().isEmpty())
            }
        } finally {
            storage.resetStorageVolumeList()
            root.deleteRecursively()
        }
    }

    @Test
    fun verticalRecentUpdates() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val sample =
            List(5) {
                Item(
                    "content://example/x$it",
                    "receipt-$it.pdf",
                    "application/pdf",
                    30,
                    1000L + it,
                    location = "external_primary:Download/receipt-$it.pdf",
                )
            }
        vm.photos.value = sample
        rule.onNodeWithText("Files").performClick()
        fun shown(n: Int) {
            pumpUntil { rule.onAllNodesWithText(sample[n].name).fetchSemanticsNodes().isNotEmpty() }
        }
        shown(2)
        fun y(n: Int) =
            rule.onNodeWithText(sample[n].name).fetchSemanticsNode().boundsInRoot.center.y
        Assert.assertTrue(y(4) < y(3) && y(3) < y(2))
        rule.onNodeWithContentDescription("Options for receipt-4.pdf").assertExists()
        rule.onNodeWithText(sample[1].name).assertDoesNotExist()
        val top = y(4)
        val emission =
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                vm.actions.edits.emit(mapOf(sample[2].location to null))
            }
        pumpUntil { emission.isCompleted }
        shown(1)
        Assert.assertEquals(top, y(4), 1f)
        shot("Recent35")
        rule.onNodeWithText("See all").performClick()
        shown(0)
        rule.onNodeWithText(sample[2].name).assertDoesNotExist()
        rule.onNodeWithContentDescription("Back to locations").performClick()
        shown(1)
        rule.onNodeWithText("See all").assertExists()
        rule.onNodeWithText(sample[0].name).assertDoesNotExist()
    }

    @Test
    fun categoryDestinations() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val types =
            mapOf(
                "Images" to "image/jpeg",
                "Videos" to "video/mp4",
                "Audio" to "audio/mpeg",
                "Downloads" to "application/octet-stream",
                "Documents" to "application/pdf",
                "Archives" to "application/zip",
            )
        val root = java.nio.file.Files.createTempDirectory("SD").toFile().canonicalFile
        try {
            val files =
                listOf("sun.jpg", "ride.mp4", "song.mp3", "pkg.bin", "copy.pdf", "files.zip")
            for ((i, file) in files.withIndex()) {
                val folder = File(root, if (i == 3) "Download" else "Media").apply { mkdirs() }
                File(folder, file).writeText("test")
            }
            repeat(50) { File(root, "Media/sheet-$it.pdf").writeText("test") }
            vm.roots.value = listOf(Volume("SD", root, 100, 200))
            vm.manager.value = true
            rule.onNodeWithText("Files").performClick()
            for ((index, label) in types.keys.withIndex()) {
                rule.onNodeWithText(label).performScrollTo().performClick()
                rule.waitUntil(12000) {
                    rule.onAllNodesWithText(files[index]).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithText(files[index]).assertIsDisplayed()
                rule.waitUntil(10000) {
                    rule
                        .onAllNodesWithText("Checking ", substring = true)
                        .fetchSemanticsNodes()
                        .isEmpty()
                }
                if (label == "Documents") {
                    val grid = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
                    grid.performScrollToIndex(30)
                    rule.onNode(hasStateDescription("Collapsed")).assertExists()
                    shot("CategoryScrolled")
                    grid.performScrollToIndex(0)
                    rule.onNode(hasStateDescription("Expanded")).assertExists()
                }
                rule.onNodeWithContentDescription("Back to locations").performClick()
            }
            vm.crumbs.value = listOf("SD", "Media")
            vm.files.value =
                List(60) { Item("content://tree/$it", "file-$it.pdf", "application/pdf", 200, 1) }
            rule.waitUntil(10000) {
                rule.onAllNodesWithText("file-0.pdf").fetchSemanticsNodes().isNotEmpty()
            }
            val folderGrid = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
            folderGrid.performScrollToIndex(38)
            rule.onNode(hasStateDescription("Collapsed")).assertExists()
            shot("FolderScrolled")
            folderGrid.performScrollToIndex(0)
            rule.onNode(hasStateDescription("Expanded")).assertExists()
        } finally {
            root.deleteRecursively()
        }
    }

    // The outgoing header and lazy grid can stay in the semantics tree while the
    // next tab's asynchronous rows are being measured. Wait for a scrollable grid,
    // without assuming its position or scrolling it into place.
    private fun openPopulatedTab(label: String) {
        val tab = hasText(label) and isSelectable()
        rule.onNode(tab).performClick()
        pumpUntil {
            rule.onAllNodes(tab and isSelected()).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().any {
                    it.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
                        .maxValue() > 0f
                }
        }
        rule.onNode(tab).assertIsSelected()
    }

    @Test
    fun scrollingSections() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val rows =
            List(80) {
                Item(
                    "content://fixture/$it",
                    "Screenshot-$it.dat",
                    "application/octet-stream",
                    90000000,
                    1,
                )
            }
        vm.photos.value = rows
        for (label in listOf("Space", "Clean", "Search")) {
            openPopulatedTab(label)
            rule.waitUntil(10000) {
                rule.onAllNodesWithText("Screenshot-0.dat").fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodesWithText("Screenshots · 80").fetchSemanticsNodes().isNotEmpty()
            }
            val grid = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
            grid.performScrollToIndex(40)
            rule.onNode(hasStateDescription("Collapsed")).assertExists()
            shot(label + "Scrolled")
            grid.performScrollToIndex(0)
            rule.onNode(hasStateDescription("Expanded")).assertExists()
        }
    }

    @Test
    fun videoControls() {
        val lib = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !lib.loading.value }
        val file = File("src/androidTest/assets/test-motion.mp4").absoluteFile
        check(file.isFile)
        val item =
            Item(
                android.net.Uri.fromFile(file).toString(),
                file.name,
                "video/mp4",
                file.length(),
                1740000000000L,
            )
        lib.photos.value = listOf(item)
        rule.waitUntil(15000) {
            rule.onAllNodesWithContentDescription(item.name).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription(item.name).performClick()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
        rule.onNodeWithText("Years").assertDoesNotExist()
        assertTransport()
        shot("VideoControls")
        rule.onNodeWithText("1.0×").performClick()
        shot("Speed")
        rule.onNodeWithText("1.5×").performClick()
        rule.onNodeWithText("1.5×").assertIsDisplayed()
        rule.onNodeWithText("Mute").performClick()
        // Exercise the actual Activity callback and view attachment. No claim about
        // clock advancement or an Android decoder on the host renderer.
        val activity = rule.activity
        val info = activity.packageManager.getActivityInfo(activity.componentName, 0)
        val flags = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE
        Assert.assertEquals(flags, info.configChanges and flags)
        fun player() =
            activity.window.decorView.allViews.filterIsInstance<PlayerView>().single().player!!
        val instance = rule.runOnIdle { player() }
        val original = Configuration(activity.resources.configuration)
        for (requested in listOf(false, true, false)) {
            rule.runOnIdle {
                instance.playWhenReady = requested
                instance.seekTo(1600L)
            }
            for (land in listOf(true, false)) {
                val config = Configuration(original)
                if (land) {
                    config.orientation = Configuration.ORIENTATION_LANDSCAPE
                    config.screenWidthDp = original.screenHeightDp
                    config.screenHeightDp = original.screenWidthDp
                }
                rule.runOnUiThread { activity.onConfigurationChanged(config) }
                rule.runOnIdle {
                    Assert.assertSame(instance, player())
                    Assert.assertEquals(requested, instance.playWhenReady)
                    Assert.assertEquals(1.5f, instance.playbackParameters.speed, .001f)
                    Assert.assertEquals(0f, instance.volume, .001f)
                    Assert.assertTrue(instance.currentPosition >= 1500)
                }
            }
        }
        rule.onNodeWithContentDescription("Back").performClick()
    }

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-hdpi")
    fun landscapeControls() {
        val lib = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !lib.loading.value }
        val file = File("src/androidTest/assets/test-motion.mp4").absoluteFile
        val movie =
            Item(
                android.net.Uri.fromFile(file).toString(),
                file.name,
                "video/mp4",
                file.length(),
                1740000000000L,
            )
        lib.photos.value = listOf(movie)
        rule.waitUntil(15000) {
            rule.onAllNodesWithContentDescription(movie.name).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Months").performClick().assertIsSelected()
        shot("Landscape")
        rule.onNodeWithContentDescription("More collections").performClick()
        rule.onNodeWithText("Favorites").assertIsDisplayed()
        shot("LandscapeMore")
        rule.onAllNodesWithText("All").onLast().performClick()
        rule.onNodeWithText("Months").assertIsSelected()
        rule.onNodeWithContentDescription(movie.name).performClick()
        rule.onNodeWithText("Months").assertDoesNotExist()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
        assertTransport()
        val middle = rule.onRoot().fetchSemanticsNode().boundsInRoot.center
        for (text in listOf("−5", "+5")) Assert.assertFalse(
            rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.contains(middle)
        )
        Assert.assertFalse(
            rule
                .onNodeWithContentDescription("Play")
                .fetchSemanticsNode()
                .boundsInRoot
                .contains(middle)
        )
        shot("LandscapeVideo")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Months").assertIsSelected()
    }

    @Test
    fun syntheticMedia() {
        val lib = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !lib.loading.value }
        val items =
            (0 until 18).map { n ->
                val f = File(rule.activity.cacheDir, "Screenshot-$n.png")
                val bitmap = Bitmap.createBitmap(360, 540, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                val paint =
                    android.graphics.Paint().apply {
                        shader =
                            android.graphics.LinearGradient(
                                0f,
                                0f,
                                360f,
                                540f,
                                android.graphics.Color.HSVToColor(
                                    floatArrayOf(n * 20f, .74f, .97f)
                                ),
                                android.graphics.Color.HSVToColor(
                                    floatArrayOf((n * 20f + 85f) % 360, .7f, .66f)
                                ),
                                android.graphics.Shader.TileMode.CLAMP,
                            )
                    }
                canvas.drawPaint(paint)
                paint.shader = null
                paint.color = 0x99ffffff.toInt()
                canvas.drawCircle(190f, 215f, 94f, paint)
                f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Item(
                    android.net.Uri.fromFile(f).toString(),
                    f.name,
                    "image/png",
                    f.length(),
                    1740000000000L - n * 10000,
                )
            }
        lib.access.value = LibraryAccess.Full
        lib.photos.value = items
        rule.waitUntil(12000) {
            rule.onAllNodesWithContentDescription(items[0].name).fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()
        for (option in listOf("Years", "Months", "All")) {
            rule.onNodeWithText(option).performClick().assertIsSelected()
        }
        shot("Library", true)
        val more = rule.onNodeWithContentDescription("More collections")
        val allTab = rule.onNodeWithText("All").getUnclippedBoundsInRoot()
        Assert.assertTrue(more.getUnclippedBoundsInRoot().left >= allTab.right)
        more.performClick()
        val favorites = rule.onNodeWithText("Favorites")
        favorites.assertIsDisplayed()
        shot("Collections")
        favorites.performClick()
        rule.onNodeWithContentDescription("Clear collection").performClick()
        rule.waitUntil(10000) {
            rule
                .onAllNodesWithContentDescription(items.first().name)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        val gallery =
            rule.onNode(
                hasScrollToIndexAction() and
                    hasAnyDescendant(hasContentDescription(items.first().name))
            )
        rule.onNode(hasStateDescription("Expanded")).assertExists()
        val first = rule.onNodeWithContentDescription(items.first().name)
        first.performTouchInput { longClick() }
        rule.onNodeWithText("1 selected").assertIsDisplayed()
        fun checkAt(index: Int) = rule.onNodeWithContentDescription("Select " + items[index].name)
        checkAt(0).assertIsOn()
        checkAt(1).assertIsOff().performTouchInput { click() }.assertIsOn()
        rule.onNodeWithText("2 selected").assertExists()
        shot("Selection", true)
        checkAt(1).performClick().assertIsOff()
        gallery.performScrollToIndex(19)
        rule.onNode(hasStateDescription("Collapsed")).assertExists()
        val end = rule.onNodeWithContentDescription(items.last().name)
        val before = end.getUnclippedBoundsInRoot()
        end.performTouchInput { click(Offset(width * .25f, height * .25f)) }
        rule.onNodeWithContentDescription("Information").assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("1 selected").assertExists()
        Assert.assertEquals(before, end.getUnclippedBoundsInRoot())
        rule
            .onNode(
                hasScrollToIndexAction() and
                    hasAnyDescendant(hasContentDescription(items.last().name))
            )
            .performScrollToIndex(0)
        checkAt(0).assertIsOn()
        rule.onNodeWithText("Select all").performClick()
        rule.onNodeWithText("18 selected").assertExists()
        rule.onNodeWithText("Deselect all").performClick()
        rule.onNodeWithText("0 selected").assertExists()
        rule.onNodeWithContentDescription("Cancel selection").performClick()
        rule.onNode(hasStateDescription("Expanded")).assertExists()
        gallery.performScrollToIndex(19)
        rule.waitForIdle()
        val last = rule.onNodeWithContentDescription(items.last().name).getUnclippedBoundsInRoot()
        val selector = rule.onNodeWithText("Months").getUnclippedBoundsInRoot()
        Assert.assertTrue(last.bottom <= selector.top)
        val header = rule.onNodeWithContentDescription("Settings").getUnclippedBoundsInRoot()
        val firstVisible =
            rule
                .onAllNodes(hasContentDescription("Screenshot-", substring = true))
                .fetchSemanticsNodes()
        val headerBottom = with(rule.density) { header.bottom.toPx() }
        Assert.assertTrue(
            "Grid must scroll behind header",
            firstVisible.any { it.boundsInRoot.top < headerBottom && it.boundsInRoot.bottom > 0 },
        )
        shot("LastRow", true)
        rule
            .onNode(
                hasScrollToIndexAction() and
                    hasAnyDescendant(hasContentDescription(items.last().name))
            )
            .performScrollToIndex(0)
        rule.onNodeWithContentDescription(items[0].name).performClick()
        rule.onNodeWithContentDescription("Information").assertExists()
        rule.onNodeWithText("Years").assertDoesNotExist()
        shot("Photo", true)
        fun tapPhoto() {
            rule.onRoot().performTouchInput { click(center) }
            rule.mainClock.advanceTimeBy(500)
            rule.waitForIdle()
        }
        tapPhoto()
        rule.onNodeWithContentDescription("Information").assertDoesNotExist()
        for (forward in listOf(true, true, false)) {
            rule.onRoot().performTouchInput { if (forward) swipeLeft() else swipeRight() }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Information").assertDoesNotExist()
        }
        shot("Immersive", true)
        tapPhoto()
        rule.onNodeWithContentDescription("Information").performClick()
        rule.onNodeWithText(items[1].name).assertExists()
        rule.onNodeWithContentDescription("Close panel").performClick()
        rule.onNodeWithContentDescription("View item 1").performClick()
        rule.onNodeWithContentDescription("View item 2").performClick()
        rule.onNodeWithContentDescription("Information").performClick()
        rule.onNodeWithText(items[1].name).assertExists()
        shot("Info")
        rule.onNodeWithContentDescription("Close panel").performClick()
        rule.onNodeWithContentDescription("Edit").performClick()
        rule.waitUntil(15000) {
            rule.onAllNodesWithText("Filters").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Crop & markup").performClick()
        rule.onNodeWithText("Crop").performClick()
        val frame = rule.onNodeWithContentDescription("Crop frame")
        frame.assert(hasStateDescription("100% × 100%"))
        frame.performTouchInput { swipe(Offset(2f, centerY), Offset(width * .22f, centerY), 450) }
        frame.assert(!hasStateDescription("100% × 100%"))
        rule.onNodeWithText("Reset").performClick()
        frame.assert(hasStateDescription("100% × 100%"))
        rule.onNodeWithText("Square").performClick()
        shot("Crop", true)
        rule.onNodeWithText("Apply").performClick()
        rule.onNodeWithText("Rotate right").performClick()
        shot("Rotated", true)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.onNodeWithText("Rotate left").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithText("Filters").performClick()
        rule.onNodeWithText("Mono").performClick()
        shot("Editor")
        rule.onNodeWithContentDescription("Cancel").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Space").performClick()
        rule.onNodeWithText("Years").assertDoesNotExist()
        shot("Timeline", true)
        rule.onNodeWithText("Files").performClick()
        lib.crumbs.value = listOf("Shared", "Documents")
        lib.files.value =
            listOf(
                Item("content://example/f", "Camera", "", 0, 0, folder = true),
                Item("content://example/j", "Notes.pdf", "application/pdf", 128000, 1740000000000L),
            ) + items.take(3)
        rule.waitUntil(10000) {
            rule.onAllNodesWithText("Notes.pdf").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Folder").assertExists()
        shot("Folder", true)
        rule.onNodeWithContentDescription("File options").performClick()
        rule.onNodeWithText("Grid view").performClick()
        rule.waitUntil(10000) {
            rule.onAllNodesWithText("Folder").fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("Notes.pdf").fetchSemanticsNodes().isNotEmpty()
        }
        shot("Grid", true)
        rule.onNodeWithText("Photos").performClick()
        rule.onAllNodesWithContentDescription(items[0].name).onFirst().performClick()
        rule.onNodeWithContentDescription("More").performClick()
        shot("More")
        rule.onNodeWithContentDescription("Close panel").performClick()
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onRoot().performTouchInput { swipeUp() }
        rule.onNodeWithText(items[1].name).assertExists()
        rule.onNodeWithContentDescription("Close panel").performClick()
        rule.onRoot().performTouchInput { swipeDown() }
        rule.onNodeWithContentDescription("More").assertDoesNotExist()
        rule.onAllNodesWithText("Photos").assertCountEquals(2)
    }

    private fun photoRows(count: Int) {
        val lib = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !lib.loading.value }
        val rows =
            List(count) { n ->
                val f = File(rule.activity.cacheDir, "Glide-$n.png")
                val image = Bitmap.createBitmap(160, 200, Bitmap.Config.ARGB_8888)
                image.eraseColor(
                    android.graphics.Color.HSVToColor(floatArrayOf(n * 28f % 360, .66f, .9f))
                )
                f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Item(
                    android.net.Uri.fromFile(f).toString(),
                    f.name,
                    "image/png",
                    f.length(),
                    1740000000000L,
                )
            }
        lib.access.value = LibraryAccess.Full
        lib.photos.value = rows
        rule.waitUntil(15000) {
            rule.onAllNodesWithContentDescription("Glide-0.png").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun glideSelection() {
        photoRows(90)
        fun center(n: Int) =
            rule
                .onNodeWithContentDescription("Glide-$n.png")
                .fetchSemanticsNode()
                .boundsInRoot
                .center
        val first = center(0)
        val third = center(2)
        val ninth = center(8)
        val sixth = center(5)
        rule.onRoot().performTouchInput {
            down(first)
            advanceEventTime(700)
            moveTo(third)
            moveTo(ninth)
            moveTo(sixth)
            up()
        }
        rule.onNodeWithText("6 selected").assertExists()
        rule.onNodeWithContentDescription("Select Glide-8.png").assertIsOff()
        for (n in 0..5) rule.onNodeWithContentDescription("Select Glide-$n.png").assertIsOn()
        shot("Glide")
        rule.onRoot().performTouchInput {
            down(first)
            advanceEventTime(700)
            moveTo(third)
            up()
        }
        rule.onNodeWithText("3 selected").assertExists()
        rule.onNodeWithContentDescription("Select Glide-0.png").assertIsOff()
        rule.onRoot().performTouchInput {
            down(first)
            advanceEventTime(700)
            moveTo(Offset(first.x, height * .91f))
            for (n in 1..30) moveTo(Offset(first.x, height * .91f), 32L)
            up()
        }
        rule.onNode(hasStateDescription("Collapsed")).assertExists()
        rule.onNodeWithContentDescription("Cancel selection").assertExists()
        val label =
            rule
                .onNode(hasText(" selected", substring = true))
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Text]
                .first()
                .text
        Assert.assertTrue(label, label.substringBefore(' ').toInt() > 9)
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText(label).assertExists()
        shot("GlideScrolled")
    }

    @Test
    fun zoomCoordination() {
        photoRows(6)
        rule.onNodeWithContentDescription("Glide-0.png").performClick()
        rule.onNodeWithContentDescription("Information").assertExists()
        val screen = rule.onRoot()
        screen.performTouchInput { doubleClick(center) }
        rule.onNode(hasStateDescription("Zoomed")).assertExists()
        screen.performTouchInput { swipeLeft() }
        screen.performTouchInput { swipeDown() }
        rule.onNodeWithContentDescription("Information").performClick()
        rule.onNodeWithText("Glide-0.png").assertExists()
        rule.onNodeWithContentDescription("Close panel").performClick()
        screen.performTouchInput { doubleClick(center) }
        rule.onNode(hasStateDescription("Fit")).assertExists()
        screen.performTouchInput {
            down(0, center - Offset(45f, 0f))
            down(1, center + Offset(45f, 0f))
            for (n in 1..8) {
                updatePointerTo(0, center - Offset(45f + n * 8f, 0f))
                updatePointerTo(1, center + Offset(45f + n * 8f, 0f))
                move()
            }
            up(1)
            up(0)
        }
        rule.onNode(hasStateDescription("Zoomed")).assertExists()
        screen.performTouchInput { doubleClick(center) }
        rule.onNode(hasStateDescription("Fit")).assertExists()
        screen.performTouchInput { swipeLeft() }
        rule.onNodeWithContentDescription("Information").performClick()
        rule.onNodeWithText("Glide-1.png").assertExists()
    }

    @Test
    fun overflowAndSort() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        rule.onNodeWithText("Files").performClick()
        vm.crumbs.value = listOf("Shared", "Test")
        vm.files.value =
            listOf(
                Item("content://example/c", "Pictures", "Folder", 0, 0, folder = true),
                Item("content://example/f", "note10.zip", "application/zip", 1200, 50000),
                Item("content://example/j", "Note2.txt", "text/plain", 1500, 64000),
            )
        rule.waitUntil(12000) {
            rule.onAllNodesWithText("Note2.txt").fetchSemanticsNodes().isNotEmpty()
        }
        fun options(name: String) =
            rule.onNodeWithContentDescription("Options for $name").performClick()
        options("Pictures")
        rule.onNodeWithText("Share").assertDoesNotExist()
        rule.onNodeWithText("Add to saved folders").assertExists()
        rule.onNodeWithText("Select").performClick()
        rule.onNodeWithText("1 selected").assertExists()
        rule.onNodeWithContentDescription("Share selected").assertDoesNotExist()
        rule.onNodeWithContentDescription("Cancel selection").performClick()
        options("note10.zip")
        rule.onNodeWithText("Extract").assertExists()
        rule.onNodeWithText("Delete permanently").assertDoesNotExist()
        shot("FileMenu")
        rule.onNodeWithText("File information").performScrollTo().performClick()
        rule.onNodeWithText("File information").assertExists()
        shot("FileInfo")
        rule.onNodeWithContentDescription("Close panel").performClick()
        fun y(name: String) = rule.onNodeWithText(name).getUnclippedBoundsInRoot().top
        Assert.assertTrue(y("Note2.txt") < y("note10.zip"))
        val before = vm.revision.value
        rule.onNodeWithContentDescription("File options").performClick()
        rule.onNodeWithText("Sort by").performClick()
        shot("Sort")
        rule.onNodeWithText("Z to A").performClick()
        rule.onNodeWithContentDescription("Close panel").performClick()
        rule.waitUntil(10000) { y("Note2.txt") > y("note10.zip") }
        Assert.assertEquals(before, vm.revision.value)
        rule.onNodeWithContentDescription("File options").performClick()
        rule.onNodeWithText("Grid view").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithText("Folder").fetchSemanticsNodes().isEmpty() }
        options("Pictures")
        rule.onNodeWithText("Folder information").assertExists()
        shot("FolderMenu")
        rule.onNodeWithText("Open with").assertDoesNotExist()
    }

    @Test
    fun reviewOnly() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        rule.onNodeWithText("Files").performClick()
        vm.crumbs.value = listOf("Shared", "Test")
        val demo =
            Item("content://media/external/file/12345678", "sample.txt", "text/plain", 128, 1000)
        vm.files.value = listOf(demo)
        val label = "Options for sample.txt"
        rule.waitUntil(12000) {
            rule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription(label).performClick()
        rule.waitUntil(10000) {
            rule.onAllNodesWithText("Move to Vault").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Move to Recycle Bin").assertExists()
        rule.onNodeWithText("Delete permanently").performScrollTo().performClick()
        rule.onNodeWithText("Delete permanently?").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        Assert.assertEquals(listOf(demo), vm.files.value)
        Assert.assertTrue(vm.trashRequest.value.isEmpty())
    }

    private fun fileRows(rows: List<Item>): Library {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        rule.onNodeWithText("Files").performClick()
        vm.crumbs.value = listOf("Shared", "Tests")
        vm.files.value = rows
        rule.waitUntil(15000) {
            rule.onAllNodesWithText(rows.first().name).fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()
        return vm
    }

    private fun assertTransport() {
        val play =
            rule
                .onNodeWithContentDescription("Play")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val seek =
            rule.onNodeWithContentDescription("Playback position").fetchSemanticsNode().boundsInRoot
        Assert.assertTrue("Play $play must be above seek $seek", play.bottom <= seek.top + 1)
        rule.onNodeWithText("−5").assertIsDisplayed()
        rule.onNodeWithText("+5").assertIsDisplayed()
        rule.onNodeWithContentDescription("Next").assertDoesNotExist()
        rule.onNodeWithContentDescription("Previous").assertDoesNotExist()
    }

    private fun openAudio() {
        val f = File("src/androidTest/assets/tone.wav").absoluteFile
        val i =
            Item(
                android.net.Uri.fromFile(f).toString(),
                "Field recording.wav",
                "audio/wav",
                f.length(),
                1000,
            )
        fileRows(listOf(i))
        rule.onNodeWithText(i.name).performClick()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
        rule.runOnIdle {
            val deck = requireNotNull(AudioDeck.current)
            Assert.assertTrue(deck.requested)
            Assert.assertFalse(deck.player.playWhenReady)
        }
        assertTransport()
        rule.onNodeWithContentDescription("Audio artwork").assertExists()
        rule.onNodeWithText("Repeat").performClick()
        rule.onNodeWithText("Repeat on").assertExists()
        rule.onNodeWithText("Mute").performClick()
        rule.onNodeWithText("Unmute").assertExists()
        rule.onNodeWithText("1.0×").performClick()
        rule.onNodeWithText("1.25×").performClick()
        rule.onNodeWithText("1.25×").assertExists()
    }

    @Test
    fun localAudio() {
        openAudio()
        shot("Audio")
        rule.onRoot().performTouchInput { click(center) }
        rule.onNodeWithContentDescription("Play").assertDoesNotExist()
        rule.onRoot().performTouchInput { click(center) }
        rule.onNodeWithText("Stop").performClick()
        rule.waitForIdle()
        Assert.assertNull(AudioDeck.current)
    }

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-hdpi")
    fun landscapeAudio() {
        openAudio()
        shot("LandscapeAudio")
        rule.onNodeWithText("Stop").performClick()
    }

    @Test
    @Config(shadows = [TestRenderer::class, TestPage::class])
    fun documentReader() {
        val f = File(rule.activity.cacheDir, "reading.pdf").apply { writeText("simulation") }
        val i =
            Item(
                android.net.Uri.fromFile(f).toString(),
                "reading.pdf",
                "application/pdf",
                f.length(),
                1000,
            )
        fileRows(listOf(i))
        fun enter() {
            rule.onNodeWithText(i.name).performClick()
            rule.waitUntil(15000) {
                rule
                    .onAllNodesWithContentDescription("Jump to page")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
        }
        enter()
        rule.onNodeWithContentDescription("Page 1").assertIsDisplayed()
        rule.onNodeWithContentDescription("Page 2").assertIsDisplayed()
        rule.onNodeWithText("Next page").assertDoesNotExist()
        rule.onNodeWithContentDescription("Favorite").assertDoesNotExist()
        rule.waitUntil(10000) {
            rule.onAllNodes(hasStateDescription("Ready")).fetchSemanticsNodes().size >= 2
        }
        shot("Reader")
        rule.onRoot().performTouchInput { swipeUp() }
        rule.onNodeWithContentDescription("Jump to page").performClick()
        rule.onNode(hasSetTextAction() and hasText("Page 1–240")).performTextInput("136")
        rule.onNodeWithText("Go").performClick()
        rule.onNodeWithContentDescription("Page 136").assertIsDisplayed()
        rule.onRoot().performTouchInput { doubleClick(center) }
        rule.onNode(hasStateDescription("Zoomed PDF")).assertExists()
        rule.onRoot().performTouchInput { doubleClick(center) }
        rule.onNode(hasStateDescription("Fit to width")).assertExists()
        rule.onNodeWithContentDescription("Page 136").assertIsDisplayed()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Open with").assertExists()
        rule.onNodeWithContentDescription("Close panel").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitUntil(10000) { TestRenderer.closed }
        enter()
        rule.onNodeWithContentDescription("Page 136").assertIsDisplayed()
        rule.onRoot().performTouchInput {
            down(0, center - Offset(60f, 0f))
            down(1, center + Offset(60f, 0f))
            moveTo(0, center - Offset(112f, 0f))
            moveTo(1, center + Offset(112f, 0f))
            up(0)
            up(1)
        }
        rule.onNode(hasStateDescription("Zoomed PDF")).assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
    }

    @Test
    @Config(
        qualifiers = "w844dp-h390dp-land-night-hdpi",
        shadows = [TestRenderer::class, TestPage::class],
    )
    fun darkReaderAndDamage() {
        val f = File(rule.activity.cacheDir, "manual.pdf").apply { writeText("fixture") }
        val i =
            Item(
                android.net.Uri.fromFile(f).toString(),
                f.name,
                "application/pdf",
                f.length(),
                1000,
            )
        fileRows(listOf(i))
        rule.onNodeWithText(i.name).performClick()
        rule.waitUntil(15000) {
            rule
                .onAllNodesWithContentDescription("Jump to page")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                rule.onAllNodes(hasStateDescription("Ready")).fetchSemanticsNodes().isNotEmpty()
        }
        shot("ReaderLandscapeDark")
        rule.onRoot().performTouchInput { click(center) }
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithContentDescription("Jump to page").assertDoesNotExist()
        rule.onRoot().performTouchInput { click(center) }
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitUntil(10000) { TestRenderer.closed }
        f.writeBytes(byteArrayOf())
        rule.onNodeWithText(i.name).performClick()
        rule.waitUntil(10000) {
            rule
                .onAllNodesWithText("Cannot open this PDF", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        rule.onNodeWithContentDescription("Back").performClick()
    }

    @Test
    @Config(shadows = [TestRenderer::class, TestPage::class])
    fun fastReader() {
        val f = File(rule.activity.cacheDir, "fast.pdf").apply { writeText("fixture") }
        val i =
            Item(android.net.Uri.fromFile(f).toString(), f.name, "application/pdf", f.length(), 0)
        fileRows(listOf(i))
        rule.onNodeWithText(i.name).performClick()
        val handle = rule.onNodeWithContentDescription("Scroll PDF pages")
        rule.waitUntil(15000) {
            rule
                .onAllNodesWithContentDescription("Scroll PDF pages")
                .fetchSemanticsNodes()
                .isNotEmpty() && TestRenderer.renders >= 2
        }
        fun location() = handle.fetchSemanticsNode().boundsInRoot.center
        val top = location()
        rule.onRoot().performTouchInput {
            down(top)
            repeat(30) { moveBy(Offset(0f, 14f), 8) }
        }
        val halfway = location()
        Assert.assertTrue(halfway.y > top.y + 300)
        rule.onNodeWithContentDescription("Jump to page").assertDoesNotExist()
        shot("PdfDragging")
        rule.onRoot().performTouchInput {
            moveBy(Offset(0f, 760f))
            up()
        }
        val lastPage = hasContentDescription("Page 240") and hasStateDescription("Ready")
        rule.waitUntil(5000) {
            rule.onAllNodesWithText("240 / 240").fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(lastPage).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNode(lastPage).assertIsDisplayed()
        shot("ReaderEnd")
        Assert.assertTrue(
            "unexpected page churn: ${TestRenderer.renders}",
            TestRenderer.renders < 18,
        )
        val bottom = location()
        rule.onRoot().performTouchInput {
            down(bottom)
            moveTo(top - Offset(0f, 50f))
            up()
        }
        rule.waitUntil(3000) {
            rule.onAllNodesWithText("1 / 240").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onRoot().performTouchInput { doubleClick(center) }
        rule.onNode(hasStateDescription("Zoomed PDF")).assertExists()
        handle.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
            it(136f)
        }
        rule.onNodeWithContentDescription("Page 136").assertIsDisplayed()
        rule.onNode(hasStateDescription("Zoomed PDF")).assertExists()
        rule.mainClock.advanceTimeBy(3000)
        handle.assertDoesNotExist()
        rule.onRoot().performTouchInput { swipeUp() }
        handle.assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
    }

    @Test
    fun autoplayRoutes() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        val movie = File("src/androidTest/assets/test-motion.mp4").absoluteFile
        val tone = File("src/androidTest/assets/tone.wav").absoluteFile
        val video =
            Item(
                android.net.Uri.fromFile(movie).toString(),
                "Screenshot-movie.mp4",
                "video/mp4",
                movie.length(),
                1,
            )
        val audio =
            Item(
                android.net.Uri.fromFile(tone).toString(),
                tone.name,
                "audio/wav",
                tone.length(),
                1,
            )
        vm.photos.value = listOf(video)
        fun checkPlayer() {
            rule.onNodeWithContentDescription("Pause").performClick()
            rule.onNodeWithContentDescription("Play").assertExists()
            rule.onNodeWithContentDescription("Back").performClick()
        }
        for (tab in listOf("Space", "Search", "Files")) {
            rule.onAllNodesWithText(tab).onLast().performClick()
            rule.waitUntil(10000) {
                rule.onAllNodesWithContentDescription(video.name).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription(video.name).performScrollTo().performClick()
            checkPlayer()
        }
        // Feed local fixtures into the combined category source, independent of grants.
        vm.photos.value = listOf(video, audio)
        for ((category, item) in listOf("Videos" to video, "Audio" to audio)) {
            rule.onNodeWithText(category).performScrollTo().performClick()
            rule.waitUntil(10000) {
                rule.onAllNodesWithText(item.name).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText(item.name).performClick()
            rule.onNodeWithContentDescription("Pause").performClick()
            if (item.audio) rule.onNodeWithText("Stop").performClick()
            else rule.onNodeWithContentDescription("Back").performClick()
            rule.onNodeWithContentDescription("Back to locations").performClick()
        }
        rule.runOnIdle { Assert.assertNull(AudioDeck.current) }
    }

    @Test
    fun silentPreviewAndAutoplay() {
        val f = File("src/androidTest/assets/tone.wav").absoluteFile
        val audio = Item(android.net.Uri.fromFile(f).toString(), f.name, "audio/wav", f.length(), 1)
        val vm = fileRows(listOf(audio))
        rule.onNodeWithText(f.name).performTouchInput { longClick() }
        rule.onNodeWithText("1 selected").assertExists()
        rule.onNodeWithText(f.name).performClick()
        rule.onNodeWithContentDescription("Play").assertExists()
        rule.runOnIdle { Assert.assertNull(AudioDeck.current) }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Cancel selection").performClick()
        rule.onNodeWithText(f.name).performClick()
        rule.onNodeWithContentDescription("Pause").performClick()
        val player = rule.runOnIdle { requireNotNull(AudioDeck.current).player }
        rule.runOnUiThread {
            player.seekTo(1200L)
            rule.activity.onConfigurationChanged(
                Configuration(rule.activity.resources.configuration).apply {
                    orientation = Configuration.ORIENTATION_LANDSCAPE
                }
            )
        }
        rule.onNodeWithText("Mute").performClick()
        rule.runOnIdle {
            Assert.assertSame(player, AudioDeck.current?.player)
            Assert.assertFalse(player.playWhenReady)
            Assert.assertEquals(1200L, player.currentPosition)
        }
        rule.onNodeWithContentDescription("Play").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { Assert.assertSame(player, AudioDeck.current?.player) }
        val file = File("src/androidTest/assets/test-motion.mp4").absoluteFile
        vm.files.value =
            listOf(
                Item(
                    android.net.Uri.fromFile(file).toString(),
                    file.name,
                    "video/mp4",
                    file.length(),
                    1,
                )
            )
        rule.waitUntil(10000) {
            rule.onAllNodesWithText(file.name).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(file.name).performClick()
        rule.onNodeWithContentDescription("Pause").performClick()
        rule.runOnIdle { Assert.assertNull(AudioDeck.current) }
        rule.onNodeWithContentDescription("Back").performClick()
    }

    @Test
    fun glideFiles() {
        val rows =
            List(60) {
                Item(
                    "content://test/$it",
                    "file-$it.dat",
                    "application/octet-stream",
                    it.toLong(),
                    1,
                )
            }
        val vm = fileRows(rows)
        fun center(n: Int) =
            rule.onNodeWithText(rows[n].name).fetchSemanticsNode().boundsInRoot.center
        fun glide(a: Offset, b: Offset) {
            rule.onRoot().performTouchInput {
                down(a)
                advanceEventTime(650)
                moveTo(b)
                moveTo(a)
                up()
            }
        }
        glide(center(0), center(3))
        rule.onNodeWithText("4 selected").assertExists()
        rule.onNodeWithContentDescription("Select file-2.dat").performClick().assertIsOff()
        rule.onNodeWithText("file-1.dat").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("3 selected").assertExists()
        rule.onNodeWithText("Open with").assertDoesNotExist()
        Assert.assertTrue(vm.trashRequest.value.isEmpty())
        shot("FilesGlide")
        rule.onNodeWithContentDescription("Cancel selection").performClick()
        rule.onNodeWithContentDescription("File options").performClick()
        rule.onNodeWithText("Grid view").performClick()
        rule.waitUntil(12000) {
            rule
                .onAllNodesWithText("Unknown size", substring = true)
                .fetchSemanticsNodes()
                .isEmpty() && center(0).y == center(2).y
        }
        glide(center(0), center(2))
        rule.onNodeWithText("3 selected").assertExists()
        rule.onNodeWithContentDescription("Select file-0.dat").assertIsOn()
        val start = center(3)
        rule.onRoot().performTouchInput {
            down(start)
            advanceEventTime(700)
            repeat(28) { moveTo(Offset(start.x, height * .91f), 32L) }
            up()
        }
        rule.onNode(hasStateDescription("Collapsed")).assertExists()
        rule.onNodeWithContentDescription("Cancel selection").assertExists()
        rule.onNodeWithText("Open with").assertDoesNotExist()
        Assert.assertTrue(vm.trashRequest.value.isEmpty())
    }

    @Test
    fun glideSpaceAndSearch() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        vm.photos.value =
            List(80) {
                Item(
                    "content://test/$it",
                    "Screenshot-$it.dat",
                    "application/octet-stream",
                    32,
                    1000,
                )
            }
        for (tab in listOf("Space", "Search")) {
            rule.onAllNodesWithText(tab).onLast().performClick()
            rule.waitUntil(15000) {
                rule
                    .onAllNodesWithText("Screenshot-2.dat", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty() ||
                    rule.onAllNodesWithText("Screenshots · 80").fetchSemanticsNodes().isNotEmpty()
            }
            val cells = rule.onAllNodes(hasClickAction() and hasText("DAT"))
            val start =
                if (tab == "Space") cells[0].fetchSemanticsNode().boundsInRoot.center
                else
                    rule.onNodeWithText("Screenshot-0.dat").fetchSemanticsNode().boundsInRoot.center
            val end =
                if (tab == "Space") cells[2].fetchSemanticsNode().boundsInRoot.center
                else
                    rule.onNodeWithText("Screenshot-2.dat").fetchSemanticsNode().boundsInRoot.center
            rule.onRoot().performTouchInput {
                down(start)
                advanceEventTime(700)
                moveTo(end)
                up()
            }
            rule.onNodeWithText("3 selected").assertExists()
            rule.onNodeWithContentDescription("Select Screenshot-0.dat").assertIsOn()
            rule.onNodeWithContentDescription("Cancel selection").performClick()
        }
    }

    @Test
    fun topReturn() {
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        rule.waitUntil(15000) { !vm.loading.value }
        vm.photos.value =
            List(6000) {
                Item(
                    "content://test/$it",
                    "Screenshot-$it.dat",
                    "application/octet-stream",
                    32,
                    1000,
                )
            }
        rule.onAllNodesWithText("Search").onLast().performClick()
        rule.waitUntil(15000) {
            rule.onAllNodesWithText("Screenshot-0.dat").fetchSemanticsNodes().isNotEmpty()
        }
        val grid = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
        val before = vm.revision.value
        for (index in listOf(4, 5200)) {
            grid.performScrollToIndex(index)
            rule.onNode(hasStateDescription("Collapsed")).assertExists()
            rule.onAllNodesWithText("Search").onLast().performClick()
            // A headless window may idle while the viewport awaits its first draw.
            rule.mainClock.advanceTimeBy(650)
            rule.waitUntil(3000) {
                rule.onAllNodes(hasStateDescription("Expanded")).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNode(hasStateDescription("Expanded")).assertExists()
            rule.onNodeWithText("Screenshot-0.dat").assertIsDisplayed()
        }
        // Deliver two taps before the next frame, draw the outgoing viewport,
        // then interrupt it. No underlying file may open from that touch.
        grid.performScrollToIndex(4500)
        val view = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.mainClock.autoAdvance = false
        try {
            repeat(2) { rule.onAllNodesWithText("Search").onLast().performClick() }
            rule.mainClock.advanceTimeByFrame()
            rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
            rule.mainClock.advanceTimeBy(64)
            rule.onRoot().performTouchInput { click(center) }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Back").assertDoesNotExist()
        repeat(4) {
            grid.performScrollToIndex(500)
            rule.onNodeWithText("Screenshot-499.dat").assertExists()
            openPopulatedTab("Space")
            openPopulatedTab("Search")
            rule.onNodeWithText("Screenshot-499.dat").assertExists()
        }
        Assert.assertEquals(before, vm.revision.value)
    }

    private fun waitText(text: String) {
        rule.waitUntil(10000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun newAndExistingAlbum() {
        photoRows(10)
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val items = vm.photos.value
        // Other visual fixtures can leave the same Robolectric sandbox populated.
        kotlinx.coroutines.runBlocking {
            rule.activity.settings.edit { it.remove(albumNames) }
            for (m in vm.notes.observe().first()) if (m.album.isNotBlank())
                vm.notes.save(m.copy(album = ""))
        }
        rule.waitUntil(10000) { vm.memos.value.values.none { it.album.isNotBlank() } }
        fun select(n: Int) {
            rule.onNodeWithContentDescription(items[n].name).performTouchInput { longClick() }
        }
        select(0)
        rule.onNodeWithContentDescription("Add to album").performClick()
        rule.waitUntil(10000) {
            rule.onAllNodesWithContentDescription("New album").fetchSemanticsNodes().isNotEmpty()
        }
        waitText("No albums yet")
        shot("AlbumsEmpty")
        rule.onNodeWithContentDescription("New album").performClick()
        rule.onNodeWithText("Create").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).assertIsFocused()
        rule.onNode(hasSetTextAction()).performTextInput("Family")
        rule.onNodeWithText("Create").assertIsEnabled()
        shot("AlbumName")
        rule.onNodeWithText("Create").performClick()
        fun completed(count: Int) {
            rule.waitUntil(12000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(java.time.Duration.ofMillis(32))
                check(vm.message.value.isEmpty()) { vm.message.value }
                vm.actions.request.value == null &&
                    vm.memos.value.values.count { it.album == "Family" } == count
            }
            rule.waitForIdle()
        }
        completed(1)
        Assert.assertEquals("Family", vm.memos.value[items.first().uri]?.album)
        select(1)
        rule.onNodeWithContentDescription("Select " + items[2].name).performClick()
        rule.onNodeWithContentDescription("Add to album").performClick()
        waitText("1 photo")
        rule.onNodeWithContentDescription("New album").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("  FAMILY ")
        rule.onNodeWithText("Create").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).assertIsFocused()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Family").performClick()
        completed(3)
        rule.runOnIdle { vm.actions.show(listOf(items.first()), true) }
        waitText("3 photos")
        rule.onNodeWithText("Family").performClick()
        completed(3)
        Assert.assertEquals(3, vm.memos.value.values.count { it.album == "Family" })
        Assert.assertTrue(items.all { File(it.id.path!!).exists() })
    }

    @Test fun albumPickerLight() = albumPicker()

    @Test
    @Config(qualifiers = "w390dp-h844dp-night-hdpi")
    fun albumPickerDark() = albumPicker("Dark")

    private fun albumPicker(suffix: String = "") {
        photoRows(12)
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val names = listOf("Family", "Journey", "Landscapes", "Weekend", "Recipes", "Garden")
        val items =
            vm.photos.value.mapIndexed { n, item ->
                val name = names[n / 2]
                val volume = if (name == "Garden") "abcd-1234" else "external_primary"
                item.copy(album = name, location = "$volume:Pictures/$name/${item.name}")
            }
        vm.cards.value = setOf("abcd-1234")
        vm.photos.value = items
        kotlinx.coroutines.runBlocking {
            for ((n, i) in items.withIndex()) vm.notes.save(Memo(i.uri, album = names[n / 2]))
        }
        rule.runOnIdle { vm.actions.show(items.take(2), true) }
        waitText("Family")
        shot("Albums" + suffix, true)
        if (suffix == "Dark") {
            rule.onNodeWithContentDescription("New album").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("Winter")
            shot("AlbumNameDark")
            rule.onNodeWithText("Cancel").performClick()
        }
        rule.onNodeWithText("Move").performClick()
        waitText("Browse folders")
        waitText("Family")
        fun checkDestinations() {
            rule.onNode(hasText("Garden") and hasContentDescription("SD card")).assertIsDisplayed()
            rule.onNode(hasText("Family") and hasContentDescription("SD card")).assertDoesNotExist()
            for (raw in listOf("external_primary", "Internal storage", "abcd-1234", "Pictures"))
                rule.onAllNodesWithText(raw, substring = true).assertCountEquals(0)
        }
        checkDestinations()
        shot("AlbumMove" + suffix, true)
        rule.onNodeWithText("Copy").performClick()
        checkDestinations()
        rule.onNodeWithText("Browse folders").performClick()
        waitText("Choose storage with Android")
        rule.onNodeWithText("Copy Here").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { vm.actions.show(items.take(2)) }
        waitText("Choose storage with Android")
        rule.onNodeWithText("Move").performClick()
        rule.onNodeWithText("Move Here").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()
    }

    @Test
    fun albumFolderNavigation() {
        photoRows(3)
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val drive = File(rule.activity.cacheDir, "Removable").apply { mkdirs() }
        val camera = File(drive, "Camera").apply { mkdir() }
        vm.roots.value = listOf(Volume("SD card", drive, 100000000, 200000000, "test"))
        rule.runOnIdle { vm.actions.show(vm.photos.value.take(2), true) }
        rule.onNodeWithText("Copy").performClick()
        waitText("Browse folders")
        rule.onNodeWithText("Browse folders").performClick()
        waitText("SD card")
        rule.onNodeWithText("SD card").performClick()
        waitText("Camera")
        rule.onNodeWithText("Camera").performClick()
        waitText("No subfolders")
        rule.onNodeWithText("Copy Here").assertIsEnabled()
        rule.onNodeWithContentDescription("New folder").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Trips")
        rule.onNodeWithText("Create").performClick()
        waitText("Trips")
        Assert.assertTrue(File(camera, "Trips").isDirectory)
        rule.onNodeWithContentDescription("Parent folder").performClick()
        waitText("Trips")
        shot("TransferPicker")
        rule.onNodeWithText("Cancel").performClick()
        Assert.assertTrue(File(camera, "Trips").list()!!.isEmpty())
    }

    private fun pumpUntil(predicate: () -> Boolean) {
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        rule.waitUntil(13000) {
            looper.idleFor(java.time.Duration.ofMillis(32))
            predicate()
        }
    }

    @Test
    fun mixedToolbarAndPermanentConfirmation() {
        val rows =
            List(4) {
                Item(
                    "content://media/external/file/$it",
                    "entry$it",
                    "text/plain",
                    5,
                    100,
                    folder = it >= 2,
                )
            }
        val vm = fileRows(rows)
        fun tool(name: String) = rule.onNodeWithContentDescription(name)
        rule.onNodeWithText(rows.last().name).performTouchInput { longClick() }
        fun actions() {
            for (name in
                listOf(
                    "Move",
                    "Copy",
                    "Favorite selected",
                    "Delete",
                    "More options",
                    "Share as ZIP",
                )) tool(name).assertIsDisplayed()
        }
        actions()
        tool("Select entry2").performClick()
        actions()
        rule.onNodeWithText("2 selected").assertExists()
        rule.onNodeWithText("Select all").performClick()
        actions()
        rule.onNodeWithText("4 selected").assertExists()
        shot("MixedSelection")
        tool("More options").performClick()
        rule.onNodeWithText("Compress").assertExists()
        rule.onNodeWithText("Selection information").performClick()
        rule.onNodeWithText("2 files · 2 folders").assertExists()
        tool("Close panel").performClick()
        rule.onNodeWithText("Deselect all").performClick()
        tool("Select entry0").performClick()
        tool("Share selected").assertIsDisplayed()
        tool("Select entry1").performClick()
        tool("More options").performClick()
        waitText("Delete permanently")
        rule.onNodeWithText("Delete permanently").performClick()
        pumpUntil { rule.onAllNodesWithText("Cancel").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Cancel").performClick()
        Assert.assertEquals(rows, vm.files.value)
        Assert.assertTrue(vm.recoveryStore.list().isEmpty())
    }

    @Test
    fun recoverableSelectionUndoAndViewerAdvance() {
        val docs = FolderProviderTest()
        docs.temp.create()
        try {
            docs.fixture()
            val cr = rule.activity.contentResolver
            val dir = treeFolder(docs.tree)
            val files =
                listOf("a.png", "b.mp4", "c.png").map { name ->
                    File(docs.root, name).apply {
                        if (name.endsWith("mp4"))
                            File("src/androidTest/assets/test-motion.mp4").copyTo(this)
                        else
                            outputStream().use { out ->
                                Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
                                    .apply { eraseColor(android.graphics.Color.RED) }
                                    .compress(Bitmap.CompressFormat.PNG, 100, out)
                            }
                    }
                }
            val items =
                cr.children(dir.id)
                    .sortedBy { it.name }
                    .map {
                        it.copy(type = if (it.name.endsWith("png")) "image/png" else "video/mp4")
                    }
            val vm = fileRows(items)
            fun remove() {
                val previous = vm.lastTrash.value
                rule.onNodeWithContentDescription("Delete").performClick()
                pumpUntil {
                    (vm.lastTrash.value != previous &&
                        vm.lastTrash.value.isNotEmpty() &&
                        !vm.busy.value &&
                        rule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty()) ||
                        vm.message.value.isNotEmpty()
                }
                Assert.assertEquals("", vm.message.value)
                rule.onNodeWithText("Move to trash").assertDoesNotExist()
            }
            rule.onNodeWithText("a.png").performTouchInput { longClick() }
            rule.onNodeWithContentDescription("Select c.png").performClick()
            remove()
            Assert.assertFalse(files.first().exists())
            Assert.assertFalse(files.last().exists())
            Assert.assertEquals(2, vm.recoveryStore.list().size)
            shot("TrashUndo")
            val undo = rule.onNodeWithText("Undo").fetchSemanticsNode().boundsInRoot
            val height = rule.onRoot().fetchSemanticsNode().boundsInRoot.height
            Assert.assertTrue(undo.top > height * .5f && undo.bottom < height * .94f)
            rule.onNodeWithText("Undo").performClick()
            pumpUntil { !vm.busy.value && files.all { it.exists() } }
            Assert.assertTrue(vm.recoveryStore.list().isEmpty())
            Assert.assertArrayEquals(files.first().readBytes(), files.last().readBytes())
            vm.files.value = items
            waitText("a.png")
            rule.onNodeWithText("a.png").performClick()
            rule.onNodeWithContentDescription("View item 3").assertExists()
            remove()
            rule.onNodeWithContentDescription("Pause").assertExists()
            val player =
                rule.runOnIdle {
                    rule.activity.window.decorView.allViews
                        .filterIsInstance<PlayerView>()
                        .single()
                        .player as androidx.media3.exoplayer.ExoPlayer
                }
            remove()
            pumpUntil { !files[1].exists() && !vm.busy.value }
            rule.runOnIdle { Assert.assertTrue(player.isReleased) }
            rule.onNodeWithContentDescription("Edit").assertExists()
            rule.onNodeWithContentDescription("View item 2").assertDoesNotExist()
            remove()
            pumpUntil { vm.recoveryStore.list().size == 3 && !vm.busy.value }
            rule.onNodeWithContentDescription("Back").assertDoesNotExist()
            Assert.assertTrue(files.none { it.exists() })
            for (record in vm.recoveryStore.list()) vm.recoveryStore.purge(record)
        } finally {
            docs.temp.delete()
        }
    }

    @Test
    fun unsupportedTrashRetainsViewer() {
        val rows = listOf(Item("content://unsupported/1", "locked.png", "image/png", 2, 5))
        val vm = fileRows(rows)
        rule.onNodeWithText("locked.png").performClick()
        rule.onNodeWithContentDescription("Delete").performClick()
        pumpUntil { vm.message.value.contains("no recoverable bin") }
        rule.onNodeWithText("Delete permanently").assertDoesNotExist()
        rule.onNodeWithText("OK").performClick()
        rule.onNodeWithContentDescription("Back").assertExists()
        Assert.assertEquals(rows, vm.files.value)
    }
    @Test
    fun quickGroupAndScroll() {
        photoRows(120)
        val group = rule.onNode(hasContentDescription("Select group ", substring = true))
        group.assertIsOff().performClick()
        rule.onNodeWithText("120 selected").assertExists()
        group.assertIsOn()
        rule.onNodeWithContentDescription("Select Glide-0.png").performClick()
        rule.onNodeWithText("119 selected").assertExists()
        group.performClick()
        rule.onNodeWithText("120 selected").assertExists()
        group.performClick()
        rule.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        val grid = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
        val handle = rule.onNodeWithContentDescription("Fast scroll")
        handle.assertDoesNotExist()
        grid.performTouchInput { swipeUp(durationMillis = 600) }
        handle.assertExists()
        shot("PhotoHandle")
        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, 1800f))
            up()
        }
        rule.onNodeWithContentDescription("Glide-119.png").assertIsDisplayed()
        rule.onNodeWithContentDescription("Cancel selection").assertDoesNotExist()
        handle.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(0f) }
        rule.onNodeWithContentDescription("Glide-0.png").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(SCROLL_HOLD + 500)
        handle.assertDoesNotExist()
        photoRows(1)
        grid.performTouchInput { swipeUp() }
        handle.assertDoesNotExist()
    }

    @Test
    fun duplicateCameraFoldersHaveIndependentSelections() {
        photoRows(3)
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val prefs = rule.activity.settings
        try {
            val folders = listOf("external_primary:Pictures/Camera", "abcd-1234:DCIM/Camera",
                "external_primary:DCIM/camera")
            vm.photos.value = vm.photos.value.mapIndexed { i, row ->
                row.copy(location = folders[i] + "/" + row.name, album = folders[i])
            }
            vm.cards.value = setOf("abcd-1234")
            val more = rule.onNodeWithContentDescription("More collections")
            more.performClick()
            val card = hasText("Camera") and hasContentDescription("SD card")
            val phone = hasText("Camera") and hasClickAction() and !hasContentDescription("SD card")
            pumpUntil { rule.onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodesWithText("Camera").assertCountEquals(2)
            rule.onNode(phone).assertIsNotSelected()
            rule.onNode(card).assertIsNotSelected().performClick()
            pumpUntil { rule.onAllNodesWithContentDescription("Clear collection").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("Glide-1.png").assertIsDisplayed()
            rule.onNodeWithContentDescription("Glide-0.png").assertDoesNotExist()
            more.performClick()
            rule.onNode(card).assertIsSelected()
            shot("AlbumChoices")
            rule.onNode(phone).assertIsNotSelected().performClick()
            pumpUntil { rule.onAllNodesWithContentDescription("Glide-0.png").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("Glide-1.png").assertDoesNotExist()
            rule.onNodeWithContentDescription("Glide-2.png").assertIsDisplayed()
            more.performClick()
            rule.onNode(phone and hasText("2")).assertIsSelected()
            rule.onNode(card and hasText("1")).assertIsNotSelected()
            shot("GroupedCamera")
            rule.onNode(phone).performClick()
            rule.onNodeWithContentDescription("Clear collection").performClick()
        } finally {
            kotlinx.coroutines.runBlocking { prefs.edit { it.remove(collectionKey) } }
        }
    }

    @Test
    fun matchingDestinationsRequireExplicitFolderChoice() {
        photoRows(5)
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val rows = vm.photos.value.mapIndexed { i, row ->
            val parent = listOf("Pictures/Camera", "DCIM/camera", "Backup/CAMERA", "DCIM/Camera", "Download/Trip")[i]
            val volume = if (i == 3) "abcd-1234" else "external_primary"
            row.copy(location = "$volume:$parent/" + row.name)
        }
        vm.cards.value = setOf("abcd-1234")
        vm.photos.value = rows
        rule.runOnIdle { vm.actions.show(rows.takeLast(1), true) }
        for (mode in listOf("Move", "Copy")) {
            rule.onNodeWithText(mode).performClick()
            val phone = hasText("Camera") and hasText("3 photos") and !hasContentDescription("SD card")
            pumpUntil { rule.onAllNodes(phone).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodesWithText("Camera").assertCountEquals(2)
            rule.onNode(hasText("Camera") and hasText("1 photo") and hasContentDescription("SD card"))
                .assertIsDisplayed()
            for (raw in listOf("external_primary", "abcd-1234", "DCIM", "Pictures", "Backup"))
                rule.onAllNodesWithText(raw, substring = true).assertCountEquals(0)
            shot("Camera" + mode, true)
            rule.onNode(phone).performClick()
            waitText("Choose Camera folder")
            val confirm = rule.onNodeWithText("$mode here")
            confirm.assertIsNotEnabled()
            val pictures = rule.onNodeWithText("Internal storage › Pictures › Camera")
            val dcim = rule.onNodeWithText("Internal storage › DCIM › camera")
            rule.onNodeWithText("Internal storage › Backup › CAMERA").assertIsNotSelected()
            pictures.assertIsNotSelected().performClick().assertIsSelected()
            confirm.assertIsEnabled()
            dcim.performClick().assertIsSelected()
            pictures.assertIsNotSelected()
            rule.onNodeWithText("Cancel").performClick()
            Assert.assertNull(vm.actions.progress.value)
            Assert.assertEquals(rows, vm.photos.value)
        }
        rule.onNodeWithContentDescription("Close album picker").performClick()
    }

    @Test
    fun rememberCameraAndCheckmark() {
        photoRows(3)
        val vm = androidx.lifecycle.ViewModelProvider(rule.activity)[Library::class.java]
        val prefs = rule.activity.settings
        try {
            vm.photos.value = vm.photos.value.mapIndexed { i, row ->
                row.copy(location = "external_primary:DCIM/" +
                    (if (i == 0) "Camera" else "Trips") + "/" + row.name, album = if (i == 0) "Camera" else "Trips")
            }
            rule.onNodeWithContentDescription("More collections").performClick()
            waitText("Camera")
            rule.onNodeWithText("Camera").performClick()
            pumpUntil { rule.onAllNodesWithContentDescription("Clear collection").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("Glide-1.png").assertDoesNotExist()
            rule.onNodeWithText("Files").performClick()
            rule.onAllNodesWithText("Photos").onLast().performClick()
            waitText("Camera")
            val key = kotlinx.coroutines.runBlocking { prefs.data.first()[collectionKey] }
            Assert.assertEquals("album:external_primary:camera", key)
            rule.onNodeWithContentDescription("Clear collection").performClick()
        } finally {
            kotlinx.coroutines.runBlocking { prefs.edit { it.remove(collectionKey) } }
        }
    }
}
