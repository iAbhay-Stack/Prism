package dev.prism

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// One cache per authorized inventory. CatalogPage.items is immutable after publication.
// Compare snapshot references so status-only changes never invalidate sorted lists.
internal class FileViews {
    private val mutex = Mutex()
    private var inputs: List<List<Item>> = emptyList()
    private var edits: Map<String, Item?>? = null
    private val categories = android.util.LruCache<Pair<String, FileOrder>, FolderListing>(2)
    private var searchable: List<Item>? = null
    private var recentRows: FolderListing? = null
    private var ranked: List<Item>? = null
    private var policy: DiscoveryPolicy? = null
    private var complete = emptyList<String>()
    private var hidden = false

    private fun update(
        media: List<Item>,
        pages: List<CatalogPage>,
        showHidden: Boolean,
        changes: Map<String, Item?>,
    ) {
        val volumes = pages.mapNotNull { if (it.loading || it.failed) null else it.volume }
        if (
            hidden != showHidden || complete != volumes ||
                inputs.size != pages.size + 1 ||
                inputs.first() !== media ||
                pages.indices.any { pages[it].items !== inputs[it + 1] }
        ) {
            inputs = listOf(media) + pages.map { it.items }
            hidden = showHidden
            complete = volumes
            ranked = null
            policy = null
            recentRows = null
            categories.evictAll()
            searchable = null
        }
        if (edits !== changes) {
            edits = changes
            recentRows = null
            categories.evictAll()
            searchable = null
        }
    }

    suspend fun inventory(
        media: List<Item>,
        pages: List<CatalogPage>,
        hidden: Boolean,
        changes: Map<String, Item?>,
    ): List<Item> = mutex.withLock {
        update(media, pages, hidden, changes)
        searchable ?: categoryItems(media, pages, hidden, "Search", changes).also {
            searchable = it
        }
    }

    suspend fun category(
        media: List<Item>,
        pages: List<CatalogPage>,
        hidden: Boolean,
        changes: Map<String, Item?>,
        name: String,
        sort: FileOrder,
    ): FolderListing =
        mutex.withLock {
            update(media, pages, hidden, changes)
            val key = name to sort
            categories.get(key)?.let {
                return@withLock it
            }
            val matches = categoryItems(media, pages, hidden, name, changes)
            val ordered = matches.sortedWith(sort)
            currentCoroutineContext().ensureActive()
            // Group once in display order. Every subfolder inherits the same sort.
            folderListing(ordered).also { categories.put(key, it) }
        }

    // One immutable, ranked inventory for the preview and all source-folder tabs.
    suspend fun recent(
        media: List<Item>,
        pages: List<CatalogPage>,
        hidden: Boolean,
        changes: Map<String, Item?>,
        preview: Boolean = false,
    ): FolderListing = mutex.withLock {
        update(media, pages, hidden, changes)
        recentRows?.let { return@withLock if (preview) FolderListing(it.files.take(3)) else it }
        val base = ranked ?: recentFiles(categoryItems(media, pages, hidden, "Recent"))
            .also { ranked = it }
        val limit = if (preview) 3 else Int.MAX_VALUE
        // The sorted base already passed discovery. Walk only as far as the
        // first three survivors for home, even after a whole-folder move.
        val rows = if (changes.isEmpty()) base.take(limit) else {
            val rules = policy ?: DiscoveryPolicy(media, pages).also { policy = it }
            val removed = changes.keys.filterTo(hashSetOf()) { it.endsWith("/") && changes[it] == null }
            val retained = base.asSequence().filter { file ->
                val key = file.location.ifEmpty { file.uri }
                key !in changes && file.uri !in changes && !removed.containsAncestor(key) &&
                    !('|' in key && file.parent.isNotEmpty() &&
                        runCatching { file.id.documentKey() }.getOrDefault(key) in changes)
            }.take(limit)
            val additions = changes.mapNotNull { (key, item) ->
                item?.takeIf { !it.folder && !removed.containsAncestor(key) &&
                    rules.accepts(it, hidden) && visibleLocation(key, hidden) }
            }
            recentFiles((additions + retained).distinctBy(Item::uri), limit)
        }
        if (preview) FolderListing(rows) else folderListing(rows).also { recentRows = it }
    }
}

internal suspend fun searchFiles(
    items: List<Item>,
    query: String,
    memos: Map<String, Memo>,
    sort: FileOrder,
): List<Item> {
    val text = query.trim()
    val search = SearchQuery(text, java.time.LocalDate.now())
    val job = currentCoroutineContext()
    return items.filter { item ->
        job.ensureActive()
        item.name.contains(text, ignoreCase = true) ||
            search.accepts(item, memos[item.uri]?.let {
                it.note + " " + it.album + if (it.favorite) " favorites" else ""
            }.orEmpty())
    }.sortedWith(sort)
}

// Reconstruct the authorized tree chain only on navigation, never by parsing opaque IDs.
internal fun treeShortcut(folder: Item, pages: List<CatalogPage>): String {
    val parents = pages.asSequence().flatMap { it.items.asSequence() }
        .filter { it.folder }.associateBy { it.uri }
    val chain = linkedSetOf<String>()
    var item = folder
    while (chain.add(item.uri)) {
        val parent = parents[item.parent]
        if (parent == null) {
            require(item.parent.isNotEmpty())
            return (chain.toList() + item.parent).asReversed().joinToString("\n")
        }
        item = parent
    }
    error("Invalid folder hierarchy")
}

// Keep Files searches scoped to the selected directory, including descendants.
// Document IDs are opaque: follow the parent links published by the tree scan.
internal suspend fun folderMatches(
    query: String,
    shown: List<Item>,
    inventory: List<Item>,
    directory: android.net.Uri?,
    roots: List<Volume>,
    sort: FileOrder,
): List<Item> {
    val text = query.trim()
    val job = currentCoroutineContext()
    val results = linkedMapOf<String, Item>()
    fun add(item: Item) {
        if (item.name.contains(text, true))
            results.putIfAbsent(item.location.ifEmpty { item.uri }, item)
    }
    for (item in shown) {
        job.ensureActive()
        add(item)
    }
    if (directory == null || inventory.isEmpty()) return results.values.toList()
    val prefix = when {
        directory.scheme == "file" -> {
            val folder = java.io.File(requireNotNull(directory.path))
            roots.firstOrNull { folder.toPath().startsWith(it.root.toPath()) }?.let {
                storageKey(it.id, folder.relativeTo(it.root).invariantSeparatorsPath)
            }
        }
        directory.authority == EXTERNAL -> runCatching { directory.documentKey() }.getOrNull()
        else -> null
    }
    val parents = hashSetOf(directory.toString())
    for (item in inventory) {
        job.ensureActive()
        if (prefix != null) {
            if (item.location != prefix && under(item.location, prefix)) add(item)
        } else if (item.parent in parents) {
            if (item.folder) parents.add(item.uri)
            if (item.parent != directory.toString()) add(item)
        }
    }
    return results.values.sortedWith(sort)
}
