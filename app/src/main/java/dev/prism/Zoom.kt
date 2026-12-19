package dev.prism

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlin.math.*
import kotlinx.coroutines.*

data class ZoomFrame(val scale: Float = 1f, val pan: Offset = Offset.Zero) {
    fun focus(
        center: Offset,
        anchor: Offset,
        factor: Float,
        motion: Offset = Offset.Zero,
    ): ZoomFrame {
        val next = (scale * factor).coerceIn(1f, 8f)
        // Hold the source pixel under the previous centroid at the new centroid.
        return ZoomFrame(next, pan + motion + (pan + center - anchor) * (next / scale - 1f))
    }

    fun constrained(view: IntSize, aspect: Float, elastic: Float = 0f): ZoomFrame {
        if (scale <= 1f || view.width == 0 || view.height == 0) return ZoomFrame()
        val ratio = if (aspect > 0f) aspect else view.width.toFloat() / view.height
        val w = min(view.width.toFloat(), view.height * ratio)
        val h = min(view.height.toFloat(), view.width / ratio)
        fun axis(value: Float, bound: Float): Float {
            val limit = max(0f, bound / 2)
            val pinned = value.coerceIn(-limit, limit)
            return pinned + ((value - pinned) * .36f).coerceIn(-elastic, elastic)
        }
        return copy(
            pan = Offset(axis(pan.x, w * scale - view.width), axis(pan.y, h * scale - view.height))
        )
    }
}

@Composable
fun ZoomPhoto(
    i: Item,
    active: Boolean,
    loader: ImageLoader,
    tap: () -> Unit,
    zoom: (Boolean) -> Unit,
    drag: (Float) -> Unit,
    down: () -> Unit,
    up: () -> Unit,
    onFailure: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val low = remember {
        ctx.getSystemService(android.app.ActivityManager::class.java).let {
            it.isLowRamDevice || it.memoryClass < 192
        }
    }
    // One bounded decode for the page, never keyed by pinch scale or pan.
    val request =
        remember(i.uri, low) {
            val edge = if (low) 1536 else 2560
            ImageRequest.Builder(ctx)
                .data(i.id)
                .size(edge, edge)
                .scale(coil.size.Scale.FIT)
                .precision(coil.size.Precision.EXACT)
                .build()
        }
    var view by remember { mutableStateOf(IntSize.Zero) }
    var aspect by remember { mutableFloatStateOf(0f) }
    var frame by remember { mutableStateOf(ZoomFrame()) }
    val magnified by remember { derivedStateOf { frame.scale > 1f } }
    val reduced = LocalReduce.current
    val scope = rememberCoroutineScope()
    var motion by remember { mutableStateOf<Job?>(null) }
    val onTap by rememberUpdatedState(tap)
    val onZoom by rememberUpdatedState(zoom)
    val onDrag by rememberUpdatedState(drag)
    val onDown by rememberUpdatedState(down)
    val onUp by rememberUpdatedState(up)
    LaunchedEffect(active, view, aspect) {
        if (!active) {
            motion?.cancel()
            frame = ZoomFrame()
        } else frame = frame.constrained(view, aspect)
    }
    fun settle(target: ZoomFrame) {
        motion?.cancel()
        val start = frame
        onZoom(start.scale > 1f || target.scale > 1f)
        motion =
            scope.launch {
                if (!reduced && start != target)
                    animate(0f, 1f, animationSpec = spring(.9f, 420f)) { value, _ ->
                        val t = value.coerceIn(0f, 1f)
                        frame =
                            ZoomFrame(
                                start.scale + (target.scale - start.scale) * t,
                                start.pan + (target.pan - start.pan) * t,
                            )
                    }
                frame = target
                onZoom(target.scale > 1f)
            }
    }
    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .onSizeChanged { view = it }
            .semantics { stateDescription = if (magnified) "Zoomed" else "Fit" }
            .pointerInput(active, reduced) {
                if (active)
                    detectTapGestures(
                        onTap = { onTap() },
                        onDoubleTap = { point ->
                            val target =
                                if (frame.scale > 1f) ZoomFrame()
                                else
                                    frame
                                        .focus(size.center.toOffset(), point, 2.5f)
                                        .constrained(size, aspect)
                            settle(target)
                        },
                    )
            }
            .pointerInput(active, reduced) {
                if (!active) return@pointerInput
                val threshold = 72.dp.toPx()
                val elastic = 44.dp.toPx()
                awaitEachGesture {
                    val first = awaitFirstDown(false)
                    motion?.cancel()
                    onZoom(frame.scale > 1f)
                    val tracker = VelocityTracker()
                    tracker.addPosition(first.uptimeMillis, first.position)
                    var multi = false
                    var transformed = false
                    var vertical = false
                    var distance = 0f
                    do {
                        val e = awaitPointerEvent()
                        val p = e.changes.first()
                        val count = e.changes.count { it.pressed }
                        if (count >= 2 && !multi) {
                            multi = true
                            vertical = false
                            onDrag(0f)
                            onZoom(true)
                            tracker.resetTracking()
                        }
                        if (count == 0) {
                            if (transformed || multi || vertical) e.changes.forEach { it.consume() }
                            break
                        }
                        val delta = p.position - first.position
                        if (!multi && !transformed && !vertical) {
                            if (delta.getDistance() <= viewConfiguration.touchSlop) continue
                            if (frame.scale <= 1f) {
                                if (abs(delta.x) >= abs(delta.y)) return@awaitEachGesture
                                vertical = true
                            }
                        }
                        if (vertical) {
                            distance = delta.y
                            onDrag(max(0f, distance))
                        } else {
                            transformed = true
                            if (count == 1) tracker.addPosition(p.uptimeMillis, p.position)
                            val point = e.calculateCentroid(useCurrent = false)
                            if (point.isSpecified) {
                                frame =
                                    frame
                                        .focus(
                                            size.center.toOffset(),
                                            point,
                                            e.calculateZoom(),
                                            e.calculatePan(),
                                        )
                                        .constrained(size, aspect, elastic)
                            }
                        }
                        e.changes.forEach { it.consume() }
                    } while (true)
                    if (vertical) {
                        when {
                            distance > threshold -> onDown()
                            distance < -threshold -> {
                                onDrag(0f)
                                onUp()
                            }
                            else -> onDrag(0f)
                        }
                    } else if (transformed || multi) {
                        val v = tracker.calculateVelocity()
                        val velocity = Offset(v.x, v.y)
                        val end =
                            frame.copy(
                                pan = frame.pan + if (reduced) Offset.Zero else velocity * .13f
                            )
                        settle(end.constrained(size, aspect))
                    }
                }
            }
    ) {
        AsyncImage(
            request,
            i.name,
            loader,
            Modifier.fillMaxSize().graphicsLayer {
                val transform = frame
                scaleX = transform.scale
                scaleY = transform.scale
                translationX = transform.pan.x
                translationY = transform.pan.y
            },
            contentScale = ContentScale.Fit,
            onError = { onFailure() },
            onSuccess = {
                val image = it.result.drawable
                if (image.intrinsicHeight > 0)
                    aspect = image.intrinsicWidth.toFloat() / image.intrinsicHeight
            },
        )
    }
}
