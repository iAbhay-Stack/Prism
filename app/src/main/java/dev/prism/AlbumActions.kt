package dev.prism

import android.app.Application
import android.media.MediaScannerConnection
import androidx.datastore.preferences.core.*
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal val albumNames = stringSetPreferencesKey("albums.created")

internal enum class Method {
    Add,
    Move,
    Copy,
}

internal data class Picking(val items: List<Item>, val albums: Boolean, val method: Method)

internal data class Decision(val clash: Clash, val answer: CompletableDeferred<Choice>)

internal data class Done(val message: String, val moved: Boolean, val success: Boolean)

internal data class Album(
    val name: String,
    val cover: Item?,
    val photos: Int,
    val videos: Int,
    val folder: String? = null,
    val destinationHint: String? = null,
) {
    val count
        get() = photos + videos

    val label get() = mediaCountLabel(photos, videos)
}

private fun mediaCountLabel(photos: Int, videos: Int) =
    listOfNotNull(
        if (photos > 0) "$photos " + if (photos == 1) "photo" else "photos" else null,
        if (videos > 0) "$videos " + if (videos == 1) "video" else "videos" else null,
    ).joinToString(" · ").ifBlank { "Empty" }

// A tile is a presentation of possible targets, never a writable folder itself.
internal class AlbumDestination(
    val id: String,
    val name: String,
    val members: List<Album>,
    val badgeLocation: String?,
    val hint: String?,
) {
    val cover = members.mapNotNull { it.cover }.maxByOrNull { it.time }
    val label = mediaCountLabel(members.sumOf { it.photos }, members.sumOf { it.videos })

    fun displayHint(cards: Set<String>): String? {
        if (hint != null || !id.startsWith("album:")) return hint
        val location = requireNotNull(badgeLocation)
        return if (location == "external_primary:" || onCard(location, cards)) null else "External storage"
    }

    fun resolve(selected: String?): Album? =
        if (selected == null) members.singleOrNull()
        else members.singleOrNull { it.folder == selected }
}

// Code 21 already resolves physical paths and their labels. Only Camera needs
// a combined transfer tile. Keep virtual albums and all other folders separate.
internal fun albumDestinations(entries: List<Album>): List<AlbumDestination> {
    val groups = entries.groupBy { album ->
        val key = album.folder
        when {
            key == null -> "custom:" + album.name
            album.name.equals("Camera", ignoreCase = true) -> folderCollection(key)
            else -> "folder:$key"
        }
    }
    val cameras = groups.keys.filter { it.startsWith("album:") }
    val hints = driveHints(cameras.map { it.removePrefix("album:").substringBefore(':') })
    return groups.map { (id, choices) ->
        if (id.startsWith("album:")) {
            val volume = id.removePrefix("album:").substringBefore(':')
            AlbumDestination(id, collectionTitle(id), choices, "$volume:", hints[volume])
        } else {
            val album = choices.single()
            AlbumDestination(id, album.name, choices, album.folder, album.destinationHint)
        }
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, AlbumDestination::name)
        .thenBy { it.badgeLocation != "external_primary:" }.thenBy { it.id })
}

internal fun albums(
    items: List<Item>,
    notes: Map<String, Memo>,
    saved: Set<String>,
    physical: Boolean,
): List<Album> {
    val groups = linkedMapOf<String, MutableList<Item>>()
    if (!physical) {
        for (name in saved + notes.values.map { it.album }) if (name.isNotBlank())
            groups.getOrPut(name) { mutableListOf() }
    }
    val seen = hashSetOf<String>()
    val cameraUris = hashSetOf<String>()
    for (item in items) {
        if (!item.visual || item.folder) continue
        val identity = item.photoKey()
        val key =
            if (physical) {
                if (
                    ':' !in item.location || item.location.startsWith(':') ||
                        '|' in item.location ||
                        !visibleLocation(item.location, true)
                )
                    continue
                folderOf(identity)
            } else notes[item.uri]?.album?.takeIf { it.isNotBlank() } ?: continue
        // The current selection may also be present in both the folder and gallery snapshots.
        if (physical && item.uri.isNotBlank() && folderAlbumTitle(key).equals("Camera", true) &&
            !cameraUris.add(key.substringBefore(':') + ":" + item.uri)) continue
        if (seen.add(identity)) groups.getOrPut(key) { mutableListOf() }.add(item)
    }
    val entries = groups
        .map { (key, list) ->
            val cover = list.maxByOrNull { it.time }
            val photos = list.count { it.image }
            Album(
                if (physical) folderAlbumTitle(key) else key,
                cover,
                photos,
                list.size - photos,
                if (physical) key else null,
            )
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, Album::name).thenBy { it.folder ?: it.name })
    if (!physical) return entries
    // Expose each actual folder. A shared title never supplies a write destination.
    val matches = entries.groupBy { it.name.lowercase() }
    val hints = matches.mapValues { (_, choices) ->
        driveHints(choices.map { requireNotNull(it.folder).substringBefore(':') })
    }
    return entries.map { entry ->
        val name = entry.name.lowercase()
        if (matches.getValue(name).size == 1) entry
        else {
            val key = requireNotNull(entry.folder)
            val volume = key.substringBefore(':')
            val drive = hints.getValue(name)[volume] ?:
                if (volume == "external_primary") "Internal storage" else "External storage"
            val parent = key.substringAfter(':').substringBeforeLast('/', "")
            val context = if (parent.isEmpty()) drive else "$drive › " + parent.replace("/", " › ")
            entry.copy(destinationHint = context)
        }
    }
}

internal fun nameProblem(text: String, names: Collection<String>, virtual: Boolean): String? {
    val name = text.trim()
    return when {
        !validFolderName(name) -> "Enter a valid name without path separators."
        virtual &&
            (name in listOf("All", "Favorites", "Videos", "Screenshots", "Recently added") ||
                name.startsWith("Year ") ||
                name.startsWith("Month ")) -> "This name is used by a collection."
        names.any { it.trim().equals(name, true) } -> "This name already exists."
        else -> null
    }
}

internal class AlbumActions(private val vm: Library) {
    private val app = vm.getApplication<Application>()
    private val journal by lazy { TransferLog(app.noBackupFilesDir) }
    val edits = MutableSharedFlow<Map<String, Item?>>()
    val request = MutableStateFlow<Picking?>(null)
    val progress = MutableStateFlow<MeterState?>(null)
    val conflict = MutableStateFlow<Decision?>(null)
    val completed = MutableStateFlow<Done?>(null)
    private var job: Job? = null

    private val recovery =
        vm.viewModelScope.launch(Dispatchers.IO) {
            journal.pending()?.let {
                vm.message.value =
                    "A transfer was interrupted. Check both locations before retrying. $it"
                journal.clear()
            }
        }

    fun show(
        items: List<Item>,
        albums: Boolean = false,
        method: Method = if (albums) Method.Add else Method.Copy,
    ) {
        if (vm.busy.value) {
            vm.message.value = "Another operation is in progress"
            return
        }
        if (items.isNotEmpty()) request.value = Picking(items, albums, method)
    }

    fun cancel() {
        job?.cancel()
    }

    private fun start(block: suspend () -> Done) {
        if (!vm.busy.compareAndSet(false, true)) return
        progress.value = MeterState()
        job =
            vm.viewModelScope.launch {
                try {
                    recovery.join()
                    completed.value = withContext(Dispatchers.IO) { block() }
                } catch (e: CancellationException) {
                    vm.message.value = "Cancelled. Completed transfers remain in place."
                } catch (e: Exception) {
                    vm.message.value = transferError(e)
                } finally {
                    conflict.value = null
                    progress.value = null
                    request.value = null
                    vm.busy.value = false
                }
            }
    }

    fun add(items: List<Item>, name: String, new: Boolean = false) = start {
        val notes = vm.notes.observe().first().associateBy { it.uri }
        val existing = app.settings.data.first()[albumNames].orEmpty()
        if (new)
            nameProblem(name, existing + notes.values.map { it.album }, true)?.let { error(it) }
        val store = TransferStorage(app)
        val sources =
            vm.photos.value.filter { it.location.isNotEmpty() }.associateBy { it.location }
        val keys =
            items
                .map { i ->
                    val location = i.location.ifEmpty { store.keyFor(i) }
                    sources[location]?.uri ?: i.uri
                }
                .distinct()
        val already = keys.all { notes[it]?.album == name }
        val preserve = keys.mapNotNull { notes[it]?.album?.takeIf(String::isNotBlank) }
        vm.notes.updateSelection(keys, name)
        app.settings.edit { it[albumNames] = it[albumNames].orEmpty() + preserve + name }
        Done(if (already) "Already in $name" else "Added to $name", false, true)
    }

    fun send(items: List<Item>, folder: Item, move: Boolean, create: String? = null) = start {
        val store = TransferStorage(app)
        val tx =
            Transfers(store, move, journal, { progress.value = it }) { clash ->
                val pending = Decision(clash, CompletableDeferred())
                conflict.value = pending
                try {
                    pending.answer.await()
                } finally {
                    conflict.value = null
                }
            }
        var error: String? = null
        try {
            try {
                tx.run(items, folder, create)
            } catch (e: Exception) {
                error = transferError(e)
            }
        } finally {
            // A cancellation stops the current stream. Publish completed files even when
            // a later member failed. Avoid tying finalization to the originating viewer.
            withContext(NonCancellable) {
                if (tx.result.changed || create != null) {
                    progress.value = progress.value?.copy(stage = "Refreshing folders")
                    if (create != null && tx.result.folders == 0) vm.folderRevision.update { it + 1 }
                    runCatching { publish(store, tx.result) }
                        .onFailure {
                            error =
                                listOfNotNull(error, "Refresh folders to check results.")
                                    .joinToString(" ")
                        }
                }
            }
        }
        val summary = tx.result.summary(move)
        val removed = tx.result.files.any { it.removed }
        val ok =
            error == null &&
                tx.result.retained == 0 &&
                (!move || tx.result.files.all { it.removed })
        Done(
            listOfNotNull(summary.takeIf { it.isNotEmpty() }, error).joinToString("\n"),
            removed,
            ok,
        )
    }

    internal suspend fun publish(store: TransferStorage, result: Delivery) {
        val paths = linkedSetOf<String>()
        val before = vm.photos.value
        val moved = mutableListOf<Pair<Item, Item>>()
        for (r in result.files) {
            if (r.target.direct) paths.add(requireNotNull(r.target.id.path))
            if (r.removed) {
                val src = r.source
                if (src.direct) paths.add(requireNotNull(src.id.path))
                else if (src.id.authority == "media")
                    store.disk(src.location)?.let {
                        paths.add(File(it.root, src.location.substringAfter(':')).path)
                    }
                moved.add(src to r.target)
            }
        }
        if (paths.isNotEmpty()) {
            val done = CompletableDeferred<Unit>()
            val remaining = AtomicInteger(paths.size)
            runCatching {
                // A single connection queues these paths sequentially on Android.
                MediaScannerConnection.scanFile(app, paths.toTypedArray(), null) { _, _ ->
                    if (remaining.decrementAndGet() == 0) done.complete(Unit)
                }
                withTimeoutOrNull(3500) { done.await() }
            }
        }
        // Patch mounted inventories by storage key. Re-enumerate just the open
        // folder rather than restarting every volume scan after one transfer.
        val changes = linkedMapOf<String, Item?>()
        for (r in result.files) {
            if (r.removed) {
                changes[store.keyFor(r.source).ifEmpty { r.source.uri }] = null
                changes[r.source.uri] = null
            }
            changes[r.target.place()] = r.target
        }
        // A directory move changes the folder rows too, including empty directories.
        if (result.folders > 0) vm.folderRevision.update { it + 1 }
        edits.emit(changes)
        val open = vm.path.lastOrNull()?.uri
        val refreshFolder =
            open != null &&
                (result.folders > 0 ||
                    result.files.any { r ->
                        fun inside(item: Item): Boolean =
                            if (open.scheme == "file" && item.direct)
                                File(requireNotNull(item.id.path)).parent == open.path
                            else if (open.scheme == "file") true
                            else item.sourceParent() == open.documentKey() || item.parent.isEmpty()
                        inside(r.target) || r.removed && inside(r.source)
                    })
        val refreshed = runCatching { if (refreshFolder) vm.browse(vm.path) }
        vm.information.clear()
        vm.copies.value = null
        vm.roots.value = app.volumes()
        if (result.files.any { it.source.visual || it.target.visual }) {
            withContext(Dispatchers.Main) { vm.sync() }
            vm.awaitPhotos()
        }
        if (moved.isNotEmpty()) {
            val notes = vm.notes.observe().first().associateBy { it.uri }
            if (notes.isNotEmpty()) {
                val oldIds =
                    before.asSequence().filter { it.uri in notes }.associateBy { it.location }
                val targets = moved.mapTo(hashSetOf()) { it.second.location }
                val after =
                    vm.photos.value
                        .asSequence()
                        .filter { it.location in targets }
                        .associateBy { it.location }
                val changes =
                    moved.mapNotNull { (src, dst) ->
                        val location = if (src.direct) store.keyFor(src) else src.location
                        val memo =
                            notes[src.uri]
                                ?: oldIds[location]?.let { notes[it.uri] }
                                ?: return@mapNotNull null
                        val next = after[dst.location]?.uri ?: dst.uri
                        if (memo.uri != next && next !in notes) memo.uri to next else null
                    }
                if (changes.isNotEmpty()) vm.notes.relocateBatch(changes)
            }
        }
        refreshed.getOrThrow()
    }
}

internal fun transferError(e: Throwable) =
    when (e) {
        is CancellationException -> "Cancelled. Completed files kept."
        is SecurityException -> "Storage permission changed. Grant access to the folder and retry."
        is java.io.FileNotFoundException ->
            "File or drive unavailable. Reconnect storage and retry."
        is java.nio.file.FileAlreadyExistsException -> "A file with this name already exists."
        is java.nio.file.AccessDeniedException ->
            "Storage permission is required. Grant folder access and retry."
        is java.nio.file.NoSuchFileException ->
            "File or storage device unavailable. Reconnect and retry."
        is java.io.IOException ->
            when {
                e.message.orEmpty().contains("ENOSPC") ->
                    "Insufficient storage space on the destination."
                e.message.orEmpty().contains("EACCES") ->
                    "Storage permission is required. Grant folder access and retry."
                else -> "Transfer interrupted. Check free space and reconnect storage."
            }
        is IllegalArgumentException -> "Invalid file name or folder address. Refresh and retry."
        else -> e.localizedMessage ?: "Storage unavailable. Check both locations."
    }

internal fun sourceAlbum(i: Item): String =
    i.album.ifBlank {
        val path = if (i.direct) i.id.path.orEmpty() else i.location.substringAfter(':', "")
        path.substringBeforeLast('/', "").substringAfterLast('/')
    }

internal val standardAlbums = listOf("All", "Favorites", "Videos", "Screenshots", "Recently added")
