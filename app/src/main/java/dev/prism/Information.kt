package dev.prism

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever as Tags
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

internal data class FolderTotals(
    val bytes: Long,
    val files: Long,
    val folders: Long,
    val partial: Boolean,
)

internal class FolderCache {
    private data class Entry(
        val revision: Int,
        val modified: Long,
        val time: Long,
        val totals: FolderTotals,
    )

    private val cache = LruCache<String, Entry>(32)

    fun clear() = cache.evictAll()

    suspend fun get(item: Item, revision: Int, scan: suspend () -> FolderTotals): FolderTotals {
        val previous = cache.get(item.uri)
        if (
            previous != null &&
                previous.revision == revision &&
                previous.modified == item.modified &&
                System.nanoTime() - previous.time < 15_000_000_000L
        )
            return previous.totals
        val result = scan()
        currentCoroutineContext().ensureActive()
        if (!result.partial)
            cache.put(item.uri, Entry(revision, item.modified, System.nanoTime(), result))
        return result
    }
}

// Iterative traversal. Directories are visited once. No file payload or thumbnail is read.
internal suspend fun folderTotals(store: TransferStorage, root: Item): FolderTotals {
    val job = currentCoroutineContext()
    var files = 0L
    var folders = 0L
    var bytes = 0L
    var partial = false
    fun file(size: Long) {
        files++
        if (size < 0 || size > Long.MAX_VALUE - bytes) partial = true else bytes += size
    }
    fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            partial = true
        }
    }
    if (root.direct) {
        val first = store.file(root)
        val volume = store.disks.first { allowedPath(it.root, first) }
        val pending = ArrayDeque<File>()
        pending.add(first)
        while (pending.isNotEmpty()) {
            job.ensureActive()
            val dir = pending.removeLast()
            attempt {
                check(allowedPath(volume.root, dir))
                Files.newDirectoryStream(dir.toPath()).use { entries ->
                    for (path in entries) {
                        job.ensureActive()
                        if (reserved(path.fileName.toString())) continue
                        attempt {
                            val attr =
                                Files.readAttributes(
                                    path,
                                    BasicFileAttributes::class.java,
                                    NOFOLLOW_LINKS,
                                )
                            when {
                                attr.isDirectory -> {
                                    folders++
                                    pending.add(path.toFile())
                                }
                                attr.isRegularFile -> {
                                    file(attr.size())
                                    if (!Files.isReadable(path)) partial = true
                                }
                                else -> partial = true
                            }
                        }
                    }
                }
            }
        }
    } else {
        val pending = ArrayDeque<Item>()
        val seen = hashSetOf(root.id.documentKey())
        pending.add(if (root.id.pathSegments.size == 2) treeFolder(root.id) else root)
        while (pending.isNotEmpty()) {
            job.ensureActive()
            val parent = pending.removeLast()
            val children =
                try {
                    store.children(parent)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    partial = true
                    continue
                }
            for (child in children) {
                job.ensureActive()
                if (reserved(child.name)) continue
                if (
                    !seen.add(child.place()) ||
                        (child.id.authority == EXTERNAL && !visibleLocation(child.place(), true))
                ) {
                    partial = true
                    continue
                }
                if (child.folder) {
                    folders++
                    pending.add(child)
                } else file(child.bytes)
            }
        }
    }
    return FolderTotals(bytes, files, folders, partial)
}

private fun dateText(time: Long) = DateFormat.getDateTimeInstance().format(Date(time))

internal fun metadata(ctx: Context, i: Item): List<Pair<String, String>> = buildList {
    val cr = ctx.contentResolver
    fun row(label: String, text: String?) {
        if (!text.isNullOrBlank() && text != "<unknown>") add(label to text.take(512))
    }
    fun resolution(w: Int, h: Int) {
        if (w > 0 && h > 0) row("Resolution", "$w × $h px")
    }
    if (i.direct)
        runCatching {
            val file = ctx.resolveShared(i.id)
            val attrs =
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            // Some providers return mtime as a substitute for an unknown birth time.
            val created = attrs.creationTime()
            if (created.toMillis() > 0 && created != attrs.lastModifiedTime())
                row("Created", dateText(created.toMillis()))
        }
    runCatching {
        when {
            i.folder -> Unit
            i.image -> {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                cr.read(i).use { BitmapFactory.decodeStream(it, null, options) }
                resolution(options.outWidth, options.outHeight)
                cr.read(i).use {
                    row(
                        "Captured",
                        ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                    )
                }
            }
            i.movie -> {
                val tags = Tags()
                try {
                    tags.setDataSource(ctx, i.id)
                    fun read(key: Int) = tags.extractMetadata(key)
                    read(Tags.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.takeIf { it >= 0 }
                        ?.let { row("Duration", clockText(it)) }
                    if (i.audio) {
                        row("Artist", read(Tags.METADATA_KEY_ARTIST))
                        row("Album", read(Tags.METADATA_KEY_ALBUM))
                        read(Tags.METADATA_KEY_BITRATE)
                            ?.toLongOrNull()
                            ?.takeIf { it > 0 }
                            ?.let { row("Bitrate", "${it/1000} kb/s") }
                    } else {
                        resolution(
                            read(Tags.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
                            read(Tags.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
                        )
                        val duration = read(Tags.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                        val frames = read(Tags.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0
                        if (duration > 0 && frames > 0)
                            row("Average frame rate", "%.2f fps".format(frames * 1000.0 / duration))
                        else
                            read(Tags.METADATA_KEY_CAPTURE_FRAMERATE)
                                ?.toDoubleOrNull()
                                ?.takeIf { it > 0 }
                                ?.let { row("Capture rate", "$it fps") }
                    }
                } finally {
                    tags.release()
                }
            }
            i.pdf ->
                cr.openFileDescriptor(i.id, "r")?.use { fd ->
                    PdfRenderer(fd).use { row("Pages", it.pageCount.toString()) }
                }
        }
    }
}

internal fun accessiblePath(i: Item): String =
    when {
        i.direct || i.id.scheme == "file" -> i.id.path ?: i.uri
        i.id.authority == EXTERNAL ->
            runCatching { DocumentsContract.getDocumentId(i.id) }.getOrDefault(i.uri)
        i.id.authority == "media" &&
            i.location.substringBefore(':').isNotBlank() &&
            ':' in i.location -> i.location
        else -> i.uri
    }

@Composable
internal fun InformationSheet(vm: Library, i: Item, close: () -> Unit) {
    var visible by remember { mutableStateOf(true) }
    val state = remember { androidx.compose.animation.core.MutableTransitionState(false) }
    state.targetState = visible
    if (!visible && state.isIdle) LaunchedEffect(Unit) { close() }
    val ctx = LocalContext.current
    val revision by vm.revision.collectAsState()
    val volumes by vm.roots.collectAsState()
    val disk =
        volumes.firstOrNull { storageKey(it.id, "") == i.location.substringBefore(':') + ":" }
    val storage =
        disk?.title
            ?: when {
                i.location.startsWith("external_primary:") -> "Internal storage"
                i.id.authority == EXTERNAL || i.id.authority == "media" ->
                    i.location.substringBefore(':').ifBlank { "Shared storage" }
                else -> i.id.authority ?: "Local storage"
            }
    AnimatedVisibility(
        state,
        enter = fadeIn() + slideInVertically { it / 12 },
        exit = fadeOut() + slideOutVertically { it / 12 },
    ) {
        Sheet(if (i.folder) "Folder information" else "File information", { visible = false }) {
            val totals by
                produceState<FolderTotals?>(null, i, revision, visible) {
                    if (visible && i.folder) {
                        value = null
                        value =
                            withContext(Dispatchers.IO) {
                                try {
                                    vm.information.get(i, revision) {
                                        folderTotals(TransferStorage(ctx), i)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    FolderTotals(0, 0, 0, true)
                                }
                            }
                    }
                }
            val extra by
                produceState(emptyList<Pair<String, String>>(), i, visible) {
                    if (visible && (i.direct || !i.folder))
                        value = withContext(Dispatchers.IO) { metadata(ctx, i) }
                }
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (i.folder) FolderMark(Modifier.size(54.dp))
                else Icon(Icons.Default.Info, null, Modifier.size(48.dp), tint = palette.primary)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(
                        i.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (!i.folder) sizeLabel(i.bytes)
                        else totals?.let { sizeLabel(it.bytes) } ?: "Calculating…",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
            }
            totals?.let {
                if (it.partial)
                    Text(
                        "Partial totals · Some entries or sizes were unavailable.",
                        Modifier.padding(horizontal = 12.dp),
                        color = palette.error,
                    )
            }
            SelectionContainer {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    @Composable
                    fun field(title: String, value: String) {
                        Column {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.primary,
                            )
                            Text(value)
                        }
                    }
                    totals?.let {
                        field(
                            "Contains · including nested folders",
                            "${it.files} files · ${it.folders} subfolders",
                        )
                    }
                    if (!i.folder) {
                        val ext =
                            i.name
                                .substringAfterLast('.', "")
                                .takeIf { i.name.lastIndexOf('.') > 0 }
                                .orEmpty()
                        field(
                            "Type",
                            when {
                                i.image -> "Photo"
                                i.audio -> "Audio"
                                i.movie -> "Video"
                                i.pdf -> "PDF document"
                                ext.isNotBlank() -> "${ext.uppercase()} file"
                                else -> "File"
                            },
                        )
                        field("Extension", ext.ifBlank { "None" })
                        if (i.type.isNotBlank()) field("MIME type", i.type)
                        if (i.bytes >= 1000) field("Exact size", "${i.bytes} B")
                    }
                    for ((label, text) in extra) field(label, text)
                    field("Storage", storage)
                    val path = accessiblePath(i)
                    field(if (path.startsWith("content://")) "Provider URI" else "Path", path)
                    if (i.modified > 0) field("Last modified", dateText(i.modified))
                    if (i.added > 0) field("Added to library", dateText(i.added))
                }
            }
        }
    }
}
