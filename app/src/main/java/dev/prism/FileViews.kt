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
    private var shortlist: List<Item>? = null
    private var activity: Map<String, Long> = emptyMap()
    private var hidden = false

    private fun update(
        media: List<Item>,
        pages: List<CatalogPage>,
        showHidden: Boolean,
        changes: Map<String, Item?>,
    ) {
        if (
            hidden != showHidden ||
                inputs.size != pages.size + 1 ||
                inputs.first() !== media ||
                pages.indices.any { pages[it].items !== inputs[it + 1] }
        ) {
            inputs = listOf(media) + pages.map { it.items }
            hidden = showHidden
            shortlist = null
            categories.evictAll()
            searchable = null
        }
        if (edits !== changes) {
            edits = changes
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

    suspend fun recent(
        media: List<Item>,
        pages: List<CatalogPage>,
        hidden: Boolean,
        changes: Map<String, Item?>,
        opened: Map<String, Long>,
        all: Boolean,
    ): List<Item> =
        mutex.withLock {
            update(media, pages, hidden, changes)
            if (all)
                return@withLock recentFiles(
                    categoryItems(media, pages, hidden, "Recent", changes),
                    opened,
                )
            // Keep a few runners-up, not a second copy of the entire inventory. Overlay
            // additions and tombstones on this window. Refill if too many originals left.
            val base = if (activity == opened) shortlist else null
            val candidates =
                base
                    ?: recentFiles(categoryItems(media, pages, hidden, "Recent"), opened, 12).also {
                        activity = opened
                        shortlist = it
                    }
            if (changes.isEmpty()) return@withLock candidates.take(3)
            val retained =
                categoryItems(
                        candidates,
                        emptyList(),
                        hidden,
                        "Recent",
                        changes.filterValues { it == null || it.folder },
                    )
                    .count { it.location.ifEmpty { it.uri } !in changes && it.uri !in changes }
            if (candidates.size == 12 && retained < 3)
                return@withLock recentFiles(
                    categoryItems(media, pages, hidden, "Recent", changes),
                    opened,
                    3,
                )
            recentFiles(
                categoryItems(candidates, emptyList(), hidden, "Recent", changes),
                opened,
                3,
            )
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
