package dev.prism

import androidx.core.net.toUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Apply this policy to cached records as well as fresh scan results. The preference
// never grants storage access or reveals pending, recovery or protected content.
internal fun fileVisible(item: Item, hidden: Boolean): Boolean {
    if (reserved(item.name) || (!hidden && item.name.startsWith('.'))) return false
    val path =
        item.location.ifEmpty {
            when {
                item.direct -> item.id.path.orEmpty()
                item.uri.startsWith("content://$EXTERNAL/") ->
                    runCatching { item.id.documentKey() }.getOrNull() ?: return false
                else -> item.name
            }
        }
    return visibleLocation(path, hidden)
}

internal data class SourceTab(val key: String, val title: String)

internal class FolderListing(
    val files: List<Item> = emptyList(),
    val tabs: List<SourceTab> = emptyList(),
    private val members: Map<String, List<Item>> = emptyMap(),
) {
    fun selected(key: String) = if (key in members) key else ""

    fun rows(key: String) = members[key] ?: files
}

private data class FolderIdentity(val key: String, val name: String, val context: String)

// MediaStore and direct paths share a normalized volume + relative path.
// Opaque providers must be keyed by authority and document ID, not title.
private fun Item.origin(): FolderIdentity? {
    val parentUri = parent.takeIf { it.isNotBlank() }?.toUri()
    if (parentUri != null && parentUri.authority != EXTERNAL) {
        val id = runCatching { parentUri.documentKey() }.getOrNull() ?: return null
        val path = location.substringAfter(':').substringBeforeLast('/', "")
        val label =
            path.substringAfterLast('/').ifBlank {
                parentUri.lastPathSegment?.substringAfterLast('/') ?: return null
            }
        return FolderIdentity(
            id,
            label,
            path.substringBeforeLast('/', "").ifEmpty { parentUri.authority.orEmpty() },
        )
    }
    val path =
        location.ifBlank {
            if (direct) "storage:" + id.path.orEmpty().trimStart('/')
            else if (parentUri != null)
                runCatching { parentUri.documentKey().trimEnd('/') + "/" + name }.getOrNull()
                    ?: return null
            else return null
        }
    if (':' !in path) return null
    val key = folderOf(storageKey(path.substringBefore(':'), path.substringAfter(':')))
    val folder = key.substringAfter(':')
    val volume =
        key.substringBefore(':').let { if (it == "external_primary") "Internal storage" else it }
    val context =
        listOf(volume, folder.substringBeforeLast('/', ""))
            .filter { it.isNotBlank() }
            .joinToString(" / ")
    return FolderIdentity(key, folder.substringAfterLast('/').ifBlank { volume }, context)
}

internal suspend fun folderListing(files: List<Item>): FolderListing {
    val job = currentCoroutineContext()
    val identities = linkedMapOf<String, FolderIdentity>()
    val members = mutableMapOf<String, MutableList<Item>>()
    for (file in files) {
        job.ensureActive()
        val origin = file.origin() ?: continue
        identities.putIfAbsent(origin.key, origin)
        members.getOrPut(origin.key) { arrayListOf() }.add(file)
    }
    val counts = identities.values.groupingBy { it.name.lowercase() }.eachCount()
    val seen = mutableMapOf<String, Int>()
    val tabs =
        identities.values
            .sortedWith(compareBy({ it.name.lowercase() }, { it.context }, { it.key }))
            .map {
                val title =
                    if (it.name.equals("All", true) || counts[it.name.lowercase()]!! > 1)
                        "${it.name} · ${it.context}"
                    else it.name
                val n = seen.getOrDefault(title, 0) + 1
                seen[title] = n
                SourceTab(it.key, if (n == 1) title else "$title ($n)")
            }
    return FolderListing(files, tabs, members)
}
