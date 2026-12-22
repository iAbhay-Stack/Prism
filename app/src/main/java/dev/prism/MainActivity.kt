package dev.prism

import android.content.*
import android.os.*
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.datastore.preferences.core.*
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class MainActivity : FragmentActivity() {
    var audioRequest by mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == OPEN_AUDIO) audioRequest++
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.action == OPEN_AUDIO) audioRequest++
        enableEdgeToEdge()
        setContent { Home(viewModel()) }
    }
}

val tabs = listOf("Photos", "Files", "Space", "Clean", "Search")

@OptIn(ExperimentalFoundationApi::class, coil.annotation.ExperimentalCoilApi::class)
@Composable
fun Home(vm: Library) {
    val ctx = LocalActivity.current as MainActivity
    val stored by ctx.settings.data.collectAsStateWithLifecycle<Preferences?>(null)
    val prefs = stored ?: return
    val scope = rememberCoroutineScope()
    val historyKey = stringPreferencesKey("recent")
    val recent =
        remember(prefs[historyKey]) {
            prefs[historyKey].orEmpty().lines().filter(String::isNotBlank)
        }
    val keyboard = LocalSoftwareKeyboardController.current
    fun get(k: String) = prefs[intPreferencesKey(k)] ?: 0
    fun set(k: String, v: Int) {
        scope.launch { ctx.settings.edit { it[intPreferencesKey(k)] = v } }
    }
    val dark =
        when (get("Theme")) {
            1 -> false
            2 -> true
            else -> isSystemInDarkTheme()
        }
    val colors =
        remember(dark) {
            if (dark)
                darkColorScheme(
                    primary = Color(0xffa8c7ff),
                    surface = Color(0xff202128),
                    background = Color(0xff08090b),
                )
            else
                lightColorScheme(
                    primary = Color(0xff0969d7),
                    surface = Color.White,
                    background = Color(0xfff3f4f8),
                )
        }
    if (
        prefs[setupDone] != true &&
            ctx.intent.action != Intent.ACTION_SEND &&
            ctx.intent.action != OPEN_AUDIO
    ) {
        MaterialTheme(colorScheme = colors) {
            Setup(dark) { scope.launch { ctx.settings.edit { it[setupDone] = true } } }
        }
        return
    }
    val loader = remember {
        ImageLoader.Builder(ctx.applicationContext)
            .components { add(VideoFrameDecoder.Factory()) }
            .build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    val chosen = remember { mutableStateMapOf<String, Unit>() }
    var selecting by remember { mutableStateOf(false) }
    fun stopSelection() {
        selecting = false
        chosen.clear()
    }
    val media by vm.photos.collectAsStateWithLifecycle()
    val files by vm.files.collectAsStateWithLifecycle()
    val memos by vm.memos.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val operation by vm.actions.request.collectAsStateWithLifecycle()
    val copies by vm.copies.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    // Capture the destination once. Nested lazy layouts can otherwise read the next
    // tab together with the outgoing tab's still-loading groups and clamp its scroll.
    val tab = selectedTab
    var options by rememberSaveable { mutableStateOf(false) }
    var vault by remember { mutableStateOf(false) }
    val playback = remember { PlaybackRequest() }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var origin by remember { mutableStateOf<Rect?>(null) }
    val crumbs by vm.crumbs.collectAsStateWithLifecycle()
    val manager by vm.manager.collectAsStateWithLifecycle()
    val audioGranted by vm.audioGranted.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    var category by rememberSaveable { mutableStateOf("All") }
    var hub by rememberSaveable { mutableStateOf("") }
    var bin by rememberSaveable { mutableStateOf(false) }
    var folderSearch by rememberSaveable { mutableStateOf("") }
    var grouping by rememberSaveable { mutableStateOf("All") }
    var popup by remember { mutableStateOf("") }
    var fileMenu by remember { mutableStateOf<FileAnchor?>(null) }
    var context by remember { mutableStateOf<Item?>(null) }
    val hidden = get("Hidden") == 1
    val width =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width.toDp().value.toInt()
        }
    val lowRam =
        remember(ctx) {
            ctx.getSystemService(android.app.ActivityManager::class.java).isLowRamDevice
        }
    val power by
        produceState(false, ctx) {
            val service = ctx.getSystemService(PowerManager::class.java)
            val listener =
                object : android.content.BroadcastReceiver() {
                    override fun onReceive(context: android.content.Context, intent: Intent) {
                        value = service.isPowerSaveMode
                    }
                }
            androidx.core.content.ContextCompat.registerReceiver(
                ctx,
                listener,
                android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            value = service.isPowerSaveMode
            awaitDispose { ctx.unregisterReceiver(listener) }
        }
    val quality =
        when {
            Build.VERSION.SDK_INT < 31 -> 2
            get("Glass") != 0 -> get("Glass")
            lowRam || power -> 2
            Build.VERSION.SDK_INT >= 33 -> 1
            else -> 3
        }
    val reduced = get("Motion") == 1
    LaunchedEffect(crumbs, hub) {
        folderSearch = ""
        category = "All"
        stopSelection()
    }
    LaunchedEffect(access, manager, hidden) { stopSelection() }
    DisposableEffect(dark) {
        val controller = WindowCompat.getInsetsController(ctx.window, ctx.window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
        onDispose {}
    }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by remember { mutableStateOf(savedCollection(prefs)) }
    fun chooseCollection(id: String) {
        filter = id
        scope.launch { ctx.settings.edit { it[collectionKey] = id } }
    }
    val sort = FileOrder.read(prefs, tab == 1 && category == "Recent")
    var mkdir by remember { mutableStateOf(false) }
    LaunchedEffect(tab, options, filter, category, query, folderSearch) {
        fileMenu = null
        stopSelection()
    }
    BackHandler(selecting) { stopSelection() }
    val states = List(5) { rememberLazyGridState() }
    val settingsScroll = rememberScrollState()
    val layer = rememberGraphicsLayer()
    var barHeight by remember { mutableIntStateOf(0) }
    val barPadding = with(LocalDensity.current) { barHeight.toDp() + 10.dp }
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { vm.resume() }
    val folder =
        rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
            if (uri != null)
                vm.runIO {
                    ctx.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    vm.browse(listOf(requireNotNull(DocumentFile.fromTreeUri(ctx, uri))))
                    withContext(Dispatchers.Main) {
                        hub = ""
                        vm.resume()
                    }
                }
        }
    LifecycleResumeEffectCompat(vm)
    // Category, gallery and Space screens never need to combine the open
    // directory with the media library. Filter and de-duplicate off the UI thread.
    val roots by vm.roots.collectAsStateWithLifecycle()
    val cards by vm.cards.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    // Migrate only the previous path ID, without overwriting a new user choice.
    LaunchedEffect(Unit) {
        val old = prefs[collectionKey]
        if (old?.startsWith("folder:") == true) ctx.settings.edit {
            if (it[collectionKey] == old) it[collectionKey] = savedCollection(it)
        }
    }
    // The same URI can be the only row on both sides of category navigation.
    // Lazy item lambdas must observe the destination even when the list is equal.
    val browsing by rememberUpdatedState(tab == 1 && hub.isNotEmpty())
    val filesHome by rememberUpdatedState(tab == 1 && !browsing && crumbs.isEmpty())
    // Expand the index only the first time hidden paths are requested.
    // Subsequent toggles re-filter cached pages, including transfer edits.
    var expanded by remember { mutableStateOf(hidden) }
    LaunchedEffect(hidden, crumbs) {
        if (hidden) expanded = true
        else {
            val first = crumbs.indexOfFirst { it.startsWith(".") }
            if (first >= 0 && vm.path.size == crumbs.size) {
                val parent = vm.path.take(first)
                vm.runIO { vm.browse(parent) }
            }
        }
    }
    val includeHidden = expanded || hidden
    val localRevision by vm.folderRevision.collectAsStateWithLifecycle()
    val index =
        remember(
            roots.map { it.root },
            saved,
            manager,
            access,
            audioGranted,
            includeHidden,
            localRevision,
        ) {
            CategoryIndex(
                ctx,
                if (manager) roots else emptyList(),
                saved.map { it.second },
                includeHidden,
                skipVisual = access == LibraryAccess.Full && !manager,
            )
        }
    var changedEntries by remember(index) { mutableStateOf<Map<String, Item?>>(emptyMap()) }
    LaunchedEffect(index) {
        vm.actions.edits.collect { edits ->
            val previous = changedEntries
            changedEntries = withContext(Dispatchers.Default) { previous + edits }
        }
    }
    val searching = tab == 4 && query.isNotBlank()
    val recursive = tab == 1 && !browsing && !filesHome &&
        category == "All" && folderSearch.isNotBlank()
    val folderCategory = tab == 1 && !browsing && !filesHome && category != "All" && category != "Favorites"
    val datedFiles = tab == 1 && (hub == "Recent" || folderCategory && category == "Recent")
    val needsCatalog = browsing || filesHome || searching || recursive || folderCategory
    val pages =
        if (needsCatalog) index.pages.map { it.collectAsStateWithLifecycle().value }
        else emptyList()
    // Reuse the same cached volume scans as Files. Never widen limited photo access
    // through directory grants, or walk unrelated SAF trees for the Photos screen.
    val supplement = manager && access == LibraryAccess.Full && roots.isNotEmpty()
    val scanPhotos = supplement && tab == 0
    LaunchedEffect(index, needsCatalog, scanPhotos, options) {
        if ((needsCatalog || scanPhotos) && !options) {
            if (searching || recursive) delay(180)
            index.load(vm.revision, includeTrees = needsCatalog)
        }
    }
    val photoPages by key(index, supplement) {
        produceState(emptyList<CatalogPage>()) {
            if (supplement) {
                combine(index.pages.take(1 + roots.size)) { it.toList() }
                    .filter { batch -> batch.none { it.loading } }
                    .collect { value = it }
            }
        }
    }
    val eligible by key(access, manager, roots.map { it.id }) {
        produceState(emptyList<Item>(), media, photoPages, changedEntries) {
            value = withContext(Dispatchers.Default) { uniquePhotos(media, photoPages, changedEntries) }
        }
    }
    val created = prefs[albumNames].orEmpty()
    val gallery by key(access, manager) {
        produceState(remember { PhotoIndex() }, eligible, memos, created) {
            value = withContext(Dispatchers.Default) { PhotoIndex(eligible, memos, created) }
        }
    }
    LaunchedEffect(filter, gallery, photoPages, loading) {
        val selected = filter
        if (!loading && selected.startsWith("album:") && gallery.items(selected).isEmpty() &&
            withContext(Dispatchers.Default) { confirmedMissing(selected, photoPages) } &&
            selected == filter
        ) chooseCollection("All")
    }
    fun refreshCategory() {
        vm.folderRevision.update { it + 1 }
        vm.resume()
    }
    DisposableEffect(ctx, vm) {
        // Mounted-volume grants can change without pausing the activity.
        val watcher =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    fileMenu = null
                    stopSelection()
                    vm.cards.value = emptySet()
                    refreshCategory()
                }
            }
        val storageEvents =
            IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
                addDataScheme("file")
            }
        androidx.core.content.ContextCompat.registerReceiver(
            ctx,
            watcher,
            storageEvents,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { ctx.unregisterReceiver(watcher) }
    }
    // Retain the category viewer through inventory refreshes after the system
    // destination picker. Dropping it here would also drop a verified move prompt.
    var viewing by remember(manager, access, saved) { mutableStateOf<ViewerOrder?>(null) }
    val controls = rememberSaveable { mutableStateOf(true) }

    val fileViews = remember(index) { FileViews() }
    // Keep the last home rows while visiting a category or folder. No search,
    // selection or favorite changes should rebuild the recent-file inventory.
    var recentHome by remember(index, hidden) { mutableStateOf<List<Item>?>(null) }
    LaunchedEffect(index, hidden, filesHome, media, pages, changedEntries) {
        if (filesHome)
            recentHome =
                withContext(Dispatchers.Default) {
                    fileViews.recent(media, pages, hidden, changedEntries, preview = true).files
                }
    }
    var sourceFolder by rememberSaveable(hub) { mutableStateOf("") }
    var pendingListing by
        remember(hub, browsing, index, hidden) { mutableStateOf<FolderListing?>(null) }
    LaunchedEffect(hub, browsing, index, media, pages, hidden, changedEntries, sort) {
        if (browsing)
            pendingListing =
                withContext(Dispatchers.Default) {
                    if (hub == "Recent") fileViews.recent(media, pages, hidden, changedEntries)
                    else fileViews.category(media, pages, hidden, changedEntries, hub, sort)
                }
    }
    val listing = pendingListing ?: remember { FolderListing() }
    val chosenFolder = listing.selected(sourceFolder)
    LaunchedEffect(listing, hidden, browsing, pages.any { it.loading }) {
        if (
            browsing &&
                pendingListing != null &&
                chosenFolder != sourceFolder &&
                pages.none { it.loading }
        ) {
            sourceFolder = ""
            fileMenu = null
            stopSelection()
        }
    }
    var folderRows by remember(hub, crumbs, hidden, index, category) { mutableStateOf<List<Item>?>(null) }
    LaunchedEffect(
        hub,
        crumbs,
        hidden,
        index,
        tab,
        files,
        category,
        sort,
        if (category == "Favorites") memos else null,
        if (folderCategory) pages else null,
        if (folderCategory) media else null,
        changedEntries,
    ) {
        if (tab == 1 && !filesHome && !browsing)
            folderRows =
                withContext(Dispatchers.Default) {
                    if (!hidden && crumbs.any { it.startsWith(".") }) emptyList()
                    else {
                        val policy = if (folderCategory)
                            DiscoveryPolicy(media, pages + CatalogPage(files)) else null
                        val selected = files
                            .filter {
                                ensureActive()
                                (policy?.accepts(it, hidden) ?: fileVisible(it, hidden)) &&
                                    (category == "All" ||
                                        fileCategory(
                                            it,
                                            category,
                                            category == "Favorites" &&
                                                memos[it.uri]?.favorite == true,
                                        ))
                            }
                        if (datedFiles) recentFiles(selected) else selected.sortedWith(sort)
                    }
                }
    }
    val fileRows =
        when {
            tab != 1 -> emptyList()
            filesHome -> recentHome
            browsing -> pendingListing?.rows(chosenFolder)
            else -> folderRows
        }
    var matching by remember(index, hub, crumbs, chosenFolder, hidden, folderSearch, fileRows) {
        mutableStateOf<List<Item>>(emptyList())
    }
    val directory = if (recursive) vm.path.lastOrNull()?.uri else null
    LaunchedEffect(index, hub, crumbs, chosenFolder, hidden, fileRows, folderSearch,
        directory, if (recursive) pages else null, changedEntries) {
        if (tab == 1 && folderSearch.isNotEmpty() && fileRows != null) {
            delay(150)
            matching = withContext(Dispatchers.Default) {
                val inventory = if (recursive)
                    fileViews.inventory(media, pages, hidden, changedEntries)
                else emptyList()
                folderMatches(folderSearch, fileRows, inventory, directory, roots, sort)
            }
        }
    }
    // Blank Search retains the existing gallery view without starting a storage walk.
    // Query changes cancel matching, never restart an in-progress catalog scan.
    var hits by remember(searching, index, hidden, query, changedEntries) {
        mutableStateOf<List<Item>?>(null)
    }
    LaunchedEffect(searching, index, query, pages, media, hidden, changedEntries, memos, sort) {
        if (searching) {
            delay(150)
            hits = withContext(Dispatchers.Default) {
                searchFiles(fileViews.inventory(media, pages, hidden, changedEntries), query, memos, sort)
            }
        }
    }
    // Keep a completed blank Search snapshot across tab transitions. Do not let a
    // late Space worker publish into Search or sort the same rows on every return.
    var searchLanding by remember(media, sort, access, hidden) { mutableStateOf<List<Item>?>(null) }
    LaunchedEffect(tab, searching, media, sort, access, hidden) {
        if (tab == 4 && !searching && searchLanding == null) {
            val snapshot = media
            searchLanding = withContext(Dispatchers.Default) {
                snapshot.filter { fileVisible(it, hidden) }.sortedWith(sort)
            }
        }
    }
    val otherRows by key(tab, access) {
        produceState(emptyList<Item>(), media, files, copies, hidden, crumbs) {
            if (tab != 2 && tab != 3) return@produceState
            value = withContext(Dispatchers.Default) {
                if (tab == 2) media.filter { it.screenshot }
                else {
                    val accessible = if (!hidden && crumbs.any { it.startsWith(".") }) emptyList()
                        else files.filter { fileVisible(it, hidden) }
                    val all = if (accessible.isEmpty()) media else (media + accessible).distinctBy(Item::uri)
                    copies ?: all.filter {
                        !it.folder && (it.bytes >= LARGE_FILE ||
                            (it.screenshot && it.time < System.currentTimeMillis() - 7776000000L))
                    }.sortedByDescending { it.bytes }
                }
            }
        }
    }
    // Lazy content and action callbacks must observe the same, current snapshot,
    // including when Recent and a category contain the same file URIs.
    val rows by key(tab, hub) {
        rememberUpdatedState(
            if (tab == 0) gallery.items(filter)
            else if (searching) hits.orEmpty()
            else if (tab == 4) searchLanding.orEmpty()
            else if (tab != 1) otherRows
            else if (folderSearch.isEmpty()) fileRows.orEmpty() else matching
        )
    }
    val otherGroups by key(tab, hub, category, chosenFolder, folderSearch, filter, hidden) {
        produceState(
            emptyList<Pair<String, List<Item>>>(),
            if ((tab == 1 && !datedFiles) || tab == 4) null else rows,
            hub,
            grouping,
            tab,
        ) {
            if ((tab == 1 && !datedFiles) || tab == 4) return@produceState
            value =
                withContext(Dispatchers.Default) {
                    if (tab == 1) recentGroups(rows)
                    else if (tab != 0 && tab != 2) listOf("" to rows)
                    else {
                        val formatter =
                            java.time.format.DateTimeFormatter.ofPattern(
                                when (if (tab == 2) "All" else grouping) {
                                    "Years" -> "yyyy"
                                    "Months" -> "MMMM yyyy"
                                    else -> "EEE, MMM d · yyyy"
                                }
                            )
                        val groups = linkedMapOf<String, MutableList<Item>>()
                        var previous: java.time.LocalDate? = null
                        var bucket: MutableList<Item>? = null
                        val zone = java.time.ZoneId.systemDefault()
                        rows.forEach { item ->
                            ensureActive()
                            val day =
                                java.time.Instant.ofEpochMilli(item.time).atZone(zone).toLocalDate()
                            if (day != previous) {
                                bucket = groups.getOrPut(day.format(formatter)) { ArrayList() }
                                previous = day
                            }
                            requireNotNull(bucket).add(item)
                        }
                        groups.toList()
                    }
                }
        }
    }
    // Pass the actual list snapshot into the grid, including the flat Search view.
    val grouped by rememberUpdatedState(
        if ((tab == 1 && !datedFiles) || tab == 4) listOf("" to rows) else otherGroups
    )
    // Read only the count on each drag frame. Resolve rows on demand for batch actions.
    fun selection() = rows.filter { it.uri in chosen }
    val nonVisual =
        remember(rows, selecting) {
            if (selecting) rows.asSequence().filterNot { it.visual }.map { it.uri }.toHashSet()
            else emptySet()
        }
    val folderIds =
        remember(rows, selecting) {
            if (selecting) rows.asSequence().filter { it.folder }.map { it.uri }.toHashSet()
            else emptySet()
        }
    LaunchedEffect(rows) {
        if (chosen.isNotEmpty()) chosen.keys.retainAll(rows.mapTo(hashSetOf()) { it.uri })
    }
    fun up() = vm.runIO { vm.browse(vm.path.dropLast(1)) }
    BackHandler((tab != 0 || options) && !selecting) {
        if (options) options = false
        else if (browsing) hub = "" else if (tab == 1 && vm.path.isNotEmpty()) up() else selectedTab = 0
    }
    var shared by rememberSaveable {
        mutableStateOf(ctx.intent.action == Intent.ACTION_SEND)
    }
    LaunchedEffect(ctx.audioRequest) {
        if (ctx.audioRequest > 0 && !vault)
            AudioDeck.current?.item?.let { song ->
                viewing = ViewerOrder.start(song, listOf(song))
                controls.value = true
                origin = null
                playback.clear()
                opened = song.uri
            }
    }
    val categoryState = rememberLazyGridState()
    val directoryStates = remember { android.util.LruCache<String, LazyGridState>(12) }
    val movement = dockMovement(tab, reduced)
    // Switching between tabs with the same items must still install the destination
    // layout. Keep scroll states, launch effects and dock motion above this boundary.
    key(tab) {
        PrismTheme(colors, quality, reduced, cards) {
            if (shared)
                SharedImage(ctx.intent, vm) {
                    shared = false
                    ctx.intent = Intent()
                    selectedTab = 2
                }
            val open =
                remember(opened, media, files, hidden, rows, viewing) {
                    opened?.let { id ->
                        viewing?.first?.takeIf { it.uri == id }
                            ?: rows.firstOrNull { it.uri == id }
                            ?: media.firstOrNull { it.uri == id }
                            ?: files.firstOrNull { it.uri == id && fileVisible(it, hidden) }
                    }
                }
            LaunchedEffect(loading, open, opened) { if (!loading && open == null) opened = null }
            val active =
                when {
                    browsing -> categoryState
                    tab == 1 && crumbs.isNotEmpty() ->
                        remember(crumbs, files) {
                            val id =
                                vm.path.lastOrNull()?.uri?.toString() ?: crumbs.joinToString("/")
                            directoryStates.get(id)
                                ?: LazyGridState().also { directoryStates.put(id, it) }
                        }
                    else -> states[tab]
                }
            val returning = remember(active) { ReturnToTop(active, scope) }
            val returnModifier = remember(returning) { with(returning) { Modifier.returnMotion() } }
            val headerDistance = with(LocalDensity.current) { 60.dp.roundToPx() }
            DisposableEffect(returning, options, opened, bin, hub, grouping, crumbs) {
                onDispose { returning.cancel() }
            }
            val list = tab >= 3 || tab == 1 && (filesHome || get("Files") == 0)
            val geometry = remember { mutableMapOf<String, LayoutCoordinates>() }
            fun launch(i: Item) {
                if (i.folder) {
                    val fromSearch = tab == 4 || recursive
                    if (fromSearch) {
                        hub = ""
                        folderSearch = ""
                        category = "All"
                    }
                    selectedTab = 1
                    if (fromSearch && !i.direct && i.parent.isNotEmpty() && i.parent != vm.path.lastOrNull()?.uri?.toString())
                        vm.runIO { vm.openShortcut(treeShortcut(i, pages)) }
                    else vm.enter(i)
                } else {
                    viewing = ViewerOrder.start(i, rows)
                    controls.value = true
                    origin = geometry[i.uri]?.takeIf { it.isAttached }?.boundsInRoot()
                    playback.request(i, selecting)
                    opened = i.uri
                }
            }
            fun share() {
                val items = selection()
                if (items.any(Item::folder)) {
                    vm.runIO {
                        val intent = ctx.shareArchive(items, vm::reportProgress)
                        withContext(Dispatchers.Main) {
                            ctx.startActivity(Intent.createChooser(intent, "Share as ZIP"))
                        }
                    }
                    return
                }
                try {
                    val intent =
                        Intent(Intent.ACTION_SEND_MULTIPLE)
                            .setType("*/*")
                            .putParcelableArrayListExtra(
                                Intent.EXTRA_STREAM,
                                ArrayList(items.map { it.id }),
                            )
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    ctx.startActivity(Intent.createChooser(intent, "Share selected"))
                } catch (_: Exception) {
                    vm.message.value = "Cannot share this selection"
                }
            }
            fun haptic() {
                if (get("Haptics") == 0) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            fun toggle(i: Item) {
                if (get("Haptics") == 0)
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                selecting = true
                if (i.uri in chosen) chosen.remove(i.uri) else chosen[i.uri] = Unit
            }
            fun updateBatch(items: List<Item>, album: String? = null) {
                stopSelection()
                vm.runIO { vm.notes.updateSelection(items.map(Item::uri), album) }
            }
            val sizes = listOf(3, 4, 5, 2)
            val density = sizes[get("Columns")]
            val columns =
                when {
                    list -> 1
                    tab == 1 -> maxOf(2, width / 120)
                    else ->
                        (if (tab == 0 && grouping != "All") 2 else density) +
                            maxOf(0, (width - 420) / 120)
                }
            val orderIds by
                produceState<PhotoOrder?>(null, grouped, tab) {
                    value =
                        if (tab == 0)
                            withContext(Dispatchers.Default) {
                                PhotoOrder(grouped.flatMap { group -> group.second.map(Item::uri) })
                            }
                        else null
                }
            val canGlide = tab != 3
            val glide =
                if (canGlide)
                    Modifier.glideSelection(active, columns, chosen, { barHeight }, orderIds) {
                        if (!selecting) haptic()
                        selecting = true
                    }
                else Modifier
            val pinch =
                if (tab == 0 && grouping == "All")
                    Modifier.pointerInput(density) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var scale = 1f
                            do {
                                val e = awaitPointerEvent()
                                if (
                                    e.changes.none {
                                        it.isConsumed && it.position != it.previousPosition
                                    } && e.changes.count { it.pressed } >= 2
                                ) {
                                    scale *= e.calculateZoom()
                                    if (scale > 1.25f || scale < .8f) {
                                        set(
                                            "Columns",
                                            sizes.indexOf(
                                                (density + if (scale > 1) -1 else 1).coerceIn(2, 5)
                                            ),
                                        )
                                        break
                                    }
                                }
                            } while (e.changes.any { it.pressed })
                        }
                    }
                else Modifier
            Surface(Modifier.fillMaxSize(), color = colors.background) {
                Box {
                    Column(
                        Modifier.fillMaxSize()
                            .then(if (quality != 2) Modifier.recordScene(layer) else Modifier)
                            .background(
                                Brush.verticalGradient(
                                    listOf(colors.primary.copy(.08f), colors.background),
                                    endY = 820f,
                                )
                            )
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                            )
                    ) {
                        if (options)
                            SettingsPage(
                                settingsScroll,
                                ::get,
                                ::set,
                                {
                                    scope.launch { ctx.settings.edit { it.remove(historyKey) } }
                                    query = ""
                                },
                                {
                                    loader.memoryCache?.clear()
                                    vm.runIO {
                                        loader.diskCache?.clear()
                                        vm.message.value = "Thumbnail cache cleared"
                                    }
                                },
                            )
                        else {
                            key(tab, hub, active) {
                                LazyVerticalGrid(
                                    GridCells.Fixed(columns),
                                    modifier =
                                        Modifier.weight(1f)
                                            .then(returnModifier)
                                            .then(glide)
                                            .then(pinch),
                                    state = active,
                                    horizontalArrangement =
                                        Arrangement.spacedBy(if (tab == 1) 6.dp else 2.dp),
                                    verticalArrangement =
                                        Arrangement.spacedBy(if (list) 6.dp else 2.dp),
                                    contentPadding =
                                        PaddingValues(top = headerSpace(), bottom = barPadding),
                                ) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Column(Modifier.padding(horizontal = 16.dp)) {
                                            if (browsing)
                                                Row(
                                                    Modifier.padding(horizontal = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Tool(
                                                        "Back to locations",
                                                        androidx.compose.material.icons.Icons
                                                            .AutoMirrored
                                                            .Filled
                                                            .KeyboardArrowLeft,
                                                    ) {
                                                        hub = ""
                                                    }
                                                    Heading(hub, Modifier.weight(1f))
                                                    Tool(
                                                        "Refresh category",
                                                        Icons.Default.Refresh,
                                                        action = ::refreshCategory,
                                                    )
                                                }
                                            if (browsing)
                                                androidx.compose.runtime.key(hub) {
                                                    FolderTabs(listing.tabs, chosenFolder) { next ->
                                                        if (next != chosenFolder) {
                                                            fileMenu = null
                                                            stopSelection()
                                                            sourceFolder = next
                                                            scope.launch {
                                                                categoryState.scrollToItem(0)
                                                            }
                                                        }
                                                    }
                                                }
                                            if (
                                                browsing ||
                                                    (tab == 1 && crumbs.isNotEmpty()) ||
                                                    tab == 4
                                            )
                                                Box(
                                                    Modifier.padding(
                                                        horizontal = 16.dp,
                                                        vertical = 6.dp,
                                                    )
                                                ) {
                                                    SearchField(
                                                        if (tab == 1) folderSearch else query,
                                                        if (browsing) "Search " + hub.lowercase()
                                                        else if (tab == 1) "Search this folder"
                                                        else
                                                            "Search files, folders and notes",
                                                        {
                                                            if (tab == 1) folderSearch = it
                                                            else query = it
                                                        },
                                                    ) {
                                                        keyboard?.hide()
                                                        if (tab == 4 && query.isNotBlank())
                                                            scope.launch {
                                                                ctx.settings.edit {
                                                                    it[historyKey] =
                                                                        (listOf(
                                                                                query
                                                                                    .trim()
                                                                                    .take(150)
                                                                            ) + recent)
                                                                            .distinct()
                                                                            .take(8)
                                                                            .joinToString("\n")
                                                                }
                                                            }
                                                    }
                                                }
                                            if (tab == 1 && crumbs.isNotEmpty()) {
                                                Breadcrumbs(
                                                    crumbs,
                                                    { n ->
                                                        vm.runIO { vm.browse(vm.path.take(n)) }
                                                    },
                                                    { up() },
                                                )
                                            }
                                            if (tab == 4 && query.isBlank())
                                                Box(Modifier.padding(12.dp)) {
                                                    Choices(
                                                        (recent +
                                                                listOf(
                                                                    "Photos",
                                                                    "Videos",
                                                                    "Screenshots",
                                                                    "Favorites",
                                                                    "PDF",
                                                                ))
                                                            .distinct(),
                                                        "",
                                                    ) {
                                                        query = it
                                                    }
                                                }
                                            if (busy && tab != 1)
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    OperationProgress(vm, Modifier.weight(1f))
                                                    Tool("Cancel", Icons.Default.Close) {
                                                        vm.cancel()
                                                    }
                                                }
                                            if (tab == 0 && filter != "All") {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Heading(gallery.title(filter), Modifier.weight(1f), maxLines = 1)
                                                    Tool("Clear collection", Icons.Default.Close) {
                                                        chooseCollection("All")
                                                    }
                                                }
                                            }
                                            if (tab == 2) Heading("Screenshots · " + rows.size)
                                            if (
                                                (tab == 0 || tab == 2) &&
                                                    access != LibraryAccess.Full
                                            ) {
                                                ActionRow(
                                                    if (access == LibraryAccess.Limited)
                                                        "Limited library · Manage access"
                                                    else "Allow photo and video access",
                                                    Icons.Default.AddCircle,
                                                ) {
                                                    popup = "Library access"
                                                }
                                            }
                                            if (browsing) {
                                                val canRead =
                                                    manager ||
                                                        saved.isNotEmpty() ||
                                                        (hub == "Audio" || hub == "Recent") &&
                                                            audioGranted ||
                                                        (access != LibraryAccess.None &&
                                                            (hub == "Recent" ||
                                                                hub == "Images" ||
                                                                hub == "Videos" ||
                                                                hub == "Downloads" ||
                                                                Build.VERSION.SDK_INT <= 32))
                                                CategoryNotice(
                                                    rows.size,
                                                    pages,
                                                    canRead,
                                                    folderSearch.isNotBlank(),
                                                    ::refreshCategory,
                                                ) {
                                                    popup =
                                                        if (hub == "Images" || hub == "Videos")
                                                            "Library access"
                                                        else "Storage access"
                                                }
                                            } else if (filesHome) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Heading("Recent files", Modifier.weight(1f))
                                                    TextButton({
                                                        hub = "Recent"
                                                        scope.launch {
                                                            categoryState.scrollToItem(0)
                                                        }
                                                    }) {
                                                        Text("See all")
                                                    }
                                                }
                                                if (
                                                    recentHome != null &&
                                                        rows.isEmpty() &&
                                                        pages.none { it.loading }
                                                )
                                                    Text(
                                                        "No recent files available",
                                                        Modifier.padding(10.dp),
                                                    )
                                            } else if (tab == 1) {
                                                FilesHeader(
                                                    vm,
                                                    manager,
                                                    category,
                                                    { category = it },
                                                    { popup = "Storage access" },
                                                    { folder.launch(null) },
                                                    {
                                                        hub = it
                                                        scope.launch {
                                                            categoryState.scrollToItem(0)
                                                        }
                                                    },
                                                    { bin = true },
                                                    { fileMenu = it },
                                                    sort,
                                                )
                                            }
                                            if (tab == 3)
                                                Cleaner(
                                                    vm,
                                                    rows,
                                                    copies,
                                                    media,
                                                    remember(files, hidden) {
                                                        if (hidden) files
                                                        else
                                                            files.filterNot {
                                                                it.name.startsWith(".")
                                                            }
                                                    },
                                                )
                                            if ((searching && hits == null) || ((searching || recursive) && pages.any { it.loading }))
                                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                            if ((searching || recursive) && pages.any { it.failed })
                                                TextButton(onClick = ::refreshCategory) {
                                                    Text("Some locations unavailable · Retry")
                                                }
                                            if (loading && (tab == 0 || tab == 2))
                                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                            if (
                                                rows.isEmpty() &&
                                                    !(searching && (hits == null || pages.any { it.loading })) &&
                                                    !loading &&
                                                    !busy &&
                                                    (tab != 1 ||
                                                        (crumbs.isNotEmpty() && fileRows != null))
                                            )
                                                EmptyLibrary(tab)
                                        }
                                    }
                                    grouped.forEach { (label, group) ->
                                        if (label.isNotEmpty())
                                            item(span = { GridItemSpan(maxLineSpan) }) {
                                                GroupHeading(label, group, chosen) {
                                                    haptic()
                                                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                                                        toggleGroup(group, chosen)
                                                        selecting = chosen.isNotEmpty()
                                                    }
                                                }
                                            }
                                        items(
                                            group,
                                            key = { it.uri },
                                            contentType = {
                                                if (tab == 1) (if (list) "fileRow" else "fileGrid")
                                                else if (list) "row" else "tile"
                                            },
                                        ) { i ->
                                            val checked by
                                                remember(i.uri) {
                                                    derivedStateOf { i.uri in chosen }
                                                }
                                            if (i.image)
                                                DisposableEffect(i.uri) {
                                                    onDispose { geometry.remove(i.uri) }
                                                }
                                            Tile(
                                                i,
                                                loader,
                                                list,
                                                tab == 1,
                                                checked,
                                                if (canGlide && selecting) {
                                                    { toggle(i) }
                                                } else null,
                                                memos[i.uri]?.favorite == true,
                                                if (i.image)
                                                    Modifier.onPlaced { geometry[i.uri] = it }
                                                else Modifier,
                                                {
                                                    if (selecting && (i.folder || !canGlide))
                                                        toggle(i)
                                                    else launch(i)
                                                },
                                                {
                                                    if (canGlide) toggle(i)
                                                    else {
                                                        haptic()
                                                        context = i
                                                        popup = "Actions"
                                                    }
                                                },
                                                if (tab == 1 || tab >= 3)
                                                    { rect -> fileMenu = FileAnchor(i, rect) }
                                                else null,
                                                glide = canGlide,
                                            )
                                        }
                                    }
                                    if (filesHome)
                                        item(span = { GridItemSpan(maxLineSpan) }) {
                                            Column(Modifier.padding(horizontal = 16.dp)) {
                                                FilesHeader(
                                                    vm,
                                                    manager,
                                                    category,
                                                    { category = it },
                                                    { popup = "Storage access" },
                                                    { folder.launch(null) },
                                                    {
                                                        hub = it
                                                        scope.launch {
                                                            categoryState.scrollToItem(0)
                                                        }
                                                    },
                                                    { bin = true },
                                                    { fileMenu = it },
                                                    sort,
                                                )
                                            }
                                        }
                                }
                            }
                        }
                    }
                    if (open == null && !options && !bin && !vault && popup.isEmpty() &&
                        !filesHome && rows.size > 1
                    ) {
                        val labels = remember(grouped) { GroupIndex(grouped) }
                        val top = headerSpace()
                        Box(Modifier.matchParentSize().windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                        )) {
                            FastScroll(active, top, barPadding) { index ->
                                labels.item(index)?.let { i ->
                                    when {
                                        tab == 0 || tab == 2 -> monthLabel(i.time)
                                        datedFiles -> monthLabel(i.recentTime())
                                        tab == 3 -> sizeLabel(i.bytes)
                                        else -> scrollLabel(i, sort.field)
                                    }
                                }.orEmpty()
                            }
                        }
                    }
                    if (open == null && !bin)
                        CompositionLocalProvider(
                            LocalScene provides if (quality != 2) layer else null
                        ) {
                            CollapsingHeader(
                                if (options) "Settings" else tabs[tab],
                                {
                                    if (options) settingsScroll.value
                                    else returning.header(headerDistance)
                                },
                            ) {
                                if (!options && tab == 4)
                                    Tool("Refresh search", Icons.Default.Refresh, action = ::refreshCategory)
                                if (!options && tab == 1)
                                    Tool("File options", Icons.Default.MoreVert) {
                                        popup = "File options"
                                    }
                                Tool("Vault", Icons.Default.Lock) { vault = true }
                                Tool(
                                    if (options) "Close" else "Settings",
                                    if (options) Icons.Default.Close else Icons.Default.Settings,
                                ) {
                                    options = !options
                                    scope.launch { settingsScroll.scrollTo(0) }
                                }
                            }
                        }
                    if (open == null && !options && !bin)
                        CompositionLocalProvider(
                            LocalScene provides if (quality != 2) layer else null
                        ) {
                            Box(
                                Modifier.align(Alignment.BottomCenter)
                                    .onSizeChanged { barHeight = it.height }
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .widthIn(max = 520.dp)
                            ) {
                                if (!selecting) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (tab == 0 && !vault && !shared)
                                            Timeline(grouping, { popup = "Collections" }) {
                                                if (get("Haptics") == 0)
                                                    view.performHapticFeedback(
                                                        android.view.HapticFeedbackConstants
                                                            .CLOCK_TICK
                                                    )
                                                grouping = it
                                                scope.launch { active.scrollToItem(0) }
                                            }
                                        Dock(tab, movement) { n ->
                                            haptic()
                                            if (tab == n) returning.start(reduced)
                                            selectedTab = n
                                            options = false
                                        }
                                    }
                                } else {
                                    val selectionCount = chosen.size
                                    val hasFolder =
                                        if (chosen.size < folderIds.size)
                                            chosen.keys.any { it in folderIds }
                                        else folderIds.any { it in chosen }
                                    val every = selectionCount > 0 && selectionCount == rows.size
                                    SelectionBar(
                                        selectionCount,
                                        every,
                                        ::stopSelection,
                                        {
                                            haptic()
                                            chosen.clear()
                                            if (!every) chosen.putAll(rows.associate { it.uri to Unit })
                                        },
                                        ::share,
                                        { updateBatch(selection()) },
                                        { vm.actions.show(selection(), true) },
                                        { vm.trashRequest.value = selection() },
                                        hasFolder,
                                        nonVisual.isEmpty() || chosen.keys.none { it in nonVisual },
                                        { vm.actions.show(selection(), method = Method.Move) },
                                        { vm.actions.show(selection(), method = Method.Copy) },
                                        { rect ->
                                            val items = selection()
                                            items.firstOrNull()?.let {
                                                fileMenu = FileAnchor(it, rect, batch = items)
                                            }
                                        },
                                    )
                                }
                            }
                            if ((tab == 1 || selecting) && busy && operation == null)
                                Pane(
                                    Modifier.align(Alignment.BottomCenter)
                                        .padding(horizontal = 18.dp)
                                        .padding(bottom = barPadding)
                                ) {
                                    Row(
                                        Modifier.padding(start = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OperationProgress(vm, Modifier.weight(1f))
                                        Tool("Cancel operation", Icons.Default.Close) {
                                            vm.cancel()
                                        }
                                    }
                                }
                            if (tab == 1 || tab >= 3 || selecting)
                                fileMenu?.let { anchor ->
                                    val item = anchor.item
                                    key(item.uri) {
                                        FileMenuHost(
                                            anchor,
                                            vm,
                                            prefs,
                                            memos[item.uri] ?: Memo(item.uri),
                                            item.uri in chosen,
                                            { toggle(item) },
                                            { launch(item) },
                                            { fileMenu = null },
                                        )
                                    }
                                }
                            if (tab == 0 && !selecting)
                                CollectionsPopup(
                                    popup == "Collections",
                                    barPadding,
                                    gallery,
                                    filter,
                                    { popup = "" },
                                ) { label ->
                                    chooseCollection(label)
                                    popup = ""
                                    scope.launch { active.scrollToItem(0) }
                                }
                            if (popup.isNotEmpty() && popup != "Collections") {
                                fun clear() {
                                    popup = ""
                                }
                                Sheet(popup, ::clear) {
                                    when (popup) {
                                        "Library access" -> {
                                            Text(
                                                "Allow photos and videos to browse your full library and find screenshots. Limited access shows only media Android makes available."
                                            )
                                            ActionRow("Continue", Icons.Default.Check) {
                                                clear()
                                                permission.launch(libraryPermissions())
                                            }
                                            ActionRow("App permissions") {
                                                clear()
                                                ctx.startActivity(
                                                    Intent(
                                                        Settings
                                                            .ACTION_APPLICATION_DETAILS_SETTINGS,
                                                        "package:dev.prism".toUri(),
                                                    )
                                                )
                                            }
                                        }
                                        "Storage access" -> {
                                            Text(
                                                "All Files Access lets Prism browse and manage shared storage across folders and drives. Android/data, Android/obb and private app folders remain restricted. You can always choose individual folders instead."
                                            )
                                            if (Build.VERSION.SDK_INT >= 30)
                                                ActionRow("Open All Files Access") {
                                                    clear()
                                                    if (!ctx.requestAllFiles())
                                                        vm.message.value =
                                                            "Use the system Special app access settings"
                                                }
                                            ActionRow("Choose one folder") {
                                                clear()
                                                folder.launch(null)
                                            }
                                        }
                                        "Sort by" ->
                                            SortControls(sort) { choice ->
                                                scope.launch {
                                                    ctx.settings.edit { choice.write(it) }
                                                }
                                            }
                                        "File options" -> {
                                            ActionRow("Search all files", Icons.Default.Search) {
                                                clear()
                                                query = folderSearch
                                                selectedTab = 4
                                            }
                                            if (crumbs.isNotEmpty())
                                                ActionRow("New folder", Icons.Default.Add) {
                                                    clear()
                                                    mkdir = true
                                                }
                                            ActionRow(
                                                if (hidden) "Hide hidden files"
                                                else "Show hidden files"
                                            ) {
                                                set("Hidden", if (hidden) 0 else 1)
                                                clear()
                                            }
                                            ActionRow(if (list) "Grid view" else "List view") {
                                                set("Files", if (list) 1 else 0)
                                                clear()
                                            }
                                            ActionRow("Sort by", Icons.AutoMirrored.Filled.List) {
                                                popup = "Sort by"
                                            }
                                            if (Build.VERSION.SDK_INT >= 30)
                                                ActionRow("Storage access") {
                                                    popup = "Storage access"
                                                }
                                        }
                                        "Actions" ->
                                            context?.let { i ->
                                                Text(i.name, Modifier.padding(14.dp))
                                                ActionRow("Open") {
                                                    clear()
                                                    launch(i)
                                                }
                                                if (!i.folder)
                                                    ActionRow("Select", Icons.Default.CheckCircle) {
                                                        toggle(i)
                                                        clear()
                                                    }
                                                val m = memos[i.uri] ?: Memo(i.uri)
                                                if (i.direct && i.folder) {
                                                    val bookmarks =
                                                        stringSetPreferencesKey("folders")
                                                    val current = prefs[bookmarks] ?: emptySet()
                                                    ActionRow(
                                                        if (i.uri in current) "Remove bookmark"
                                                        else "Bookmark folder",
                                                        Icons.Default.Star,
                                                    ) {
                                                        scope.launch {
                                                            ctx.settings.edit {
                                                                it[bookmarks] =
                                                                    if (i.uri in current)
                                                                        current - i.uri
                                                                    else current + i.uri
                                                            }
                                                        }
                                                        clear()
                                                    }
                                                }
                                                ActionRow(
                                                    if (m.favorite) "Remove favorite"
                                                    else "Favorite",
                                                    Icons.Default.Favorite,
                                                ) {
                                                    vm.runIO {
                                                        vm.notes.save(
                                                            m.copy(favorite = !m.favorite)
                                                        )
                                                    }
                                                    clear()
                                                }
                                            }
                                    }
                                }
                            }
                        }
                }
            }
            if (mkdir)
                Prompt("New folder", "", { mkdir = false }) { name ->
                    vm.runIO {
                        val dir = vm.path.last()
                        if (dir.uri.scheme == "file") {
                            val parent =
                                ctx.resolveShared(
                                    java.io.File(requireNotNull(dir.uri.path)).readerUri()
                                )
                            check(java.io.File(parent, safeName(name)).mkdir()) {
                                "Cannot create folder. Check access and name."
                            }
                        } else
                            check(
                                dir.findFile(safeName(name)) == null &&
                                    dir.createDirectory(name) != null
                            ) {
                                "Cannot create folder. Check the name and access."
                            }
                        vm.refreshFiles()
                    }
                }
            val activeOrder =
                if (open == null) null
                else viewing ?: remember(open.uri) { ViewerOrder.start(open, rows) }
            if (activeOrder != null)
                key(activeOrder.first.uri, activeOrder.advanced) {
                    Viewer(activeOrder, controls, vm, loader, origin, playback, selecting) {
                        playback.clear()
                        viewing = null
                        opened = null
                    }
                }
            RecycleHost(
                vm,
                bin,
                { bin = false },
                if (open != null) 158.dp
                else
                    (barPadding -
                            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
                        .coerceAtLeast(12.dp),
            ) { removed ->
                if (opened != null && activeOrder != null) {
                    val next = activeOrder.afterRemoval(removed)
                    if (next !== activeOrder) {
                        origin = null
                        playback.clear()
                        if (next != null) playback.request(next.first, selecting)
                        viewing = next
                        opened = next?.first?.uri
                    }
                }
                stopSelection()
            }
            TransferHost(vm, loader, gallery.all) { moved ->
                stopSelection()
                if (moved) {
                    opened = null
                    viewing = null
                    playback.clear()
                }
            }
            if (vault) Vault(ctx, listOf(30, 15, 5)[get("Vault lock")]) { vault = false }
            if (msg.isNotEmpty())
                AlertDialog(
                    { vm.message.value = "" },
                    confirmButton = { TextButton({ vm.message.value = "" }) { Text("OK") } },
                    text = { Text(msg) },
                    shape = glassShape,
                    containerColor = palette.surface,
                )
        }
    }
}

@Composable
private fun PrismTheme(
    colors: ColorScheme, quality: Int, reduced: Boolean, cards: Set<String>,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalQuality provides quality, LocalReduce provides reduced, LocalCards provides cards,
    ) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}

@Composable
fun LifecycleResumeEffectCompat(vm: Library) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) vm.resume()
            }
        owner.lifecycle.addObserver(observer)
        val resolver = vm.getApplication<android.app.Application>().contentResolver
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val refresh = Runnable {
            if (
                vm.actions.progress.value == null &&
                    owner.lifecycle.currentState.isAtLeast(
                        androidx.lifecycle.Lifecycle.State.RESUMED
                    )
            )
                vm.sync()
        }
        val watcher =
            object : android.database.ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    if (vm.actions.progress.value != null) return
                    synchronized(this) {
                        handler.removeCallbacks(refresh)
                        handler.postDelayed(refresh, 800)
                    }
                }
            }
        try {
            resolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, watcher)
            resolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                watcher,
            )
            resolver.registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                true,
                watcher,
            )
        } catch (_: SecurityException) {
            /* Resume sync remains available. */
        }
        onDispose {
            resolver.unregisterContentObserver(watcher)
            handler.removeCallbacks(refresh)
            owner.lifecycle.removeObserver(observer)
        }
    }
}
