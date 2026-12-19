package dev.prism

import android.content.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import androidx.documentfile.provider.DocumentFile

@Composable
fun Prompt(title: String, initial: String, close: () -> Unit, save: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        close,
        title = { Text(title) },
        text = { OutlinedTextField(value, { value = it }) },
        confirmButton = {
            TextButton({
                close()
                save(value)
            }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
fun FilePreview(i: Item) {
    val cr = LocalContext.current.contentResolver
    Column(Modifier.fillMaxWidth().padding(18.dp)) {
        Text(i.name, style = MaterialTheme.typography.headlineSmall)
        if (i.type.startsWith("text/")) {
            val preview by
                produceState("Reading…", i.uri) {
                    value =
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                    cr.read(i).reader().use {
                                        val chars = CharArray(8192)
                                        String(chars, 0, it.read(chars).coerceAtLeast(0))
                                    }
                                }
                                .getOrDefault("Cannot read file")
                        }
                }
            SelectionContainer { Text(preview) }
        } else Text("Use More to open in another app.")
    }
}

@Composable
fun Detail(
    i: Item,
    vm: Library,
    m: Memo,
    panel: String,
    setPanel: (String) -> Unit,
    close: () -> Unit,
) {
    val ctx = LocalContext.current
    val cr = ctx.contentResolver
    val local = i.id.authority == "media"
    var action by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    fun select(unused: Nothing?) = close()
    fun save(note: Memo) = vm.runIO { vm.notes.save(note) }
    fun external(intent: Intent) {
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
            vm.message.value = "No compatible app available"
        }
    }
    val dest =
        rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
            if (uri != null)
                vm.runIO {
                    val target = requireNotNull(DocumentFile.fromTreeUri(ctx, uri))
                    val op = action
                    if (op == "Extract") cr.unpack(i, target, vm::reportProgress)
                    else cr.transfer(i, target, true, vm::reportProgress)
                    vm.message.value = "Saved to " + target.name
                    vm.refreshFiles()
                }
        }
    fun leave() = setPanel("")
    when (panel) {
        "Share" ->
            LaunchedEffect(i) {
                leave()
                external(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND)
                            .setType(i.type)
                            .putExtra(Intent.EXTRA_STREAM, i.id)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        "Share",
                    )
                )
            }
        "Trash" ->
            LaunchedEffect(i) {
                leave()
                vm.trashRequest.value = listOf(i)
            }
        "Edit" -> Editor(i, vm, ::leave)
        "More" ->
            Sheet("More", ::leave) {
                ActionRow("Open with", Icons.AutoMirrored.Filled.ExitToApp) {
                    leave()
                    external(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(i.id, i.type)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                }
                ActionRow("File information", Icons.Default.Info) { setPanel("Information") }
                if (i.visual)
                    ActionRow("Add to album", Icons.Default.Add) {
                        leave()
                        vm.actions.show(listOf(i), true)
                    }
                ActionRow("Edit note", Icons.Default.Edit) {
                    leave()
                    action = "Note"
                }
                if (i.image) {
                    ActionRow("Set wallpaper", Icons.Default.Home) {
                        leave()
                        try {
                            external(
                                android.app.WallpaperManager.getInstance(ctx)
                                    .getCropAndSetWallpaperIntent(i.id)
                            )
                        } catch (_: Exception) {
                            vm.message.value = "Wallpaper picker unavailable"
                        }
                    }
                }
                for (op in
                    listOf("Copy", "Move", "ZIP") +
                        (if (i.name.endsWith(".zip", true)) listOf("Extract") else emptyList())) {
                    ActionRow(if (op == "ZIP") "Compress" else op) {
                        leave()
                        if (op == "Copy" || op == "Move")
                            vm.actions.show(listOf(i), method = Method.valueOf(op))
                        else {
                            action = op
                            dest.launch(null)
                        }
                    }
                }
                if (!local)
                    ActionRow("Rename") {
                        leave()
                        action = "Rename"
                    }
            }
        "Information" ->
            Sheet("Information", ::leave) {
                SelectionContainer {
                    Column(
                        Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(i.name, style = MaterialTheme.typography.titleMedium)
                        Text(i.type + "  ·  " + sizeLabel(i.bytes) + "  ·  " + i.date)
                        if (i.image) {
                            val info by
                                produceState("", i.uri) {
                                    value =
                                        kotlinx.coroutines.withContext(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) {
                                            runCatching { cr.exif(i) }
                                                .getOrDefault("Camera data unavailable")
                                        }
                                }
                            Text(info)
                        }
                        val physical = sourceAlbum(i)
                        if (physical.isNotBlank()) Text("Album · " + physical)
                        if (m.album.isNotBlank()) Text("Prism album · " + m.album)
                        if (m.note.isNotBlank()) Text(m.note)
                    }
                }
                ActionRow("Edit note", Icons.Default.Edit) {
                    leave()
                    action = "Note"
                }
            }
    }
    if (action in listOf("Note", "Rename")) {
        val field = action
        Prompt(
            field,
            when (field) {
                "Note" -> m.note
                else -> i.name
            },
            { action = "" },
        ) { value ->
            when (field) {
                "Note" -> save(m.copy(note = value))
                else -> {
                    select(null)
                    vm.runIO {
                        ctx.renameItem(i, value)
                        vm.refreshFiles()
                    }
                }
            }
        }
    }
}

suspend fun Library.syncOnMain() =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { sync() }
