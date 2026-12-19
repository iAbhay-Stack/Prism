package dev.prism

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.*
import androidx.compose.ui.input.pointer.*
import kotlin.math.*
import kotlinx.coroutines.*

fun returnDuration(index: Int, visible: Int) =
    (225 + 55 * ln(1f + index.toFloat() / visible.coerceAtLeast(1))).roundToInt().coerceAtMost(460)

// Nearby targets use native pixel scrolling. For a distant target keep one
// outgoing viewport in a render layer while composing only the destination.
class ReturnToTop(private val grid: LazyGridState, private val scope: CoroutineScope) {
    private var job: Job? = null
    private var capture by mutableStateOf<CompletableDeferred<Unit>?>(null)
    private var progress by mutableFloatStateOf(1f)
    private var initial = 0

    fun header(distance: Int): Int =
        if (progress == 1f) grid.headerOffset()
        else (min(initial, distance) * (1 - progress)).roundToInt()

    fun cancel() {
        job?.cancel()
    }

    fun start(reduced: Boolean) {
        if (job?.isActive == true || !grid.canScrollBackward) return
        job =
            scope.launch {
                grid.stopScroll()
                val index = grid.firstVisibleItemIndex
                val visible = grid.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                val duration = returnDuration(index, visible)
                if (reduced) {
                    grid.scrollToItem(0)
                    return@launch
                }
                if (index == 0) {
                    grid.animateScrollBy(
                        -grid.firstVisibleItemScrollOffset.toFloat(),
                        tween(duration, easing = FastOutSlowInEasing),
                    )
                    return@launch
                }
                if (index < visible) {
                    grid.animateScrollToItem(0)
                    return@launch
                }
                val ready = CompletableDeferred<Unit>()
                initial = grid.headerOffset()
                try {
                    capture = ready
                    if (withTimeoutOrNull(100) { ready.await() } == null) {
                        grid.scrollToItem(0)
                        return@launch
                    }
                    progress = 0f
                    grid.scrollToItem(0)
                    animate(
                        0f,
                        1f,
                        animationSpec = tween(duration, easing = FastOutSlowInEasing),
                    ) { v, _ ->
                        progress = v
                    }
                } finally {
                    progress = 1f
                    capture = null
                }
            }
    }

    fun Modifier.returnMotion(): Modifier {
        return this.pointerInput(this@ReturnToTop) {
                awaitEachGesture {
                    val down = awaitFirstDown(false, PointerEventPass.Initial)
                    if (job?.isActive == true) {
                        cancel()
                        down.consume()
                    }
                }
            }
            .drawWithCache {
                // Observe capture during drawing only. The cache releases this
                // transient viewport when the job ends or the modifier detaches.
                val ready = capture
                val layer = if (ready != null) obtainGraphicsLayer() else null
                onDrawWithContent {
                    if (layer == null || ready == null) drawContent()
                    else if (!ready.isCompleted) {
                        layer.record { this@onDrawWithContent.drawContent() }
                        drawLayer(layer)
                        ready.complete(Unit)
                    } else {
                        val offset = progress * size.height
                        clipRect {
                            translate(top = offset - size.height) {
                                this@onDrawWithContent.drawContent()
                            }
                            translate(top = offset) { drawLayer(layer) }
                        }
                    }
                }
            }
    }
}
