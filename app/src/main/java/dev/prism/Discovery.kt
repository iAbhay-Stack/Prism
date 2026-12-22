package dev.prism

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// MediaStore normally uses seconds. SAF and NIO normally use milliseconds.
// Reject corrupt/future dates independently so one bad clock cannot pin a row.
internal fun catalogMillis(value: Long, seconds: Boolean = false): Long = when {
    value <= 0 -> 0
    value in 1_000_000_000L..9_999_999_999L || seconds && value < 1_000_000_000L -> value * 1000
    value >= 100_000_000_000_000_000L -> value / 1_000_000
    value >= 100_000_000_000_000L -> value / 1000
    else -> value
}

internal fun Item.recentTime(now: Long = System.currentTimeMillis()): Long {
    fun valid(value: Long) = value.takeIf { it in 1..(now + 300_000) } ?: 0L
    return maxOf(valid(added), valid(modified))
}

internal fun recentFiles(items: List<Item>, limit: Int = Int.MAX_VALUE): List<Item> {
    val now = System.currentTimeMillis()
    val rank = compareByDescending<Item> { it.recentTime(now) }.thenBy { it.name }.thenBy { it.uri }
    return items.asSequence()
        .filter { !it.folder && !reserved(it.name) && it.recentTime(now) > 0 }
        .sortedWith(rank).take(limit.coerceAtLeast(0)).toList()
}

internal suspend fun recentGroups(
    items: List<Item>,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<Pair<String, List<Item>>> {
    val older = DateTimeFormatter.ofPattern("EEE, MMM d · yyyy")
    val yesterday = today.minusDays(1)
    val job = currentCoroutineContext()
    val now = System.currentTimeMillis()
    return items.groupBy {
        job.ensureActive()
        when (val date = Instant.ofEpochMilli(it.recentTime(now)).atZone(zone).toLocalDate()) {
            today -> "Today"
            yesterday -> "Yesterday"
            else -> date.format(older)
        }
    }.toList()
}

private val debris = setOf(".thumbnails", "thumbnails", ".cache", "cache", "caches",
    ".trash", ".trashes", ".recycle", ".recyclebin", "\$recycle.bin", "lost.dir",
    ".nomedia", ".ds_store", "thumbs.db", ".pending", ".temp")
private val temporary = listOf(".part", ".partial", ".crdownload", ".tmp", ".download")
private val messaging = setOf("whatsapp", "whatsapp business", "telegram", "signal", "messenger")

// Keep manual folder navigation separate. An index suppression is not a filesystem
// permission and Show hidden is not permission to surface suppressed media.
internal class DiscoveryPolicy(photos: List<Item>, pages: List<CatalogPage>) {
    private val blocked = hashSetOf<String>()
    private val negative = hashSetOf<String>()
    private val indexed = hashSetOf<String>()

    init {
        fun record(i: Item) {
            val key = i.location
            if (key.isEmpty()) return
            when {
                i.name.equals(".nomedia", true) -> blocked.add(key.dropLast(i.name.length))
                i.unindexed -> negative.add(key)
                i.uri.startsWith("content://media/") && (i.image || i.movie) -> indexed.add(key)
            }
        }
        photos.forEach(::record)
        for (page in pages) page.items.forEach(::record)
    }

    fun accepts(i: Item, hidden: Boolean): Boolean {
        if (i.uri.isBlank() || i.name.isBlank() || !fileVisible(i, hidden)) return false
        val key = i.location
        val path = key.substringAfter(':').ifBlank { i.name }.lowercase()
        val parts = path.split('/')
        if (parts.any { it in debris || it.startsWith(".prism-") || it.startsWith(".trash-") } ||
            temporary.any { parts.last().endsWith(it) } || i.name.startsWith("~$")) return false
        if (i.folder || !(i.image || i.movie)) return true
        if (i.unindexed || key in negative || key.substringBefore(':') + ":" in blocked ||
            blocked.containsAncestor(key)) return false
        // A raw walk can see private messaging downloads that MediaStore omits.
        // Require positive publication for app-managed media, not for documents
        // or arbitrary new camera/download files awaiting the next index pass.
        val managed = path.startsWith("android/media/") || parts.any { it in messaging }
        return !managed || key in indexed
    }
}
