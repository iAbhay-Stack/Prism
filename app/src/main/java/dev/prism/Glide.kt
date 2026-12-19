package dev.prism

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import kotlin.math.*
import kotlinx.coroutines.*

// Clip the motion segment against both axes. Checking just the sampled end points
// loses cells during fast swipes, especially on five-column grids.
fun crosses(a: Offset, b: Offset, box: Rect): Boolean {
    var low = 0f
    var high = 1f
    fun clip(start: Float, delta: Float, min: Float, max: Float): Boolean {
        if (delta == 0f) return start in min..max
        val u = (min - start) / delta
        val v = (max - start) / delta
        low = maxOf(low, minOf(u, v))
        high = minOf(high, maxOf(u, v))
        return low <= high
    }
    return clip(a.x, b.x - a.x, box.left, box.right) && clip(a.y, b.y - a.y, box.top, box.bottom)
}

fun edgeSpeed(y: Float, top: Float, bottom: Float, zone: Float): Float {
    if (bottom <= top) return 0f
    val reach = minOf(zone, (bottom - top) / 2f)
    val depth =
        when {
            y < top + reach -> (y - top - reach) / reach
            y > bottom - reach -> (y - bottom + reach) / reach
            else -> 0f
        }.coerceIn(-1f, 1f)
    return depth * abs(depth)
}

// Integrate velocity against display-frame time, clamping pauses after a stall.
internal fun edgeDistance(fraction: Float, speed: Float, elapsedNanos: Long) =
    fraction * speed * (elapsedNanos / 1e9f).coerceIn(0f, .04f)

private inline fun LazyGridState.hits(a: Offset, b: Offset, hit: (String) -> Unit) {
    val info = layoutInfo
    for (cell in info.visibleItemsInfo) {
        val id = cell.key as? String ?: continue // group headings have generated keys
        val x = cell.offset.x.toFloat()
        val y = (cell.offset.y - info.viewportStartOffset).toFloat()
        if (crosses(a, b, Rect(x, y, x + cell.size.width, y + cell.size.height))) hit(id)
    }
}

internal class PhotoOrder(val ids: List<String>) {
    val positions =
        HashMap<String, Int>(ids.size).apply { ids.forEachIndexed { n, id -> put(id, n) } }
}

@Composable
internal fun Modifier.glideSelection(
    grid: LazyGridState,
    columns: Int,
    chosen: MutableMap<String, Unit>,
    bottom: () -> Int,
    ordered: PhotoOrder? = null,
    activate: () -> Unit,
): Modifier {
    val activateNow by rememberUpdatedState(activate)
    val bottomNow by rememberUpdatedState(bottom)
    return pointerInput(grid, columns, ordered) {
        val zone = 68.dp.toPx()
        val speed = 960.dp.toPx()
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(false, PointerEventPass.Initial)
                if (down.isConsumed) return@awaitEachGesture
                var start: String? = null
                grid.hits(down.position, down.position) { start = it }
                val id = start ?: return@awaitEachGesture
                // Before timeout, yield to scroll, multi-touch and normal taps.
                val cancelled =
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val changes = awaitPointerEvent(PointerEventPass.Final).changes
                            val single = changes.singleOrNull() ?: break
                            if (
                                !single.pressed ||
                                    single.id != down.id ||
                                    (single.isConsumed &&
                                        single.position != single.previousPosition) ||
                                    (single.position - down.position).getDistance() >
                                        viewConfiguration.touchSlop
                            )
                                break
                        }
                        true
                    }
                if (cancelled != null) return@awaitEachGesture
                val range = ordered?.positions?.get(id)?.let { PhotoRange(ordered.ids, chosen, it) }
                val erase = id in chosen
                fun applyHit(key: String) {
                    if (range != null) {
                        ordered.positions[key]?.let(range::move)
                        return
                    }
                    if (erase) chosen.remove(key) else if (key !in chosen) chosen[key] = Unit
                }
                applyHit(id)
                activateNow()
                var last = down.position
                var scroll: Job? = null
                fun velocity() =
                    edgeSpeed(
                        last.y,
                        grid.layoutInfo.beforeContentPadding.toFloat(),
                        (size.height - bottomNow()).toFloat(),
                        zone,
                    )
                fun updateEdge() {
                    val direction = velocity()
                    if (
                        direction == 0f ||
                            (direction < 0 && !grid.canScrollBackward) ||
                            (direction > 0 && !grid.canScrollForward)
                    ) {
                        scroll?.cancel()
                        scroll = null
                        return
                    }
                    if (scroll?.isActive == true) return
                    scroll = launch {
                        var previous = withFrameNanos { it }
                        while (isActive) {
                            val now = withFrameNanos { it }
                            val dy = edgeDistance(velocity(), speed, now - previous)
                            previous = now
                            if (dy == 0f) break
                            val moved = grid.scrollBy(dy)
                            ensureActive()
                            if (moved == 0f) break
                            grid.hits(
                                if (range == null) last - Offset(0f, moved) else last,
                                last,
                                ::applyHit,
                            )
                        }
                    }
                }
                try {
                    updateEdge()
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val held = e.changes.singleOrNull { it.id == down.id }
                        e.changes.forEach { it.consume() }
                        if (held == null || !held.pressed || e.changes.size != 1) break
                        val next = held.position
                        if (range == null) grid.hits(last, next, ::applyHit)
                        else grid.hits(next, next, ::applyHit)
                        last = next
                        updateEdge()
                    }
                } finally {
                    scroll?.cancel()
                }
            }
        }
    }
}

// Only change the difference between successive ranges. Restore the user's
// original selection when the pointer retreats past an item.
internal class PhotoRange(
    private val ids: List<String>,
    private val chosen: MutableMap<String, Unit>,
    private val anchor: Int,
) {
    private val original = hashSetOf<String>()
    private val erase = ids[anchor] in chosen
    private var end = anchor

    init {
        include(anchor)
    }

    private fun include(n: Int) {
        val id = ids[n]
        if (id in chosen) original.add(id)
        if (erase) chosen.remove(id) else chosen[id] = Unit
    }

    fun move(to: Int) {
        while (end != to) {
            val next = end + if (to > end) 1 else -1
            if (abs(next - anchor) > abs(end - anchor)) include(next)
            else {
                val id = ids[end]
                if (id in original) chosen[id] = Unit else chosen.remove(id)
            }
            end = next
        }
    }
}
