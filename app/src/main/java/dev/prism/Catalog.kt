package dev.prism

import android.content.*
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun reserved(name: String) =
    name.startsWith(".trashed-", true) || name.startsWith(".pending-", true)

fun storageKey(volume: String, path: String): String {
    val disk = if (volume.equals("primary", true)) "external_primary" else volume.lowercase()
    return disk + ":" + path.trimStart('/')
}

// Missing path information is not evidence that an item lives at a volume root.
internal fun mediaLocation(volume: String, relative: String?, name: String): String {
    if (volume.isBlank() || relative == null || name.isBlank()) return ""
    val dir = relative.trim('/')
    return storageKey(volume, if (dir.isEmpty()) name else "$dir/$name")
}

fun visibleLocation(path: String, hidden: Boolean): Boolean {
    val parts = path.substringAfter(':').split('/')
    for ((index, part) in parts.withIndex()) {
        if (
            part == ".." ||
                reserved(part) ||
                part.startsWith(".prism-restore-", true) ||
                part.equals(".Trash", true) ||
                part.equals(".Trashes", true) ||
                (!hidden && part.startsWith("."))
        )
            return false
        if (part.equals("Android", true))
            when (parts.getOrNull(index + 1)?.lowercase()) {
                "data",
                "obb",
                "sandbox" -> return false
            }
    }
    return true
}

// One resumable queue per mounted volume. Checkpoint at directory boundaries so
// switching categories while a drive is still loading doesn't restart at the root.
private class VolumeScan(private val volume: Volume, private val hidden: Boolean) {
    private val lock = Mutex()
    private val pending = ArrayDeque<File>().apply { add(volume.root) }
    private val committed = ArrayList<Item>()
    private val skipped = linkedSetOf<File>()
    private data class Batch(val stamp: Long, val files: List<Item>, val folders: List<File>)
    private val directories = linkedMapOf<File, Batch>()
    private var lastRevision: Int? = null
    private var generation = 0

    // Revisit only changed directories on media notifications or resume. A
    // category switch with the same revision does not touch the filesystem.
    suspend fun version(revision: Int): Int = lock.withLock {
        if (revision == lastRevision) return@withLock generation
        val dirty = hashSetOf<File>()
        for ((dir, batch) in directories) {
            currentCoroutineContext().ensureActive()
            if (dir.lastModified() != batch.stamp || !dir.canRead()) dirty.add(dir)
        }
        if (dirty.isNotEmpty()) {
            dirty.forEach { directories.remove(it) }
            committed.clear()
            pending.clear()
            skipped.clear()
            pending.add(volume.root)
            generation++
        }
        lastRevision = revision
        generation
    }

    suspend fun run(issue: () -> Unit, add: (Item) -> Unit) =
        lock.withLock {
            committed.forEach(add)
            pending.addAll(skipped)
            skipped.clear()
            while (pending.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val folder = pending.first()
                val cached = directories[folder]
                if (cached != null) {
                    cached.files.forEach(add)
                    committed.addAll(cached.files)
                    pending.removeFirst()
                    pending.addAll(cached.folders)
                    continue
                }
                val stamp = folder.lastModified()
                val children =
                    runCatching {
                            if (allowedPath(volume.root, folder)) folder.listFiles() else null
                        }
                        .getOrNull()
                if (children == null) {
                    skipped.add(pending.removeFirst())
                    issue()
                    continue
                }
                val folders = ArrayList<File>()
                val files = ArrayList<Item>()
                // Record suppression before publishing any row in this directory.
                val marker = children.firstOrNull { it.name.equals(".nomedia", true) }
                marker?.sharedEntry(volume)?.let { files.add(it); add(it) }
                for (f in children) {
                    if (f === marker) continue
                    currentCoroutineContext().ensureActive()
                    if (!hidden && f.name.startsWith(".")) continue
                    val item = f.sharedEntry(volume) ?: continue
                    if (item.folder) folders.add(f)
                    files.add(item)
                    add(item)
                }
                directories[folder] = Batch(stamp, files, folders)
                pending.removeFirst()
                committed.addAll(files)
                for (f in folders) {
                    if (folder == volume.root && f.name.equals("Download", true))
                        pending.addFirst(f)
                    else pending.addLast(f)
                }
            }
            if (skipped.isNotEmpty()) issue()
        }
}

private suspend fun ContentResolver.treeItems(
    tree: Uri,
    hidden: Boolean,
    signal: CancellationSignal,
    issue: () -> Unit,
    add: (Item) -> Unit,
) {
    val external = tree.authority == "com.android.externalstorage.documents"
    val start = Docs.getTreeDocumentId(tree)
    val pending = ArrayDeque<Pair<String, String>>()
    val rootPath =
        if (external) start
        else {
            val doc = Docs.buildDocumentUriUsingTree(tree, start)
            val name =
                runCatching {
                        query(doc, arrayOf("_display_name"), null, null, null, signal)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        }
                    }
                    .getOrNull() ?: start.substringAfterLast('/')
            "${tree.authority}|${Uri.encode(start)}:$name"
        }
    pending.add(start to rootPath)
    val visited = hashSetOf<String>()
    while (pending.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val (parent, path) = pending.removeLast()
        if (!visited.add(parent) || !visibleLocation(path, hidden)) continue
        val doc = Docs.buildDocumentUriUsingTree(tree, parent)
        try {
            query(
                    Docs.buildChildDocumentsUriUsingTree(tree, parent),
                    arrayOf("document_id", "_display_name", "mime_type", "_size", "last_modified"),
                    null,
                    null,
                    null,
                    signal,
                )
                ?.use { c ->
                    val rows = arrayListOf<Item>()
                    while (c.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        if (runCatching { safeName(name) }.isFailure) continue
                        val key =
                            if (external)
                                storageKey(id.substringBefore(':'), id.substringAfter(':'))
                            else "$path/$name"
                        if (!name.equals(".nomedia", true) &&
                            (!visibleLocation(key, hidden) || !visibleLocation(name, hidden))) continue
                        val mime = mediaType(name, c.getString(2))
                        val folder = mime == Docs.Document.MIME_TYPE_DIR
                        if (folder) pending.add(id to key)
                        rows.add(
                            Item(
                                Docs.buildDocumentUriUsingTree(tree, id).toString(),
                                name,
                                mime,
                                if (c.isNull(3)) -1 else c.getLong(3),
                                catalogMillis(c.getLong(4)),
                                folder = folder,
                                location = key,
                                parent = doc.toString(),
                            )
                        )
                    }
                    rows.firstOrNull { it.name.equals(".nomedia", true) }?.let(add)
                    rows.forEach { if (!it.name.equals(".nomedia", true)) add(it) }
                } ?: issue()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            issue()
        }
    }
}

private suspend fun ContentResolver.indexedFiles(
    hidden: Boolean,
    skipVisual: Boolean,
    signal: CancellationSignal,
    add: (Item) -> Unit,
) {
    val files = MediaStore.Files.getContentUri("external")
    query(
            files,
            arrayOf(
                "_id",
                "_display_name",
                "mime_type",
                "_size",
                "date_modified",
                "volume_name",
                "relative_path",
                "media_type",
                "date_added",
            ),
            "is_pending=0 AND mime_type IS NOT NULL" +
                (if (android.os.Build.VERSION.SDK_INT >= 30) " AND is_trashed=0" else "") +
                if (skipVisual) " AND media_type NOT IN (1,3)" else "",
            null,
            "date_modified DESC",
            signal,
        )
        ?.use { c ->
            while (c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val name = c.getString(1) ?: continue
                val mime = mediaType(name, c.getString(2))
                val key = mediaLocation(c.getString(5).orEmpty(), c.getString(6), name)
                if (!visibleLocation(key, hidden)) continue
                val base =
                    when (c.getInt(7)) {
                        1 -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        2 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        3 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        else -> files
                    }
                add(
                    Item(
                        ContentUris.withAppendedId(base, c.getLong(0)).toString(),
                        name,
                        mime,
                        if (c.isNull(3)) -1 else c.getLong(3),
                        catalogMillis(c.getLong(4), seconds = true),
                        added = catalogMillis(c.getLong(8), seconds = true),
                        unindexed = c.getInt(7) == 0,
                        location = key,
                    )
                )
            }
        } ?: error("Media index unavailable")
}

// Each source publishes independently. Slow providers cannot hold the gallery or other
// volumes behind a single await, and the UI never waits for gallery synchronization.
data class CatalogPage(
    val items: List<Item> = emptyList(),
    val loading: Boolean = true,
    val failed: Boolean = false,
    val volume: String? = null,
)

enum class CategoryStatus {
    Loading,
    Content,
    Empty,
    Permission,
    Error,
}

fun categoryStatus(count: Int, loading: Boolean, failed: Boolean, authorized: Boolean) =
    when {
        count > 0 -> CategoryStatus.Content
        loading -> CategoryStatus.Loading
        failed -> CategoryStatus.Error
        !authorized -> CategoryStatus.Permission
        else -> CategoryStatus.Empty
    }

class CatalogSource(
    private val volume: String? = null,
    private val scan: suspend (CancellationSignal, () -> Unit, (Item) -> Unit) -> Unit
) {
    val state = MutableStateFlow(CatalogPage())
    private val publication = Any()
    private var completeAt: Int? = null
    private var token = 0

    // Called by a foreground LaunchedEffect. The timeout lives outside the blocking
    // provider call so even a provider ignoring CancellationSignal can't own the spinner.
    suspend fun load(revision: Int, timeoutMs: Long = 30000) = coroutineScope {
        val id =
            synchronized(publication) {
                if (completeAt == revision) return@coroutineScope
                completeAt = null
                state.value = state.value.copy(loading = true, failed = false)
                ++token
            }
        val signal = CancellationSignal()
        val scanJob =
            launch(Dispatchers.IO) {
                val found = ArrayList<Item>()
                var partial = false
                var last = 0L
                try {
                    scan(signal, { partial = true }) { item ->
                        ensureActive()
                        found.add(item)
                        if (
                            found.size == 1 ||
                                found.size == 100 ||
                                (found.size % 128 == 0 && System.nanoTime() - last > 300_000_000L)
                        ) {
                            last = System.nanoTime()
                            if (found.size >= state.value.items.size) {
                                val snapshot = CatalogPage(found.toList(), true, partial)
                                synchronized(publication) {
                                    if (id == token && isActive) state.value = snapshot
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    ensureActive()
                    partial = true
                }
                ensureActive()
                synchronized(publication) {
                    if (id == token && isActive) {
                        state.value = CatalogPage(found, false, partial, volume)
                        if (!partial) completeAt = revision
                    }
                }
            }
        var timedOut = false
        try {
            timedOut = withTimeoutOrNull(timeoutMs) { scanJob.join() } == null
        } finally {
            // Parent cancellation may finish the child before this finally runs.
            // Retire its generation even then, preserving the latest partial batch.
            synchronized(publication) {
                if (id == token && state.value.loading) {
                    token++
                    state.value =
                        state.value.copy(loading = false, failed = timedOut || state.value.failed)
                }
            }
            if (!scanJob.isCompleted) {
                scanJob.cancel()
                withContext(NonCancellable + Dispatchers.IO) { signal.cancel() }
            }
        }
    }
}

class CategoryIndex(
    ctx: Context,
    roots: List<Volume>,
    trees: List<Uri>,
    hidden: Boolean,
    skipVisual: Boolean = false,
) {
    private val resolver = ctx.applicationContext.contentResolver
    val media = CatalogSource { signal, _, add ->
        resolver.indexedFiles(hidden, skipVisual, signal, add)
    }
    private val scans = roots.map { VolumeScan(it, hidden) }
    val locations =
        roots.mapIndexed { n, volume ->
            val scan = scans[n]
            CatalogSource(storageKey(volume.id, "").dropLast(1)) { _, issue, add ->
                scan.run(issue, add)
            }
        } +
            trees
                .distinct()
                .filterNot { tree ->
                    tree.authority == "com.android.externalstorage.documents" &&
                        roots.any {
                            storageKey(it.id, "") ==
                                storageKey(Docs.getTreeDocumentId(tree).substringBefore(':'), "")
                        }
                }
                .map { tree ->
                    CatalogSource { signal, issue, add ->
                        resolver.treeItems(tree, hidden, signal, issue, add)
                    }
                }
    val pages = (listOf(media) + locations).map { it.state }

    suspend fun load(revisions: Flow<Int>, includeTrees: Boolean = true) = coroutineScope {
        // Conflate notifications while a query is in flight. They must never cancel
        // an unrelated volume or tree or reset the deadline for the current query.
        launch { revisions.conflate().collect { media.load(it) } }
        locations.forEachIndexed { n, source ->
            val scan = scans.getOrNull(n)
            if (scan == null) {
                if (includeTrees) launch { source.load(0) }
            }
            else launch(Dispatchers.IO) {
                revisions.conflate().collect { revision -> source.load(scan.version(revision)) }
            }
        }
    }
}

internal fun Set<String>.containsAncestor(key: String): Boolean {
    if (isEmpty()) return false
    var end = key.indexOf('/')
    while (end >= 0) {
        if (key.substring(0, end + 1) in this) return true
        end = key.indexOf('/', end + 1)
    }
    return false
}

suspend fun categoryItems(
    photos: List<Item>,
    pages: List<CatalogPage>,
    hidden: Boolean,
    category: String,
    changes: Map<String, Item?> = emptyMap(),
): List<Item> {
    val searching = category == "Search"
    // A complete direct inventory is authoritative when MediaStore lags a rename
    // or deletion. During discovery retain the permitted indexed matches.
    val policy = DiscoveryPolicy(photos, pages)
    val completeVolumes = pages.mapNotNullTo(hashSetOf()) {
        if (it.loading || it.failed) null else it.volume
    }
    val entries = linkedMapOf<String, Item>()
    val job = currentCoroutineContext()
    val excluded = changes.keys.filterTo(hashSetOf()) { it.endsWith("/") && changes[it] == null }
    fun put(i: Item) {
        job.ensureActive()
        if ((!searching && (i.folder || !fileCategory(i, category, false))) ||
            !policy.accepts(i, hidden)) return
        val key = i.location.ifEmpty { i.uri }
        if (
            changes.containsKey(i.uri) || changes.containsKey(key) ||
                (i.folder && "$key/" in excluded) || excluded.containsAncestor(key)
        )
            return
        if ((searching || category == "Recent") && completeVolumes.isNotEmpty() && i.uri.startsWith("content://media/") &&
            key.substringBefore(':') in completeVolumes && key !in entries) return
        // Overlapping SAF trees can identify one document through different grants.
        val identity = if ('|' in key && i.parent.isNotEmpty())
            runCatching { i.id.documentKey() }.getOrDefault(key) else key
        if (identity != key && changes.containsKey(identity)) return
        val old = entries[identity]
        // Keep the MediaStore identity so album membership and notes still match.
        if (searching && i.visual && i.uri.startsWith("content://media/")) {
            entries[identity] = i
            return
        }
        if (old == null || i.direct || i.parent.isNotEmpty() && !old.direct)
            entries[identity] =
                if (i.added <= 0 && old != null && old.added > 0) i.copy(added = old.added) else i
        else if (category == "Recent" && i.uri.startsWith("content://media/")) {
            val now = System.currentTimeMillis()
            entries[identity] = old.copy(
                added = maxOf(old.added, i.added.takeIf { it <= now + 300_000 } ?: 0L),
                modified = maxOf(old.modified, i.modified.takeIf { it <= now + 300_000 } ?: 0L),
            )
        } else if (old.added <= 0 && i.added > 0) entries[identity] = old.copy(added = i.added)
    }
    for (page in pages) if (page.volume != null) page.items.forEach(::put)
    for (page in pages) if (page.volume == null) page.items.forEach(::put)
    photos.forEach(::put)
    for ((key, item) in changes) {
        if (
            item != null &&
                (searching || !item.folder) &&
                !excluded.containsAncestor(key) &&
                fileCategory(item, category, false) &&
                policy.accepts(item, hidden) &&
                visibleLocation(key, hidden)
        )
            entries[if (item.folder) key.trimEnd('/') else key] = item
    }
    return entries.values.distinctBy(Item::uri)
}
