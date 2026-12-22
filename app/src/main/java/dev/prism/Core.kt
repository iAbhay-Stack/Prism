package dev.prism

import java.io.*
import java.security.MessageDigest
import java.time.*

data class Item
@JvmOverloads
constructor(
    val uri: String,
    val name: String,
    val type: String,
    val bytes: Long,
    val time: Long,
    val album: String = "",
    val folder: Boolean = false,
    val location: String = "",
    val parent: String = "",
    val modified: Long = time,
    val added: Long = 0,
    val unindexed: Boolean = false,
    val mediaVolume: String = "",
) {
    val screenshot
        get() =
            name.contains("screenshot", true) ||
                album.contains("screenshot", true) ||
                name.contains("screen_shot", true)

    val date
        get() = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
}

private val minimumSize = Regex("""larger than (\d+) mb""")

class SearchQuery(query: String, today: LocalDate) {
    private val normalized = query.lowercase()
    private val size = minimumSize.find(normalized)
    private val threshold = size?.groupValues?.get(1)?.toDouble()?.times(MB)
    private val lastWeek = "last week" in normalized
    private val monday = today.with(DayOfWeek.MONDAY)
    private val previous = monday.minusWeeks(1)
    private val yesterday = today.minusDays(1)
    private val words =
        normalized.replace("last week", "").replace(minimumSize, "").split(' ').filterNot {
            it.isBlank() || it == "files" || it == "from" || it == "containing"
        }

    fun accepts(i: Item, note: String): Boolean {
        if (threshold != null && i.bytes <= threshold) return false
        if (lastWeek && (i.date < previous || i.date >= monday)) return false
        return words.all { word ->
            when (word) {
                "screenshots" -> i.screenshot
                "photos" -> i.type.startsWith("image/")
                "videos" -> i.type.startsWith("video/")
                "yesterday" -> i.date == yesterday
                else ->
                    i.name.contains(word, true) ||
                        i.album.contains(word, true) ||
                        i.type.contains(word, true) ||
                        note.contains(word, true) ||
                        (word.first().isDigit() && i.date.toString().contains(word)) ||
                        (calendarWords.contains(word) && i.date.month.name.contains(word, true))
            }
        }
    }

    private val calendarWords =
        words.filter { word -> Month.values().any { it.name.contains(word, true) } }.toSet()
}

fun matches(i: Item, query: String, note: String = "", today: LocalDate = LocalDate.now()) =
    SearchQuery(query, today).accepts(i, note)

fun digest(input: InputStream): List<Byte> =
    input.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val n = it.read(buf)
            if (n < 0) break
            hash.update(buf, 0, n)
        }
        hash.digest().toList()
    }

fun duplicates(items: List<Item>, open: (Item) -> InputStream): List<Item> =
    items
        .distinctBy { it.uri }
        .filter { !it.folder && it.bytes > 0 }
        .groupBy { it.bytes }
        .values
        .filter { it.size > 1 }
        .flatMap { group ->
            group
                .groupBy { digest(open(it)) }
                .values
                .flatMap { candidates ->
                    val original = candidates.first()
                    candidates.drop(1).filter { other ->
                        open(original).use { a ->
                            open(other).use { b ->
                                val left = ByteArray(65536)
                                val right = ByteArray(65536)
                                val x = DataInputStream(a)
                                val y = DataInputStream(b)
                                var remaining = original.bytes
                                var same = true
                                while (remaining > 0 && same) {
                                    if (Thread.currentThread().isInterrupted)
                                        throw InterruptedIOException()
                                    val n = minOf(remaining, left.size.toLong()).toInt()
                                    x.readFully(left, 0, n)
                                    y.readFully(right, 0, n)
                                    same = left.contentEquals(right)
                                    remaining -= n
                                }
                                same && x.read() == -1 && y.read() == -1
                            }
                        }
                    }
                }
        }

fun safeName(name: String): String {
    require(
        name.isNotBlank() &&
            name != "." &&
            name != ".." &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }
    )
    return name
}

fun archivePath(path: String): List<String> {
    require(':' !in path)
    return path.removeSuffix("/").split('/').map(::safeName).also { require(it.size <= 32) }
}
