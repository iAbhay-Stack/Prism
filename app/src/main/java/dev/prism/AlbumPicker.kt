package dev.prism

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import androidx.datastore.preferences.core.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

@Composable
internal fun TransferHost(vm: Library, loader: ImageLoader, photos: List<Item>, finished: (Boolean) -> Unit) {
    val actions = vm.actions
    val request by actions.request.collectAsStateWithLifecycle()
    val meter by actions.progress.collectAsStateWithLifecycle()
    val conflict by actions.conflict.collectAsStateWithLifecycle()
    val done by actions.completed.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    LaunchedEffect(done) {
        done?.let {
            if (it.success || it.moved) finished(it.moved)
            if (it.success)
                android.widget.Toast.makeText(ctx, it.message, android.widget.Toast.LENGTH_SHORT)
                    .show()
            else vm.message.value = it.message
            actions.completed.value = null
        }
    }
    val current = meter
    if (current != null) {
        BackHandler { actions.cancel() }
        Surface(
            Modifier.fillMaxSize(),
            color = Color.Black.copy(.38f),
            contentColor = palette.onSurface,
        ) {
            Box(Modifier.safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.Center) {
                Pane(Modifier.widthIn(max = 480.dp).fillMaxWidth(), round = 28) {
                    Column(
                        Modifier.background(palette.surface.copy(.88f))
                            .verticalScroll(rememberScrollState())
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            current.stage,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        if (current.file.isNotBlank())
                            Text(
                                current.file,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold,
                            )
                        if (current.source.isNotEmpty())
                            Text(
                                "From " + displayLocation(current.source),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        if (current.destination.isNotEmpty())
                            Text(
                                "To " + displayLocation(current.destination),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        if (current.length > 0) {
                            LinearProgressIndicator(
                                progress = { fraction(current.current, current.length) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "This file · " +
                                    TransferProgress(current.current, current.length).label(),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        if (current.total > 0) {
                            val progress = fraction(current.bytes, current.total)
                            Text(
                                "Overall · ${(progress*100).toInt()}% · " +
                                    TransferProgress(current.bytes, current.total).label()
                            )
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (current.bytes > 0) Text(sizeLabel(current.bytes) + " transferred")
                        }
                        Text("${current.done} of ${current.count} files completed")
                        if (current.rate > 0) {
                            val left = current.total - current.bytes
                            Text(
                                sizeLabel(current.rate) +
                                    "/s" +
                                    if (left > 0)
                                        " · about " +
                                            clockText(
                                                (left.toDouble() * 1000 / current.rate).toLong()
                                            ) +
                                            " left"
                                    else ""
                            )
                        }
                        TextButton(actions::cancel, Modifier.align(Alignment.End)) {
                            Text("Cancel transfer")
                        }
                    }
                }
            }
        }
        conflict?.let { pending ->
            key(pending) {
                var all by remember { mutableStateOf(false) }
                AlertDialog(
                    actions::cancel,
                    title = { Text("Name already exists") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(pending.clash.name, fontWeight = FontWeight.Bold)
                            if (!pending.clash.replace)
                                Text("Source files and entire folders cannot be replaced.")
                            Row(
                                Modifier.fillMaxWidth().toggleable(all) { all = it },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(all, null, Modifier.padding(12.dp))
                                Text("Apply to all")
                            }
                            fun answer(mode: Collision) {
                                pending.answer.complete(Choice(mode, all))
                            }
                            ActionRow("Keep Both") { answer(Collision.Both) }
                            ActionRow("Skip") { answer(Collision.Skip) }
                            if (pending.clash.replace)
                                ActionRow("Replace", danger = true) { answer(Collision.Replace) }
                        }
                    },
                    confirmButton = { TextButton(actions::cancel) { Text("Cancel") } },
                    containerColor = palette.surface,
                    shape = glassShape,
                )
            }
        }
    } else request?.let { r -> key(r) { Picker(vm, loader, r, photos) } }
}

private fun displayLocation(location: String): String {
    if ('|' in location) return location.substringAfter('|').ifBlank { "Selected folder" }
    if (':' !in location) return location
    val volume =
        location.substringBefore(':').let {
            if (it == "external_primary") "Internal storage" else it
        }
    val path = location.substringAfter(':')
    return if (path.isEmpty()) volume else "$volume · $path"
}

private fun fraction(n: Long, total: Long) = (n.toDouble() / total).coerceIn(0.0, 1.0).toFloat()

@Composable
private fun Modes(virtual: Boolean, selected: Method, change: (Method) -> Unit) {
    val options = if (virtual) Method.entries else listOf(Method.Move, Method.Copy)
    val at by
        animateFloatAsState(
            options.indexOf(selected).toFloat(),
            if (LocalReduce.current) snap() else spring(.78f, 430f),
            label = "Album operation",
        )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp)) {
        val w = maxWidth / options.size
        Box(
            Modifier.matchParentSize()
                .offset { IntOffset((at * w.toPx()).toInt(), 0) }
                .wrapContentWidth(Alignment.Start)
                .width(w)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(palette.primary.copy(.15f))
        )
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for (mode in options) Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape).selectable(
                    selected == mode,
                    role = Role.Tab,
                ) {
                    change(mode)
                },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    mode.name,
                    fontWeight = FontWeight.SemiBold,
                    color = if (mode == selected) palette.primary else palette.onSurface,
                )
            }
        }
    }
}

private data class FolderPage(
    val folders: List<Item>,
    val writable: Boolean = false,
    val free: Long? = null,
    val error: String? = null,
)

private data class Target(val dir: Item, val newName: String?)

@Composable
private fun Picker(vm: Library, loader: ImageLoader, request: Picking, photos: List<Item>) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val actions = vm.actions
    val files by vm.files.collectAsStateWithLifecycle()
    val notes by vm.memos.collectAsStateWithLifecycle()
    val prefs by app.settings.data.collectAsStateWithLifecycle(emptyPreferences())
    val saved by vm.saved.collectAsStateWithLifecycle()
    val disks by vm.roots.collectAsStateWithLifecycle()
    val hidden = prefs[intPreferencesKey("Hidden")] == 1
    val albums = request.albums
    var mode by remember { mutableStateOf(request.method) }
    var browsing by remember { mutableStateOf(!albums) }
    val revision by vm.folderRevision.collectAsStateWithLifecycle()
    var trail by remember { mutableStateOf(emptyList<Item>()) }
    // Never display stale hidden crumbs or enable a send into a now-hidden parent.
    val path = remember(trail, hidden) { trail.takeWhile { destinationVisible(it, hidden) } }
    if (path.size != trail.size) SideEffect { trail = path }
    var naming by remember(hidden) { mutableStateOf(false) }
    var newAlbum by remember { mutableStateOf<String?>(null) }
    var expected by remember { mutableStateOf<String?>(null) }
    var target by remember(hidden) { mutableStateOf<Target?>(null) }
    var waiting by remember { mutableStateOf(false) }
    val current = path.lastOrNull()
    val store = remember(disks) { TransferStorage(app, disks) }
    val selected = request.items
    val virtual = mode == Method.Add
    val physical = mode != Method.Add
    val content by
        produceState<List<AlbumDestination>?>(null, physical, photos, files, notes, prefs, browsing) {
            value = null
            if (!browsing)
                value =
                    withContext(Dispatchers.Default) {
                        albums(
                            (photos + files + selected).filter { !physical || fileVisible(it, hidden) },
                            notes,
                            prefs[albumNames].orEmpty(),
                            physical,
                        ).let(::albumDestinations)
                    }
        }
    var page by remember(hidden, path, disks, saved, revision, browsing, prefs) {
        mutableStateOf<FolderPage?>(null)
    }
    LaunchedEffect(hidden, path, disks, saved, revision, browsing, prefs) {
        if (browsing) {
            page =
                    withContext(Dispatchers.IO) {
                        runCatching {
                                if (current == null) {
                                    val entries = buildList {
                                        disks.forEach { disk ->
                                            runCatching {
                                                    store.local(disk.root).copy(name = disk.title)
                                                }
                                                .getOrNull()
                                                ?.let { add(it) }
                                        }
                                        for ((_, uri) in saved) runCatching { store.pickerRoot(uri) }
                                            .getOrNull()
                                            ?.let { add(it) }
                                        for (entry in
                                            prefs[stringSetPreferencesKey("folders")].orEmpty()) {
                                            val id = entry.substringAfterLast('\n').toUri()
                                            runCatching {
                                                    if (id.authority == "dev.prism.shared")
                                                        store.local(
                                                            java.io.File(requireNotNull(id.path))
                                                        )
                                                    else
                                                        store.pickerBookmark(entry, hidden)
                                                }
                                                .getOrNull()
                                                ?.let { add(it) }
                                        }
                                    }
                                    FolderPage(
                                        entries.filter { destinationVisible(it, hidden) }
                                            .distinctBy { it.place() }
                                    )
                                } else
                                    FolderPage(
                                        store.pickerFolders(current, hidden, path)
                                            .sortedBy { it.name.lowercase() },
                                        store.allowed(current),
                                        store.space(current),
                                    )
                            }
                            .getOrElse { FolderPage(emptyList(), error = transferError(it)) }
                    }
        }
    }
    fun cancel() {
        actions.request.value = null
    }
    fun back() {
        if (path.isNotEmpty()) trail = path.dropLast(1)
        else if (albums && browsing) {
            browsing = false
            newAlbum = null
        } else cancel()
    }
    BackHandler { back() }
    val grant =
        rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
            val dest = target
            target = null
            if (dest != null && result.resultCode == Activity.RESULT_OK)
                actions.send(selected, dest.dir, true, dest.newName)
            else vm.message.value = "Move cancelled. Originals kept."
        }
    fun send(dest: Item, name: String? = null) {
        if (waiting || target != null || !destinationVisible(dest, hidden)) return
        val move = mode == Method.Move
        val media =
            if (move && !allFiles()) selected.filter { it.id.authority == "media" } else emptyList()
        if (media.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
            target = Target(dest, name)
            runCatching {
                    val intent =
                        MediaStore.createWriteRequest(app.contentResolver, media.map { it.id })
                    grant.launch(IntentSenderRequest.Builder(intent.intentSender).build())
                }
                .onFailure {
                    target = null
                    vm.message.value =
                        "Android could not grant access. Try a smaller selection or open the source folder."
                }
        } else actions.send(selected, dest, move, name)
    }
    val folder =
        rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
            val wanted = expected
            expected = null
            if (uri != null)
                scope.launch {
                    runCatching {
                            val root =
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        app.contentResolver.takePersistableUriPermission(
                                            uri,
                                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                        )
                                    }
                                    store.pickerRoot(uri).also { check(destinationVisible(it, hidden)) }
                                }
                            if (wanted != null) {
                                check(root.place() == wanted) {
                                    "Choose the exact album folder, or use Browse folders."
                                }
                                send(root)
                            } else trail = listOf(root)
                        }
                        .onFailure { vm.message.value = transferError(it) }
                }
        }
    fun grantTree(key: String? = null) {
        expected = key
        runCatching { folder.launch(null) }
            .onFailure {
                expected = null
                vm.message.value = "System storage picker unavailable"
            }
    }
    var confirming by remember(content, mode, disks, hidden) { mutableStateOf<AlbumDestination?>(null) }
    fun pick(a: Album) {
        if (waiting) return
        if (a.folder == null) actions.add(selected, a.name)
        else
            scope.launch {
                waiting = true
                val to =
                    withContext(Dispatchers.IO) {
                        runCatching {
                                store.directory(a.folder, saved.map { it.second })?.takeIf {
                                    it.place() == a.folder && store.allowed(it)
                                }
                            }
                            .getOrNull()
                    }
                waiting = false
                if (to != null) send(to) else grantTree(a.folder)
            }
    }
    val scene = rememberGraphicsLayer()
    val backdrop = if (LocalQuality.current == 2) null else scene
    val heading =
        if (browsing) if (newAlbum != null) "Create $newAlbum" else "Choose folder"
        else "Add to Album"
    val density = LocalDensity.current
    var bar by remember { mutableIntStateOf(0) }
    val top = with(density) { bar.toDp() } + 12.dp
    val bottom =
        WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() +
            if (browsing) 92.dp else 24.dp
    val draw = if (backdrop != null) Modifier.recordScene(scene) else Modifier
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        Box(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        ) {
            val padding = PaddingValues(start = 16.dp, end = 16.dp, top = top, bottom = bottom)
            if (browsing) {
                val currentPage = page
                key(current?.uri.orEmpty()) {
                    val scroll = rememberLazyListState()
                    LazyColumn(
                        Modifier.fillMaxSize().then(draw),
                        state = scroll,
                        contentPadding = padding,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (current == null)
                            item {
                                ActionRow("Choose storage with Android", Icons.Default.AddCircle) {
                                    grantTree()
                                }
                                Text(
                                    "Grant access to an internal, SD card or USB folder.",
                                    Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        if (currentPage == null)
                            item { CircularProgressIndicator(Modifier.padding(24.dp)) }
                        else {
                            if (currentPage.error != null)
                                item { Text(currentPage.error, color = palette.error) }
                            else if (current != null)
                                item {
                                    Text(
                                        if (!currentPage.writable)
                                            "Read-only · choose a writable location"
                                        else
                                            currentPage.free?.let { sizeLabel(it) + " available" }
                                                ?: "Available space unknown",
                                        Modifier.padding(10.dp),
                                        color = palette.onSurfaceVariant,
                                    )
                                }
                            if (
                                currentPage.folders.isEmpty() &&
                                    current != null &&
                                    currentPage.error == null
                            )
                                item { Text("No subfolders", Modifier.padding(12.dp)) }
                            items(currentPage.folders, key = { it.uri }) { dir ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(palette.surface)
                                        .clickable { if (!waiting) trail = path + dir }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    FolderMark(Modifier.size(42.dp))
                                    AlbumName(dir.name, dir.location, Modifier.weight(1f), FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    if (currentPage != null && currentPage.folders.size > 1)
                        FastScroll(scroll, top, bottom) { n ->
                            initial(currentPage.folders.getOrNull((n - 1).coerceAtLeast(0))?.name.orEmpty())
                        }
                }
                Pane(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp),
                    scene = backdrop,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(::cancel) { Text("Cancel") }
                        Button(
                            { if (current != null) send(current, newAlbum) },
                            enabled = current != null && currentPage?.writable == true && !waiting,
                        ) {
                            Text(if (newAlbum == null) "$mode Here" else "Create & $mode")
                        }
                    }
                }
            } else {
                val entries = content
                key(physical) {
                    val scroll = rememberLazyGridState()
                    LazyVerticalGrid(
                        GridCells.Fixed(2),
                        Modifier.fillMaxSize().then(draw),
                        state = scroll,
                        contentPadding = padding,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        item(span = { GridItemSpan(2) }) {
                            Column {
                                Text(
                                    if (virtual)
                                        "Virtual albums · Changes the album label only. Files stay in place."
                                    else if (mode == Method.Move)
                                        "Move files here. Prism verifies copies before removing originals."
                                    else "Storage folders · Copy files and keep originals.",
                                    Modifier.padding(horizontal = 6.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.onSurfaceVariant,
                                )
                                if (physical)
                                    ActionRow("Browse folders", Icons.AutoMirrored.Filled.List) {
                                        browsing = true
                                    }
                            }
                        }
                        if (entries == null)
                            item { CircularProgressIndicator(Modifier.padding(24.dp)) }
                        else if (entries.isEmpty())
                            item(span = { GridItemSpan(2) }) {
                                Column(
                                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    FolderMark(Modifier.size(84.dp))
                                    Text(
                                        if (virtual) "No albums yet" else "No indexed folders",
                                        style = MaterialTheme.typography.titleLarge,
                                    )
                                    Button({ naming = true }) { Text("New Album") }
                                }
                            }
                        else
                            items(entries, key = { it.id }) { destination ->
                                AlbumCard(destination, loader) {
                                    if (!waiting) {
                                        val only = destination.resolve(null)
                                        if (only != null && only.destinationHint == null) pick(only)
                                        else confirming = destination
                                    }
                                }
                            }
                    }
                    if (entries != null && entries.size > 1) FastScroll(scroll, top, bottom) { n ->
                        initial(entries.getOrNull((n - 1).coerceAtLeast(0))?.name.orEmpty())
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth()
                    .onSizeChanged { bar = it.height }
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Pane(Modifier.fillMaxWidth(), scene = backdrop, round = 26) {
                    Row(
                        Modifier.fillMaxWidth().padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Tool(
                            if (browsing) "Back" else "Close album picker",
                            if (browsing) Icons.AutoMirrored.Filled.KeyboardArrowLeft
                            else Icons.Default.Close,
                            action = ::back,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                heading,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${selected.size} selected",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.onSurfaceVariant,
                            )
                        }
                        if (
                            !waiting &&
                                ((!browsing && content != null) ||
                                    (current != null && page?.writable == true))
                        )
                            Tool(
                                if (browsing) "New folder" else "New album",
                                Icons.Default.Add,
                                palette.primary,
                            ) {
                                naming = true
                            }
                        if (waiting) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp))
                    }
                }
                if (!browsing || !albums)
                    Pane(Modifier.fillMaxWidth(), scene = backdrop) {
                        Modes(!browsing, mode) { if (!waiting) mode = it }
                    }
                if (browsing && path.isNotEmpty())
                    Pane(Modifier.fillMaxWidth(), scene = backdrop) {
                        Breadcrumbs(path.map { it.name }, { trail = path.take(it) }, ::back)
                    }
            }
        }
    }
    confirming?.let { destination ->
        ConfirmDestination(destination, mode, { confirming = null }) { choice ->
            confirming = null
            pick(choice)
        }
    }
    if (naming) {
        val names =
            if (browsing) page?.folders.orEmpty().map { it.name }
            else if (virtual) content.orEmpty().map { it.name } else emptyList()
        NameDialog(
            backdrop,
            if (browsing) "New folder" else "New album",
            names,
            virtual,
            { naming = false },
        ) { name ->
            naming = false
            if (!virtual && !visibleLocation(name, hidden)) {
                vm.message.value = "Choose a visible folder name."
                return@NameDialog
            }
            when {
                browsing && current != null ->
                    scope.launch {
                        waiting = true
                        runCatching {
                                withContext(Dispatchers.IO) { store.newFolder(current, name) }
                            }
                            .onSuccess {
                                vm.folderRevision.update { n -> n + 1 }
                                trail = path + it
                            }
                            .onFailure { vm.message.value = transferError(it) }
                        waiting = false
                    }
                virtual -> actions.add(selected, name, true)
                else -> {
                    newAlbum = name
                    browsing = true
                }
            }
        }
    }
}

@Composable
private fun ConfirmDestination(
    destination: AlbumDestination,
    mode: Method,
    close: () -> Unit,
    pick: (Album) -> Unit,
) {
    var selected by remember(destination) { mutableStateOf<String?>(null) }
    val choice = destination.resolve(selected)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (destination.members.size > 1) "Choose Camera folder" else "Confirm folder") },
        text = {
            if (destination.members.size > 1) {
                LazyColumn(Modifier.heightIn(max = 320.dp).selectableGroup()) {
                    items(destination.members, key = { requireNotNull(it.folder) }) { folder ->
                        val checked = selected == folder.folder
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                .selectable(checked, role = Role.RadioButton) { selected = folder.folder }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(checked, onClick = null)
                            Column(Modifier.weight(1f)) {
                                Text("${folder.destinationHint} › ${folder.name}", fontWeight = FontWeight.Medium)
                                Text(folder.label, style = MaterialTheme.typography.bodySmall)
                            }
                            folder.folder?.let { CardBadge(it) }
                        }
                    }
                }
            } else if (choice != null) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(requireNotNull(choice.destinationHint))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(choice.name, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Bold)
                        choice.folder?.let { CardBadge(it) }
                    }
                    Text(choice.label, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = choice != null, onClick = { choice?.let(pick) }) {
                Text(if (mode == Method.Move) "Move here" else "Copy here")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        containerColor = palette.surface,
        shape = glassShape,
    )
}

@Composable
private fun AlbumCard(album: AlbumDestination, loader: ImageLoader, pick: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = pick)) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(1.26f)
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.linearGradient(listOf(palette.primary.copy(.12f), palette.surface))
                ),
            contentAlignment = Alignment.Center,
        ) {
            FolderMark(Modifier.fillMaxWidth(.38f).aspectRatio(1f))
            album.cover?.let { cover ->
                val image =
                    remember(cover.uri, cover.modified) {
                        ImageRequest.Builder(ctx)
                            .data(cover.id)
                            .size(480, 380)
                            .memoryCacheKey("album:${cover.uri}:${cover.modified}")
                            .build()
                    }
                AsyncImage(
                    image,
                    null,
                    loader,
                    Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Column(Modifier.padding(horizontal = 7.dp, vertical = 7.dp)) {
            AlbumName(album.name, album.badgeLocation, Modifier.fillMaxWidth(), FontWeight.Bold)
            album.displayHint(LocalCards.current)?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = palette.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                album.label,
                style = MaterialTheme.typography.bodySmall,
                color = palette.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NameDialog(
    scene: androidx.compose.ui.graphics.layer.GraphicsLayer?,
    title: String,
    names: List<String>,
    virtual: Boolean,
    close: () -> Unit,
    submit: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val issue = nameProblem(value, names, virtual)
    fun save() {
        if (issue == null) submit(value.trim())
    }
    BackHandler(onBack = close)
    Surface(
        Modifier.fillMaxSize().semantics { paneTitle = title },
        color = Color.Black.copy(.4f),
        contentColor = palette.onSurface,
    ) {
        Box(
            Modifier.safeDrawingPadding().imePadding().padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Pane(Modifier.widthIn(max = 420.dp).fillMaxWidth(), scene = scene, round = 28) {
                Column(
                    Modifier.background(palette.surface.copy(.9f))
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    OutlinedTextField(
                        value,
                        { value = it },
                        Modifier.fillMaxWidth().focusRequester(focus),
                        singleLine = true,
                        label = { Text("Name") },
                        isError = value.isNotEmpty() && issue != null,
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                    )
                    if (value.isNotEmpty() && issue != null)
                        Text(
                            issue,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.error,
                        )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(close) { Text("Cancel") }
                        Button(::save, enabled = issue == null) {
                            Text(
                                if (!virtual && title == "New album") "Choose location"
                                else "Create"
                            )
                        }
                    }
                    LaunchedEffect(Unit) {
                        focus.requestFocus()
                        keyboard?.show()
                    }
                }
            }
        }
    }
}
