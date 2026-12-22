package dev.prism

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

internal enum class Change {
    Trash,
    Restore,
    Purge,
    Empty,
    Permanent,
}

internal data class Plan(
    val action: Change,
    val records: List<Recovery>,
    val undo: Boolean = false,
) {
    val system = records.filter { it.system }
    val local = records.filterNot { it.system }
}

internal fun Context.prepare(items: List<Item>, permanent: Boolean = false): Plan {
    val seen = hashSetOf<String>()
    val records = mutableListOf<Recovery>()
    for (selected in items.distinctBy { it.place() }) {
        val i = removalItem(selected)
        if (i.folder)
            check(i.direct && fileRights(i).delete) {
                "This folder needs writable direct storage access. Check File access or reconnect the drive. Original kept."
            }
        val uri =
            if (permanent) {
                check(fileRights(i).delete) { "File or folder access changed" }
                i.id.takeIf { it.authority == "media" }
            } else systemTarget(i)
        if (uri == null && !permanent) {
            check(
                i.direct ||
                    (!i.folder &&
                        i.parent.isNotBlank() &&
                        DocumentsContract.isTreeUri(i.id) &&
                        i.id.authority == i.parent.toUri().authority)
            ) {
                "This location has no recoverable bin. Nothing was deleted."
            }
        }
        val key = uri?.toString().orEmpty()
        if (key.isEmpty() || seen.add(key)) records.add(Recovery(key, i, 0))
    }
    return Plan(if (permanent) Change.Permanent else Change.Trash, records)
}

private fun Context.checkTrash(rec: Recovery, expected: Boolean) {
    if (Build.VERSION.SDK_INT < 30) error("System trash unavailable")
    val args =
        android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
    val ok =
        contentResolver.query(rec.key.toUri(), arrayOf("is_trashed"), args, null)?.use {
            it.moveToFirst() && (it.getInt(0) == 1) == expected
        }
    check(ok == true) {
        "Android did not confirm the change to ${rec.item.name}. Check the Recycle Bin."
    }
}

private suspend fun Library.finishLocal(app: Application, rec: Recovery, change: Change): Recovery {
    val job = currentCoroutineContext()
    val bin = recoveryStore
    val i = rec.item
    if (change == Change.Purge || change == Change.Empty) {
        bin.purge(rec)
        return rec
    }
    val f = if (i.direct) app.resolveShared(i.id) else null
    val result =
        when (change) {
            Change.Trash ->
                if (i.folder)
                    bin.storeFolder(i, requireNotNull(f), { job.ensureActive() }, ::reportProgress)
                else
                    bin.store(i, { app.contentResolver.read(i) }, ::reportProgress) {
                        if (!i.direct) {
                            val stillFile =
                                app.contentResolver
                                    .query(
                                        i.id,
                                        arrayOf("_display_name", "mime_type"),
                                        null,
                                        null,
                                        null,
                                    )
                                    ?.use {
                                        it.moveToFirst() &&
                                            it.getString(0) == i.name &&
                                            it.getString(1) !=
                                                DocumentsContract.Document.MIME_TYPE_DIR
                                    }
                            check(stillFile == true) { "Source changed. Verified backup kept." }
                        }
                        app.removeItem(i)
                    }
            Change.Restore -> {
                when {
                    i.folder ->
                        bin.restoreFolder(
                            rec,
                            requireNotNull(f),
                            { job.ensureActive() },
                            ::reportProgress,
                        )
                    f != null -> bin.restoreFile(rec, f, ::reportProgress)
                    else -> {
                        val restored =
                            bin.restoreDocument(rec, app.contentResolver, ::reportProgress)
                        return rec.copy(item = i.copy(uri = restored.toString()))
                    }
                }
                rec
            }
            Change.Permanent -> {
                check(app.fileRights(i).delete) { "File or folder access changed" }
                if (i.folder) {
                    check(f != null && f.isDirectory) {
                        "Folder unavailable. Refresh Files or reconnect the drive."
                    }
                    deleteTree(f, treeEntries(f) { job.ensureActive() }) { job.ensureActive() }
                } else app.removeItem(i)
                rec
            }
            else -> error("Unexpected bin action")
        }
    if (f != null) runCatching { app.rescan(f) }
    return result
}

internal fun Library.finishBin(plan: Plan, done: (List<Item>) -> Unit) {
    val app = getApplication<Application>()
    val change = plan.action
    runIO {
        val completed = mutableListOf<Recovery>()
        try {
            for (rec in plan.system) {
                val trash = change == Change.Trash
                if (trash || change == Change.Restore) app.checkTrash(rec, trash)
                val now = System.currentTimeMillis()
                val key = requireNotNull(rec.key.toUri().lastPathSegment)
                app.trashTimes.edit { if (trash) putLong(key, now) else remove(key) }
                completed.add(if (trash) rec.copy(deleted = now) else rec)
            }
            for (rec in plan.local) {
                currentCoroutineContext().ensureActive()
                completed.add(finishLocal(app, rec, change))
            }
        } finally {
            withContext(NonCancellable) {
                val removed = change == Change.Trash || change == Change.Permanent
                val affected = completed.map { it.item }
                if (affected.isNotEmpty() && (removed || change == Change.Restore)) {
                    val edits = linkedMapOf<String, Item?>()
                    for (item in affected) {
                        if (removed && !item.folder) edits[item.uri] = null
                        val key = item.place() + if (item.folder) "/" else ""
                        edits[key] = if (removed) null else item
                    }
                    actions.edits.emit(edits)
                    if (removed) {
                        val folders =
                            affected
                                .filter { it.folder && it.location.isNotEmpty() }
                                .mapTo(hashSetOf()) { it.location + "/" }
                        val ids = affected.mapTo(hashSetOf()) { it.uri }
                        fun keep(i: Item) =
                            i.uri !in ids &&
                                i.location !in edits &&
                                !folders.containsAncestor(i.location)
                        photos.value = photos.value.filter(::keep)
                        files.value = files.value.filter(::keep)
                    }
                    copies.value = null
                    withContext(Dispatchers.Main) {
                        if (removed) done(affected)
                        if (change == Change.Trash) lastTrash.value = completed.toList()
                    }
                    if (path.isNotEmpty())
                        runCatching { browse(path) }
                            .onFailure { message.value = "Reconnect this folder" }
                    if (change == Change.Restore) {
                        // A restored directory may have been absent when the current
                        // inventory was built. A single folder delta has no child rows.
                        if (affected.any { it.folder }) folderRevision.update { it + 1 }
                        withContext(Dispatchers.Main) { sync() }
                    }
                }
                runCatching { roots.value = app.volumes() }
                revision.update { it + 1 }
            }
        }
    }
}

@Composable
fun RecycleHost(
    vm: Library,
    visible: Boolean,
    back: () -> Unit,
    clearance: Dp = 88.dp,
    done: (List<Item>) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val request by vm.trashRequest.collectAsStateWithLifecycle()
    val permanent by vm.permanentRequest.collectAsStateWithLifecycle()
    val last by vm.lastTrash.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val onDone by rememberUpdatedState(done)
    var confirm by remember { mutableStateOf<Plan?>(null) }
    var sending by remember { mutableStateOf(false) }
    val result =
        rememberLauncherForActivityResult(StartIntentSenderForResult()) { res ->
            val plan = vm.awaitingBin
            vm.awaitingBin = null
            if (res.resultCode == Activity.RESULT_OK && plan != null) vm.finishBin(plan, onDone)
            else vm.message.value = "Android cancelled the request. No further changes were made."
        }
    fun submit(p: Plan) {
        if (vm.busy.value || sending || vm.awaitingBin != null) return
        vm.lastTrash.value = emptyList()
        if (p.system.isEmpty()) {
            vm.finishBin(p, onDone)
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            vm.message.value = "System trash unavailable"
            return
        }
        sending = true
        scope.launch {
            try {
                val sender =
                    withContext(Dispatchers.IO) {
                        val uris = p.system.map { it.key.toUri() }
                        val cr = ctx.contentResolver
                        if (p.undo) {
                            for (rec in p.system) ctx.checkTrash(rec, true)
                        } else if (p.action in listOf(Change.Purge, Change.Empty, Change.Restore)) {
                            check(stillTrashed(p.system, ctx.systemTrash())) {
                                "The Recycle Bin changed. Refresh and review it again."
                            }
                        }
                        when (p.action) {
                            Change.Permanent,
                            Change.Purge,
                            Change.Empty -> MediaStore.createDeleteRequest(cr, uris)
                            else ->
                                MediaStore.createTrashRequest(cr, uris, p.action == Change.Trash)
                        }
                    }
                vm.awaitingBin = p
                result.launch(IntentSenderRequest.Builder(sender).build())
            } catch (e: Exception) {
                ensureActive()
                vm.awaitingBin = null
                vm.message.value =
                    if (e is IllegalStateException) e.message.orEmpty()
                    else
                        "Android could not process this request. Check access or select fewer items."
            } finally {
                sending = false
            }
        }
    }
    LaunchedEffect(request, permanent) {
        val irreversible = permanent.isNotEmpty()
        val items = if (irreversible) permanent else request
        if (items.isEmpty()) return@LaunchedEffect
        try {
            if (!vm.busy.value && !sending && vm.awaitingBin == null && confirm == null) {
                val p = withContext(Dispatchers.IO) { ctx.prepare(items, irreversible) }
                if (irreversible) confirm = p else submit(p)
            }
        } catch (e: Exception) {
            ensureActive()
            vm.message.value = e.message ?: "Check access to these files"
        } finally {
            vm.trashRequest.compareAndSet(request, emptyList())
            vm.permanentRequest.compareAndSet(permanent, emptyList())
        }
    }
    if (visible) BinPage(vm, back) { action, records -> confirm = Plan(action, records) }
    confirm?.let { p ->
        val restore = p.action == Change.Restore
        val label = if (restore) "Restore" else "Delete permanently"
        val title = if (p.action == Change.Empty) "Empty Recycle Bin" else label
        val subject =
            if (p.records.size == 1) p.records.single().item.name else "${p.records.size} items"
        AlertDialog(
            { confirm = null },
            title = { Text(title) },
            text = {
                Text(
                    if (restore)
                        "Restore $subject to the original location? Android manages name conflicts for system media."
                    else
                        "Permanently delete $subject" +
                            (if (p.action == Change.Permanent) " from the original location"
                            else " from the Recycle Bin") +
                            "? This cannot be undone."
                )
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(
                    {
                        confirm = null
                        submit(p)
                    },
                    enabled = !busy,
                ) {
                    Text(label)
                }
            },
        )
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(last, visible, busy) {
        if (last.isNotEmpty() && !busy) {
            if (!visible) {
                val title =
                    if (last.size == 1) "Moved to Recycle Bin"
                    else "${last.size} moved to Recycle Bin"
                if (
                    snackbar.showSnackbar(title, "Undo", duration = SnackbarDuration.Short) ==
                        SnackbarResult.ActionPerformed
                )
                    submit(Plan(Change.Restore, last, undo = true))
            }
            vm.lastTrash.compareAndSet(last, emptyList())
        }
    }
    if (last.isNotEmpty() && !visible)
        Box(
            Modifier.fillMaxSize()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = clearance),
            contentAlignment = Alignment.BottomCenter,
        ) {
            SnackbarHost(snackbar) { data -> Snackbar(data, shape = glassShape) }
        }
}

@Composable
private fun BinPage(vm: Library, back: () -> Unit, confirm: (Change, List<Recovery>) -> Unit) {
    BackHandler(onBack = back)
    val ctx = LocalContext.current
    val revision by vm.revision.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var records by remember { mutableStateOf<List<Recovery>?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(revision) {
        val (list, partial) =
            withContext(Dispatchers.IO) {
                val app = runCatching { vm.recoveryStore.list() }
                val system = runCatching { ctx.systemTrash() }
                (app.getOrDefault(emptyList()) + system.getOrDefault(emptyList())).sortedWith(
                    recoveryOrder
                ) to (app.isFailure || system.isFailure)
            }
        unavailable = partial
        records = list
        chosen = chosen.intersect(list.map { it.key }.toSet())
    }
    val items = records.orEmpty()
    val selected =
        remember(items, chosen) {
            if (chosen.isEmpty()) emptyList() else items.filter { it.key in chosen }
        }
    val total =
        remember(items) {
            sizeLabel(items.fold(0L) { n, r -> n + r.item.bytes.coerceIn(0L, Long.MAX_VALUE - n) })
        }

    val loader = rememberBinLoader()
    val playRequest = remember { PlaybackRequest() }
    var preview by remember { mutableStateOf<Recovery?>(null) }
    val state = rememberLazyListState()
    val scene = rememberGraphicsLayer()
    val effects = LocalQuality.current != 2
    val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        Box {
            LazyColumn(
                Modifier.fillMaxSize()
                    .then(if (effects) Modifier.recordScene(scene) else Modifier)
                    .background(palette.background)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                    ),
                state = state,
                contentPadding =
                    PaddingValues(
                        start = 14.dp,
                        end = 14.dp,
                        top = headerSpace(),
                        bottom = bottom + if (selected.isEmpty()) 16.dp else 88.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Column {
                        if (records == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (unavailable)
                            Text("Some deleted items could not be read. Check storage permissions.")
                        if (busy)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OperationProgress(vm, Modifier.weight(1f))
                                Tool("Cancel", Icons.Default.Close) { vm.cancel() }
                            }
                        if (records != null && items.isEmpty()) {
                            Box(
                                Modifier.fillParentMaxHeight(.75f).fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Default.Delete,
                                        null,
                                        Modifier.size(46.dp),
                                        tint = palette.primary,
                                    )
                                    Heading(
                                        if (unavailable) "No items available"
                                        else "Recycle Bin is empty"
                                    )
                                    Text(
                                        "Only items accessible to Prism appear here.",
                                        color = palette.onSurfaceVariant,
                                        fontSize = 14.sp,
                                    )
                                }
                            }
                        } else if (items.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${items.size} · $total", Modifier.weight(1f))
                                TextButton({
                                    chosen = if (chosen.size == items.size) emptySet()
                                        else items.mapTo(hashSetOf()) { it.key }
                                }, enabled = !busy) {
                                    Text(if (chosen.size == items.size) "Deselect all" else "Select all")
                                }
                                TextButton(
                                    { confirm(Change.Empty, items) },
                                    enabled = !busy && !unavailable,
                                ) {
                                    Text("Empty bin", color = palette.error)
                                }
                            }
                        }
                    }
                }
                items(items, key = { it.key }) { rec ->
                    val i = rec.item
                    val on = rec.key in chosen
                    val date = remember(rec) { DateFormat.getDateInstance(DateFormat.MEDIUM) }
                    Pane(
                        Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) {
                            chosen = if (on) chosen - rec.key else chosen + rec.key
                        },
                        scene = null,
                        round = 20,
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BinThumbnail(rec, vm.recoveryStore, loader) {
                                playRequest.request(rec.item, chosen.isNotEmpty())
                                preview = rec
                            }

                            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                Text(i.name, fontWeight = FontWeight.SemiBold)
                                val location =
                                    if (i.direct) i.id.path
                                    else
                                        i.location.ifBlank {
                                            i.parent.toUri().lastPathSegment.orEmpty() +
                                                "/" +
                                                i.name
                                        }
                                Text(
                                    location.orEmpty().substringBeforeLast('/'),
                                    fontSize = 13.sp,
                                    color = palette.onSurfaceVariant,
                                )
                                Text(
                                    (if (i.folder)
                                        (if (rec.fileCount >= 0)
                                            "${rec.fileCount} files · ${sizeLabel(i.bytes)}"
                                        else "Folder")
                                    else sizeLabel(i.bytes)) +
                                        " · " +
                                        if (rec.deleted > 0) "Deleted " + date.format(rec.deleted)
                                        else "Deletion date unavailable",
                                    fontSize = 13.sp,
                                )
                                val remaining =
                                    ((rec.expires - System.currentTimeMillis()).coerceAtLeast(0) +
                                        86399999) / 86400000
                                Text(
                                    if (!rec.system) "Kept in Prism"
                                    else if (rec.expires > 0)
                                        "$remaining days left · " + date.format(rec.expires)
                                    else "Retention managed by Android",
                                    fontSize = 13.sp,
                                    color = palette.primary,
                                )
                            }
                            SelectionCircle(on)
                        }
                    }
                }
            }
            if (items.size > 1) Box(Modifier.matchParentSize().windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
            )) {
                FastScroll(state, headerSpace(), bottom + if (selected.isEmpty()) 16.dp else 88.dp) { n ->
                    monthLabel(items.getOrNull((n - 1).coerceAtLeast(0))?.deleted ?: 0)
                }
            }
            CompositionLocalProvider(LocalScene provides if (effects) scene else null) {
                CollapsingHeader(
                    "Recycle Bin",
                    {
                        val first = state.layoutInfo.visibleItemsInfo.firstOrNull()
                        if (first == null) 0
                        else if (first.index == 0) -first.offset else Int.MAX_VALUE
                    },
                    {
                        Tool(
                            "Close Recycle Bin",
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            action = back,
                        )
                    },
                ) {
                    Tool("Refresh bin", Icons.Default.Refresh) { vm.sync() }
                }
                if (selected.isNotEmpty())
                    Pane(
                        Modifier.align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(12.dp)
                            .widthIn(max = 460.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(4.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            TextButton({ confirm(Change.Restore, selected) }, enabled = !busy) {
                                Text("Restore (${selected.size})")
                            }
                            TextButton({ confirm(Change.Purge, selected) }, enabled = !busy) {
                                Text("Delete permanently", color = palette.error)
                            }
                        }
                    }
            }
        }
    }
    preview?.let { record ->
        if (record in items)
            BinPreview(record, vm.recoveryStore, loader, playRequest) {
                playRequest.clear()
                preview = null
            }
    }
}
