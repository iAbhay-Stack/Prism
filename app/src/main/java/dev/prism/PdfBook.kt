package dev.prism

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.util.LruCache
import androidx.datastore.preferences.core.*
import androidx.lifecycle.viewModelScope
import java.security.MessageDigest
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val Item.pdf
    get() = type.equals("application/pdf", true) || name.endsWith(".pdf", true)

data class ReadingMark(val index: Int = 0, val units: Float = 0f)

private val marksKey = stringPreferencesKey("readingPositions")

private fun String.documentKey() =
    android.util.Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(toByteArray()),
        android.util.Base64.NO_WRAP,
    )

fun readMark(saved: String, key: String): ReadingMark {
    val row =
        saved.lineSequence().firstOrNull { it.startsWith("$key ") }?.split(' ')
            ?: return ReadingMark()
    return ReadingMark(
        row.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
        row.getOrNull(2)?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: 0f,
    )
}

suspend fun Context.saveMark(uri: String, mark: ReadingMark) {
    val key = uri.documentKey()
    settings.edit { p ->
        val others =
            p[marksKey]
                .orEmpty()
                .lineSequence()
                .filter { it.isNotEmpty() && !it.startsWith("$key ") }
                .take(79)
        p[marksKey] = (sequenceOf("$key ${mark.index} ${mark.units}") + others).joinToString("\n")
    }
}

data class PdfRegion(
    val page: Int,
    val width: Int,
    val x: Int = 0,
    val y: Int = 0,
    val tile: Boolean = false,
)

const val TILE = 768
const val PDF_CACHE = 16 * 1024 * 1024

// PdfRenderer permits one open page at a time. Serializing on an IO worker
// also prevents disposal from closing a descriptor in the middle of a render.
class PdfBook private constructor(private val pdf: PdfRenderer, initial: ReadingMark) {
    val count = pdf.pageCount
    var mark = if (initial.index in 0 until count) initial else ReadingMark()
    private val lock = Mutex()
    private var closed = false
    private val sizes = LruCache<Int, Float>(256)
    private val cache =
        object : LruCache<PdfRegion, Bitmap>(PDF_CACHE) {
            override fun sizeOf(key: PdfRegion, value: Bitmap) = value.allocationByteCount
        }
    val cachedBytes
        get() = cache.size()

    companion object {
        fun open(
            ctx: Context,
            item: Item,
            mark: ReadingMark,
            signal: android.os.CancellationSignal? = null,
        ): PdfBook {
            val descriptor =
                requireNotNull(ctx.contentResolver.openFileDescriptor(item.id, "r", signal))
            val renderer =
                try {
                    PdfRenderer(descriptor)
                } catch (e: Exception) {
                    descriptor.close()
                    throw e
                }
            if (renderer.pageCount <= 0) {
                renderer.close()
                error("Empty document")
            }
            return PdfBook(renderer, mark)
        }
    }

    suspend fun close() =
        withContext(NonCancellable + Dispatchers.IO) {
            lock.withLock {
                if (!closed) {
                    closed = true
                    cache.evictAll()
                    pdf.close()
                }
            }
        }

    fun knownAspect(index: Int) = sizes[index]

    suspend fun aspect(index: Int): Float =
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(!closed)
                sizes[index]
                    ?: pdf.openPage(index).use { page ->
                        require(page.width > 0 && page.height > 0)
                        (page.height.toFloat() / page.width).also { sizes.put(index, it) }
                    }
            }
        }

    suspend fun render(r: PdfRegion): Bitmap =
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(!closed)
                cache[r]?.let {
                    return@withLock it
                }
                ensureActive()
                pdf.openPage(r.page).use { page ->
                    require(page.width > 0 && page.height > 0 && r.width > 0)
                    val scale =
                        if (r.tile) r.width.toFloat() / page.width
                        else
                            min(
                                r.width.toFloat() / page.width,
                                1440f / max(page.width, page.height),
                            )
                    val w =
                        if (r.tile) TILE else (page.width * scale).roundToInt().coerceIn(1, 1440)
                    val h =
                        if (r.tile) TILE else (page.height * scale).roundToInt().coerceIn(1, 1440)
                    val image = androidx.core.graphics.createBitmap(w, h)
                    image.eraseColor(android.graphics.Color.WHITE)
                    val matrix =
                        Matrix().apply {
                            setScale(scale, scale)
                            postTranslate(-r.x.toFloat(), -r.y.toFloat())
                        }
                    page.render(image, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    ensureActive()
                    cache.put(r, image)
                    image
                }
            }
        }
}

@androidx.compose.runtime.Composable
fun rememberPdf(ctx: Context, item: Item, vm: Library): Pair<PdfBook?, String?> {
    val state =
        androidx.compose.runtime.remember(item.uri) {
            androidx.compose.runtime.mutableStateOf<Pair<PdfBook?, String?>>(null to null)
        }
    val signal = androidx.compose.runtime.remember(item.uri) { android.os.CancellationSignal() }
    androidx.compose.runtime.DisposableEffect(signal) {
        onDispose {
            if (state.value.first == null)
                vm.viewModelScope.launch(Dispatchers.IO) { signal.cancel() }
        }
    }
    androidx.compose.runtime.LaunchedEffect(item.uri) {
        var book: PdfBook? = null
        // Report a deadline even if a removable provider ignores cancellation.
        val watchdog = launch {
            delay(15000)
            state.value =
                null to "Opening timed out. Check the storage connection and reopen this PDF."
            withContext(Dispatchers.IO) { signal.cancel() }
        }
        try {
            vm.readingWrite?.join()
            withContext(Dispatchers.IO) {
                val data = ctx.settings.data.first()[marksKey].orEmpty()
                book = PdfBook.open(ctx, item, readMark(data, item.uri.documentKey()), signal)
                book?.let { it.aspect(it.mark.index) }
            }
            if (state.value.second != null) return@LaunchedEffect
            watchdog.cancel()
            state.value = book to null
            awaitCancellation()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (state.value.second == null)
                state.value =
                    null to
                        if (e is SecurityException) "This PDF is protected or access was denied."
                        else "Cannot open this PDF. Check the file and its storage location."
        } finally {
            watchdog.cancel()
            book?.let { it.close() }
        }
    }
    val book = state.value.first
    if (book != null) {
        val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        androidx.compose.runtime.DisposableEffect(book, owner) {
            fun persist() {
                val mark = book.mark
                val previous = vm.readingWrite
                vm.readingWrite =
                    vm.viewModelScope.launch(Dispatchers.IO) {
                        previous?.join()
                        runCatching { ctx.saveMark(item.uri, mark) }
                    }
            }
            val observer =
                androidx.lifecycle.LifecycleEventObserver { _, e ->
                    if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) persist()
                }
            owner.lifecycle.addObserver(observer)
            onDispose {
                owner.lifecycle.removeObserver(observer)
                persist()
            }
        }
    }
    return state.value
}
