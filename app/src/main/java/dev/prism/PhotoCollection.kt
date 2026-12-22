package dev.prism

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey

internal val collectionKey = stringPreferencesKey("photos.collection.v1")

// Logical IDs are never used as filesystem paths. The empty leaf means the volume root.
internal fun logicalAlbum(volume: String, leaf: String): String =
    "album:" + storageKey(volume, leaf.trim().lowercase())

internal fun folderCollection(folder: String): String =
    logicalAlbum(folder.substringBefore(':'), folder.substringAfter(':').trimEnd('/').substringAfterLast('/'))

internal fun savedCollection(prefs: Preferences): String {
    val id = prefs[collectionKey] ?: return "All"
    return when {
        id.startsWith("folder:") && ':' in id.removePrefix("folder:") ->
            folderCollection(id.removePrefix("folder:"))
        id.startsWith("album:") && ':' in id.removePrefix("album:") -> id
        id in standardAlbums || id.startsWith("custom:") || id.startsWith("bucket:") -> id
        else -> "All"
    }
}

internal fun folderAlbumTitle(key: String): String =
    key.substringAfter(':').trimEnd('/').substringAfterLast('/').trim().ifBlank { "Storage" }

internal fun collectionTitle(id: String) = when {
    id.startsWith("album:") -> folderAlbumTitle(id.removePrefix("album:")).replaceFirstChar { it.titlecase() }
    id.startsWith("folder:") -> folderAlbumTitle(id.removePrefix("folder:"))
    id.startsWith("bucket:") -> folderAlbumTitle(id.removePrefix("bucket:"))
    else -> id.substringAfter(':')
}

internal fun Item.collectionId(): String? {
    if (':' in location && '|' !in location) return folderCollection(folderOf(location))
    val title = sourceAlbum(this).takeIf { it.isNotBlank() } ?: return null
    // A missing relative path must never become an invented root-level destination.
    if (mediaVolume.isNotBlank()) return logicalAlbum(mediaVolume, folderAlbumTitle(title))
    return "bucket:$title"
}

private fun Item.photoTitle(): String =
    if (':' in location && '|' !in location) folderAlbumTitle(folderOf(location))
    else folderAlbumTitle(sourceAlbum(this))

internal fun inCollection(i: Item, memo: Memo?, id: String, now: Long): Boolean = when (id) {
    "All" -> true
    "Favorites" -> memo?.favorite == true
    "Videos" -> i.type.startsWith("video/")
    "Screenshots" -> i.screenshot
    "Recently added" -> (i.added.takeIf { it > 0 } ?: i.time) > now - 7L * 86400000
    else -> if (id.startsWith("custom:")) memo?.album == id.removePrefix("custom:")
        else i.collectionId() == id
}

internal data class CollectionRow(val id: String, val title: String, val count: Int) {
    val volume: String?
        get() = if (id.startsWith("album:")) id.removePrefix("album:").substringBefore(':') else null
}

// Use the exact file path (including case) within a normalized volume. Never deduplicate
// by bucket, file name, timestamp, size or file contents. Opaque records keep their URI.
internal fun Item.photoKey(): String {
    if (':' !in location || '|' in location || location.substringBefore(':').isBlank()) return uri
    return storageKey(location.substringBefore(':'), location.substringAfter(':').replace("//", "/"))
}

// The photo query supplies capture dates and memo URIs. Only completed, authorized
// volume snapshots may supplement it. An incomplete Files index cannot prove that
// a raw entry is published or that a provider has not explicitly suppressed it.
internal fun uniquePhotos(
    media: List<Item>,
    pages: List<CatalogPage> = emptyList(),
    changes: Map<String, Item?> = emptyMap(),
): List<Item> {
    val policy = DiscoveryPolicy(media, pages)
    val seen = hashSetOf<String>()
    val uris = hashSetOf<String>()
    val result = ArrayList<Item>(media.size)
    val removed = changes.filterValues { it == null }.keys
    fun include(item: Item) {
        if (!item.visual || item.folder || !policy.accepts(item, false)) return
        val key = item.photoKey()
        if (item.uri in removed || key in removed || removed.containsAncestor(key)) return
        if (item.uri in uris || key in seen) return
        uris.add(item.uri)
        seen.add(key)
        result.add(item)
    }
    media.forEach(::include)
    val files = pages.firstOrNull()
    if (files != null && !files.loading && !files.failed && files.volume == null) {
        for (page in pages) {
            if (!page.loading && !page.failed && page.volume != null) page.items.forEach(::include)
        }
    }
    result.sortByDescending { it.time }
    return result
}

// Only number external drives when two of them would otherwise look identical.
// The ordinal is a display hint. Selection and transfer keys never depend on it.
internal fun driveHints(volumes: List<String>): Map<String, String> {
    val external = volumes.filterNot { it == "external_primary" }.distinct().sorted()
    return if (external.size < 2) emptyMap()
    else external.mapIndexed { n, volume -> volume to "Drive ${n + 1}" }.toMap()
}

private fun distinguishDrives(rows: List<CollectionRow>): List<CollectionRow> {
    val hints = rows.groupBy { it.title.lowercase() }.mapValues { (_, matches) ->
        driveHints(matches.mapNotNull { it.volume })
    }
    return rows.map { row ->
        val hint = hints[row.title.lowercase()]?.get(row.volume)
        if (hint == null) row else row.copy(title = "${row.title} · $hint")
    }
}

private val albumOrder = compareBy(String.CASE_INSENSITIVE_ORDER, CollectionRow::title)
    .thenBy { it.volume != "external_primary" }.thenBy { it.id }

// Select a stable existing spelling, preferring mixed case to all caps or lowercase.
private val spelling = compareBy<String> {
    when {
        it.any(Char::isLowerCase) && it.any(Char::isUpperCase) -> 0
        it.any(Char::isLowerCase) -> 1
        else -> 2
    }
}.thenBy { it }

// Both the menu and the opened grid read the same immutable membership snapshot.
internal class PhotoIndex(
    val all: List<Item> = emptyList(),
    notes: Map<String, Memo> = emptyMap(),
    saved: Set<String> = emptySet(),
    now: Long = System.currentTimeMillis(),
) {
    private val groups = linkedMapOf<String, MutableList<Item>>()
    private val titles = hashMapOf<String, String>()
    private val entries: List<CollectionRow>

    init {
        for (id in standardAlbums) if (id != "All") groups[id] = arrayListOf()
        for (name in saved) groups["custom:$name"] = arrayListOf()
        for (item in all) {
            val memo = notes[item.uri]
            for (id in standardAlbums) if (id != "All" && inCollection(item, memo, id, now))
                groups.getValue(id).add(item)
            item.collectionId()?.let { id ->
                groups.getOrPut(id) { arrayListOf() }.add(item)
                val title = item.photoTitle()
                val previous = titles[id]
                if (previous == null) titles[id] = title
                else if (title != previous) {
                    val best = minOf(previous, title, spelling)
                    titles[id] = if (best.all { !it.isUpperCase() })
                        best.replaceFirstChar { it.titlecase() } else best
                }
            }
            memo?.album?.takeIf(String::isNotBlank)?.let {
                groups.getOrPut("custom:$it") { arrayListOf() }.add(item)
            }
        }
        entries = standardAlbums.map(::row) + distinguishDrives(
            groups.keys.filterNot { it in standardAlbums }.map(::row).sortedWith(albumOrder)
        )
    }

    fun items(id: String): List<Item> = if (id == "All") all else groups[id].orEmpty()
    fun title(id: String): String = titles[id] ?: collectionTitle(id)
    private fun row(id: String) = CollectionRow(id, title(id), items(id).size)

    fun rows(current: String): List<CollectionRow> {
        if (current == "All" || current in groups) return entries
        // Keep an unavailable card selected. A partial or empty result is not deletion.
        return entries.take(standardAlbums.size) + distinguishDrives(
            (entries.drop(standardAlbums.size).map { row(it.id) } + row(current)).sortedWith(albumOrder)
        )
    }
}

internal fun collections(
    media: List<Item>, notes: Map<String, Memo>, saved: Set<String>,
    current: String, now: Long = System.currentTimeMillis(),
): List<CollectionRow> = PhotoIndex(uniquePhotos(media), notes, saved, now).rows(current)

// Only a finished inventory of this particular drive can confirm that the last
// matching directory is gone. Inaccessible, partial and detached drives retain selection.
internal fun confirmedMissing(id: String, pages: List<CatalogPage>): Boolean {
    if (!id.startsWith("album:")) return false
    val key = id.removePrefix("album:")
    if (key.substringAfter(':').isBlank()) return false
    val complete = pages.firstOrNull {
        !it.loading && !it.failed && it.volume == key.substringBefore(':')
    } ?: return false
    return complete.items.none { it.folder && folderCollection(it.location) == id }
}
