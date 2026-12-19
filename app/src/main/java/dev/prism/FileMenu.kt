package dev.prism

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import androidx.datastore.preferences.core.*
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.*

data class FileAnchor(
    val item: Item,
    val bounds: Rect,
    val shortcut: String? = null,
    val batch: List<Item> = emptyList(),
)

@Composable
fun OverflowButton(item: Item, onShow: (Rect) -> Unit) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(Modifier.onPlaced { coordinates = it }) {
        Tool("Options for " + item.name, Icons.Default.MoreVert) {
            coordinates?.takeIf { it.isAttached }?.let { onShow(it.boundsInRoot()) }
        }
    }
}

@Composable
private fun AnchoredMenu(
    anchor: Rect,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = close)
    val insets = WindowInsets.safeDrawing.union(WindowInsets.ime)
    val margin = 10.dp
    Box(
        Modifier.fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Black.copy(.18f))
            .clickable(interactionSource = null, indication = null, onClick = close)
            .windowInsetsPadding(insets)
            .padding(margin)
    ) {
        Pane(
            Modifier.layout { measurable, c ->
                    val p = measurable.measure(c.copy(minWidth = 0, minHeight = 0))
                    val x =
                        anchor.right.toInt() -
                            insets.getLeft(this, layoutDirection) -
                            margin.roundToPx() -
                            p.width
                    val top = anchor.top.toInt() - insets.getTop(this) - margin.roundToPx()
                    val below = top + anchor.height.toInt() + 4.dp.roundToPx()
                    val above = top - p.height - 4.dp.roundToPx()
                    val y =
                        when {
                            below + p.height <= c.maxHeight -> below
                            above >= 0 -> above
                            else -> top - p.height / 2
                        }
                    layout(c.maxWidth, c.maxHeight) {
                        p.place(
                            x.coerceIn(0, c.maxWidth - p.width),
                            y.coerceIn(0, c.maxHeight - p.height),
                        )
                    }
                }
                .width(285.dp)
                .heightIn(max = 516.dp),
            round = 24,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .background(palette.surface.copy(.60f))
                    .clickable(interactionSource = null, indication = null, enabled = false) {}
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
                content = content,
            )
        }
    }
}

enum class EntryAction(val label: String, val icon: ImageVector) {
    Select("Select", Icons.Default.CheckCircle),
    Open("Open", Icons.Default.PlayArrow),
    External("Open with", Icons.AutoMirrored.Filled.ExitToApp),
    Share("Share", Icons.Default.Share),
    Move("Move to", Icons.AutoMirrored.Filled.ArrowForward),
    Copy("Copy to", Icons.Default.AddCircle),
    Rename("Rename", Icons.Default.Edit),
    Zip("Compress", Icons.Default.Build),
    Extract("Extract", Icons.Default.KeyboardArrowDown),
    Star("Add to starred", Icons.Default.Star),
    Save("Add to saved folders", Icons.Default.Add),
    Trash("Move to Recycle Bin", Icons.Default.Delete),
    Vault("Move to Vault", Icons.Default.Lock),
    Delete("Delete permanently", Icons.Default.Delete),
    Info("Information", Icons.Default.Info),
}

fun availableActions(i: Item, rights: FileRights, shortcut: Boolean = false) = buildList {
    if (!shortcut) add(EntryAction.Select)
    add(EntryAction.Open)
    add(EntryAction.Info)
    if (!shortcut) {
        if (!i.folder) {
            add(EntryAction.External)
            add(EntryAction.Share)
            if (rights.delete) add(EntryAction.Move)
        } else if (rights.moveDirectory) add(EntryAction.Move)
        add(EntryAction.Copy)
        if (rights.rename) add(EntryAction.Rename)
        add(EntryAction.Zip)
        if (!i.folder && i.name.endsWith(".zip", true)) add(EntryAction.Extract)
        add(EntryAction.Star)
        if (i.folder) add(EntryAction.Save)
        if (i.folder && rights.delete && rights.moveDirectory) add(EntryAction.Trash)
        if (rights.delete && !i.folder) {
            add(EntryAction.Trash)
            if (i.bytes in 0L..limit.toLong()) add(EntryAction.Vault)
        }
        if (rights.delete && (!i.folder || rights.empty || rights.moveDirectory))
            add(EntryAction.Delete)
    }
}

@Composable
fun FileMenuHost(
    anchor: FileAnchor,
    vm: Library,
    prefs: Preferences,
    memo: Memo,
    selected: Boolean,
    toggle: () -> Unit,
    open: () -> Unit,
    close: () -> Unit,
) {
    val ctx = LocalActivity.current as MainActivity
    val cr = ctx.contentResolver
    val scope = rememberCoroutineScope()
    val i = anchor.item
    val shortcut = anchor.shortcut
    val batch = anchor.batch
    val many = batch.size > 1
    val canPurge by
        produceState(false, batch) {
            if (many)
                value =
                    withContext(Dispatchers.IO) {
                        batch.all {
                            ensureActive()
                            runCatching { ctx.fileRights(it).delete }.getOrDefault(false)
                        }
                    }
        }
    val rights by
        produceState(FileRights(), i) {
            if (shortcut == null)
                value =
                    withContext(Dispatchers.IO) {
                        runCatching { ctx.fileRights(i) }.getOrDefault(FileRights())
                    }
        }
    val bookmarkKey = stringSetPreferencesKey("folders")
    val bookmarks = prefs[bookmarkKey].orEmpty()
    val identifier =
        shortcut
            ?: if (i.direct) i.uri
            else (vm.path.map { it.uri.toString() } + i.uri).joinToString("\n")
    val saved = identifier in bookmarks
    fun bookmark() {
        scope.launch {
            ctx.settings.edit {
                val set = it[bookmarkKey].orEmpty()
                it[bookmarkKey] = if (saved) set - identifier else set + identifier
            }
            close()
        }
    }
    var action by remember { mutableStateOf<EntryAction?>(null) }
    var seal by remember { mutableStateOf<VerifiedSeal?>(null) }
    val busy by vm.busy.collectAsState()
    val requestDelete =
        rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
            close()
            if (result.resultCode == Activity.RESULT_OK)
                vm.runIO {
                    vm.refreshFiles()
                    vm.syncOnMain()
                }
            else vm.message.value = "Original kept"
        }
    val destination =
        rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
            if (uri == null) close()
            else {
                val op = action
                vm.runIO {
                    try {
                        val target =
                            requireNotNull(DocumentFile.fromTreeUri(ctx, uri)) {
                                "Folder unavailable"
                            }
                        check(target.canWrite()) { "Choose a writable destination" }
                        when {
                            many -> ctx.compressSelection(batch, target, vm::reportProgress)
                            i.folder -> ctx.exportFolder(i, target, true, vm::reportProgress)
                            op == EntryAction.Extract -> cr.unpack(i, target, vm::reportProgress)
                            else -> cr.transfer(i, target, true, vm::reportProgress)
                        }
                        vm.message.value = "Saved to " + target.name
                    } finally {
                        withContext(NonCancellable) {
                            withContext(Dispatchers.Main) { close() }
                            vm.refreshFiles()
                        }
                    }
                }
            }
        }
    fun choose(op: EntryAction) {
        when (op) {
            EntryAction.Select -> {
                close()
                toggle()
            }
            EntryAction.Open -> {
                close()
                if (shortcut != null) vm.runIO { vm.openShortcut(shortcut) } else open()
            }
            EntryAction.External,
            EntryAction.Share -> {
                close()
                runCatching {
                        ctx.startActivity(
                            android.content.Intent.createChooser(
                                externalFileIntent(i, op == EntryAction.Share),
                                op.label,
                            )
                        )
                    }
                    .onFailure {
                        vm.message.value = "Check sharing access or install a compatible app"
                    }
            }
            EntryAction.Star -> {
                close()
                vm.runIO { vm.notes.save(memo.copy(favorite = !memo.favorite)) }
            }
            EntryAction.Save -> bookmark()
            EntryAction.Delete ->
                if (many) {
                    close()
                    vm.permanentRequest.value = batch
                } else action = op
            EntryAction.Trash -> {
                close()
                vm.trashRequest.value = listOf(i)
            }
            EntryAction.Copy,
            EntryAction.Move -> {
                close()
                vm.actions.show(
                    listOf(i),
                    method = if (op == EntryAction.Move) Method.Move else Method.Copy,
                )
            }
            EntryAction.Zip,
            EntryAction.Extract -> {
                action = op
                runCatching { destination.launch(null) }
                    .onFailure {
                        close()
                        vm.message.value = "Folder picker unavailable"
                    }
            }
            else -> action = op
        }
    }
    if (seal != null || action == EntryAction.Delete) {
        val receipt = seal
        val moving = receipt != null
        AlertDialog(
            close,
            properties =
                DialogProperties(
                    securePolicy =
                        if (receipt != null) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
                ),
            title = { Text(if (moving) "Remove original?" else "Delete permanently?") },
            text = {
                Text(
                    (if (moving) "Vault copy verified · " + receipt.file.name.take(8) + ". "
                    else "") +
                        "Permanently delete " +
                        i.name +
                        (if (i.folder) " and all its contents? This cannot be undone."
                        else " from its original location? This cannot be undone.")
                )
            },
            dismissButton = { TextButton(close) { Text(if (moving) "Keep both" else "Cancel") } },
            confirmButton = {
                TextButton(
                    {
                        vm.runIO {
                            var requested = false
                            try {
                                check(ctx.fileRights(i).delete) { "Folder or file access changed" }
                                if (receipt != null) {
                                    check(
                                        digest(receipt.file.inputStream()) == receipt.encrypted &&
                                            digest(cr.read(i)) == receipt.source
                                    ) {
                                        "File changed. Both kept."
                                    }
                                }
                                currentCoroutineContext().ensureActive()
                                if (i.id.authority == "media" && Build.VERSION.SDK_INT >= 30) {
                                    val sender =
                                        MediaStore.createDeleteRequest(cr, listOf(i.id))
                                            .intentSender
                                    withContext(Dispatchers.Main) {
                                        requestDelete.launch(
                                            IntentSenderRequest.Builder(sender).build()
                                        )
                                        requested = true
                                    }
                                } else {
                                    val target = ctx.removalItem(i)
                                    check(ctx.fileRights(target).delete) {
                                        "Storage access changed"
                                    }
                                    val file =
                                        if (target.direct) ctx.resolveShared(target.id) else null
                                    if (i.folder) {
                                        check(file != null && file.isDirectory) {
                                            "Folder unavailable. Refresh Files or reconnect the drive."
                                        }
                                        val job = currentCoroutineContext()
                                        deleteTree(file, treeEntries(file) { job.ensureActive() }) {
                                            job.ensureActive()
                                        }
                                    } else ctx.removeItem(i)
                                    if (file != null) ctx.rescan(file)
                                    vm.refreshFiles()
                                    vm.syncOnMain()
                                }
                            } finally {
                                if (!requested)
                                    withContext(NonCancellable + Dispatchers.Main) { close() }
                            }
                        }
                    },
                    enabled = !busy,
                ) {
                    Text(if (moving) "Remove original" else "Delete permanently")
                }
            },
        )
    } else
        when (action) {
            null ->
                AnchoredMenu(anchor.bounds, close) {
                    Text(
                        if (many) "${batch.size} selected" else i.name,
                        Modifier.padding(14.dp),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    HorizontalDivider()
                    val choices =
                        when {
                            many ->
                                listOfNotNull(
                                    EntryAction.Zip,
                                    EntryAction.Info,
                                    EntryAction.Delete.takeIf { canPurge },
                                )
                            batch.isNotEmpty() ->
                                availableActions(i, rights).filter {
                                    it in
                                        listOf(
                                            EntryAction.Rename,
                                            EntryAction.Zip,
                                            EntryAction.Extract,
                                            EntryAction.Vault,
                                            EntryAction.Info,
                                            EntryAction.Delete,
                                        )
                                }
                            else -> availableActions(i, rights, shortcut != null)
                        }
                    for (op in choices) {
                        val label =
                            when {
                                op == EntryAction.Select && selected -> "Deselect"
                                op == EntryAction.Star && memo.favorite -> "Remove from starred"
                                op == EntryAction.Save && saved -> "Remove from saved folders"
                                op == EntryAction.Info && many -> "Selection information"
                                op == EntryAction.Info ->
                                    if (i.folder) "Folder information" else "File information"
                                else -> op.label
                            }
                        ActionRow(label, op.icon, op == EntryAction.Delete) { choose(op) }
                    }
                    if (shortcut != null && saved)
                        ActionRow("Remove from saved folders", Icons.Default.Star) { bookmark() }
                }
            EntryAction.Rename ->
                Prompt("Rename", i.name, close) { name ->
                    if (name != i.name)
                        vm.runIO {
                            check(ctx.fileRights(i).rename) { "Rename permission unavailable" }
                            ctx.renameItem(i, name)
                            vm.refreshFiles()
                            vm.syncOnMain()
                        }
                }
            EntryAction.Info ->
                if (many)
                    Sheet("Selection information", close) {
                        val folders = batch.count(Item::folder)
                        Text(
                            "${batch.size-folders} files · $folders folders",
                            Modifier.padding(12.dp),
                        )
                        Text(
                            "Selected files · " +
                                sizeLabel(totalBytes(batch.filterNot(Item::folder))),
                            Modifier.padding(12.dp),
                        )
                        for (entry in batch.take(30)) Text(entry.name, Modifier.padding(6.dp))
                        if (batch.size > 30) Text("And ${batch.size-30} more")
                    }
                else InformationSheet(vm, i, close)
            EntryAction.Vault ->
                Vault(
                    ctx,
                    listOf(30, 15, 5).getOrElse(prefs[intPreferencesKey("Vault lock")] ?: 0) { 30 },
                    i,
                    { seal = it },
                    close,
                )
            else -> Unit // Document picker or verified transfer in progress.
        }
}
