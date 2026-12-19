package dev.prism

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

const val MB = 1_000_000L
const val LARGE_FILE = 50 * MB
private val labels = listOf("B", "KB", "MB", "GB", "TB")
private val formatters = ThreadLocal<Pair<Locale, NumberFormat>>()

// SI units match the GB/TB printed on storage devices. Keep the original Long for comparisons.
fun sizeLabel(bytes: Long, locale: Locale = Locale.getDefault()): String {
    if (bytes < 0) return "Unknown size"
    val formatter =
        formatters.get()?.takeIf { it.first == locale }?.second
            ?: NumberFormat.getNumberInstance(locale).apply {
                minimumFractionDigits = 0
                maximumFractionDigits = 1
                roundingMode = RoundingMode.HALF_UP
                formatters.set(locale to this)
            }
    var unit = 0
    var number = BigDecimal.valueOf(bytes)
    while (unit < labels.lastIndex && number >= BigDecimal.valueOf(99995, 2)) {
        number = number.movePointLeft(3)
        unit++
    }
    return formatter.format(number) + " " + labels[unit]
}

data class Capacity(val total: Long, val available: Long) {
    val used
        get() = total - available

    val fraction
        get() = (used.toDouble() / total).toFloat()
}

fun capacity(free: Long, total: Long): Capacity? =
    if (total <= 0 || free < 0) null else Capacity(total, free.coerceAtMost(total))

fun totalBytes(items: List<Item>) =
    items.fold(0L) { sum, item -> sum + item.bytes.coerceIn(0L, Long.MAX_VALUE - sum) }

data class TransferProgress(val bytes: Long, val total: Long) {
    fun label() = if (total > 0) sizeLabel(bytes) + " / " + sizeLabel(total) else sizeLabel(bytes)
}
