package dev.prism

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun pdfLeft(left: Float, x: Float, ratio: Float, dx: Float, width: Float, scale: Float) =
    ((left + x) * ratio - x - dx).coerceIn(0f, width * (scale - 1f))

internal fun pdfTiles(
    page: Int,
    width: Int,
    height: Int,
    left: Int,
    top: Int,
    w: Int,
    h: Int,
): List<PdfRegion> {
    return tileRegions(page, width, tileBounds(width, height, left, top, w, h))
}

private fun tileBounds(width: Int, height: Int, left: Int, top: Int, w: Int, h: Int): IntRect {
    if (top >= height || top + h <= 0 || left >= width || left + w <= 0) return IntRect.Zero
    return IntRect(
        max(0, left) / TILE,
        max(0, top) / TILE,
        min(width - 1, left + w - 1) / TILE + 1,
        min(height - 1, top + h - 1) / TILE + 1,
    )
}

private fun tileRegions(page: Int, width: Int, rect: IntRect) = buildList {
    for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
        if (size == 12) return@buildList
        add(PdfRegion(page, width, x * TILE, y * TILE, true))
    }
}

internal const val MAX_PAGE_HEIGHT = 32000

@Composable
private fun PdfPage(
    book: PdfBook,
    page: Int,
    list: LazyListState,
    width: Int,
    scaled: Int,
    left: () -> Float,
) {
    var failure by remember(book, page) { mutableStateOf(false) }
    val aspect by
        produceState(book.knownAspect(page) ?: 1.414f, book, page) {
            try {
                value = book.aspect(page)
            } catch (e: Exception) {
                ensureActive()
                failure = true
            }
        }
    val height = (scaled * aspect).roundToInt().coerceIn(1, MAX_PAGE_HEIGHT)
    val base by
        produceState<ImageBitmap?>(null, book, page, width) {
            try {
                value = book.render(PdfRegion(page, width.coerceAtMost(1440))).asImageBitmap()
            } catch (e: Exception) {
                ensureActive()
                failure = true
            }
        }
    val offset by rememberUpdatedState(left)
    Box(
        Modifier.fillMaxWidth()
            .height(with(LocalDensity.current) { height.toDp() })
            .clipToBounds()
            .background(Color.White)
            .semantics {
                contentDescription = "Page ${page+1}"
                stateDescription =
                    when {
                        failure -> "Unavailable"
                        base == null -> "Loading"
                        else -> "Ready"
                    }
            }
    ) {
        val preview = base
        if (preview != null)
            Canvas(Modifier.matchParentSize()) {
                drawImage(
                    preview,
                    dstOffset = IntOffset(-offset().roundToInt(), 0),
                    dstSize = IntSize(scaled, height),
                )
            }
        if (failure)
            Text("Page unavailable", Modifier.align(Alignment.Center), color = Color.DarkGray)
        if (!failure && (scaled > width || scaled * aspect > 1440 || scaled > 1440)) {
            val bounds by
                remember(page, scaled, height, list) {
                    derivedStateOf {
                        val info = list.layoutInfo
                        val cell = info.visibleItemsInfo.firstOrNull { it.index == page }
                        if (cell == null) IntRect.Zero
                        else
                            tileBounds(
                                scaled,
                                height,
                                offset().toInt(),
                                info.viewportStartOffset - cell.offset,
                                width,
                                info.viewportSize.height,
                            )
                    }
                }
            // Scrolling across pixels within a tile keeps the same region objects and jobs.
            val regions = remember(page, scaled, bounds) { tileRegions(page, scaled, bounds) }
            for (region in regions) key(region) {
                val tile by
                    produceState<ImageBitmap?>(null, book, region) {
                        delay(110)
                        try {
                            value = book.render(region).asImageBitmap()
                        } catch (e: Exception) {
                            ensureActive()
                        }
                    }
                tile?.let { image ->
                    Canvas(Modifier.matchParentSize()) {
                        drawImage(
                            image,
                            Offset(region.x - offset().roundToInt().toFloat(), region.y.toFloat()),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PdfReader(item: Item, vm: Library, close: () -> Unit, readOnly: Boolean = false) {
    val ctx = LocalContext.current.applicationContext
    val (book, error) = rememberPdf(ctx, item, vm)
    val layer = rememberGraphicsLayer()
    val memos by vm.memos.collectAsStateWithLifecycle()
    var visible by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var horizontal by remember { mutableFloatStateOf(0f) }
    var motion by remember { mutableStateOf<Job?>(null) }
    val reduced = LocalReduce.current
    BackHandler(onBack = close)
    SystemChrome(!visible)
    Surface(Modifier.fillMaxSize(), color = palette.background) {
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        ) {
            val width = constraints.maxWidth.coerceAtLeast(1)
            val sample = LocalQuality.current != 2
            val top = headerSpace()
            val bottom =
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 60.dp
            var jumping by remember { mutableStateOf(false) }
            if (book == null) {
                if (error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                else Text(error, Modifier.align(Alignment.Center).padding(32.dp))
            } else
                key(book, width) {
                    var touches by remember { mutableIntStateOf(0) }
                    val list = remember {
                        LazyListState(
                            book.mark.index,
                            (book.mark.units * width * scale)
                                .roundToInt()
                                .coerceIn(0, MAX_PAGE_HEIGHT),
                        )
                    }
                    LaunchedEffect(width) {
                        horizontal = horizontal.coerceIn(0f, width * (scale - 1f))
                        snapshotFlow {
                                ReadingMark(
                                    list.firstVisibleItemIndex,
                                    list.firstVisibleItemScrollOffset / (width * scale),
                                )
                            }
                            .collect { book.mark = it }
                    }
                    DisposableEffect(width) { onDispose { motion?.cancel() } }
                    fun change(next: Float, point: Offset, pan: Offset) {
                        val z = next.coerceIn(1f, 5f)
                        val ratio = z / scale
                        val info = list.layoutInfo
                        val y = point.y + info.viewportStartOffset
                        val cell =
                            info.visibleItemsInfo.lastOrNull { it.offset <= y }
                                ?: info.visibleItemsInfo.firstOrNull()
                        horizontal = pdfLeft(horizontal, point.x, ratio, pan.x, width.toFloat(), z)
                        scale = z
                        if (cell != null)
                            list.requestScrollToItem(
                                cell.index,
                                ((y - cell.offset) * ratio - y - pan.y).roundToInt(),
                            )
                    }
                    val scaled = (width * scale).roundToInt()
                    LazyColumn(
                        Modifier.fillMaxSize()
                            .then(if (sample) Modifier.recordScene(layer) else Modifier)
                            .semantics {
                                stateDescription = if (scale > 1f) "Zoomed PDF" else "Fit to width"
                            }
                            .pointerInput(book, width, reduced) {
                                detectTapGestures(
                                    onTap = { visible = !visible },
                                    onDoubleTap = { point ->
                                        motion?.cancel()
                                        val start = scale
                                        val end = if (start > 1f) 1f else 2.25f
                                        motion =
                                            scope.launch {
                                                if (reduced) change(end, point, Offset.Zero)
                                                else
                                                    animate(
                                                        start,
                                                        end,
                                                        animationSpec =
                                                            tween(240, easing = FastOutSlowInEasing),
                                                    ) { v, _ ->
                                                        change(v, point, Offset.Zero)
                                                    }
                                            }
                                    },
                                )
                            }
                            .pointerInput(book, width) {
                                awaitEachGesture {
                                    val first = awaitFirstDown(false, PointerEventPass.Initial)
                                    touches++
                                    motion?.cancel()
                                    var captured = false
                                    while (true) {
                                        val e = awaitPointerEvent(PointerEventPass.Initial)
                                        val count = e.changes.count { it.pressed }
                                        if (count == 0) {
                                            if (captured) e.changes.forEach { it.consume() }
                                            break
                                        }
                                        val movement = e.changes.first().position - first.position
                                        if (
                                            count >= 2 ||
                                                scale > 1f &&
                                                    abs(movement.x) > viewConfiguration.touchSlop &&
                                                    abs(movement.x) > abs(movement.y)
                                        )
                                            captured = true
                                        if (captured) {
                                            val point = e.calculateCentroid(false)
                                            if (point.isSpecified) {
                                                val pan = e.calculatePan()
                                                if (count > 1)
                                                    change(scale * e.calculateZoom(), point, pan)
                                                else {
                                                    horizontal =
                                                        (horizontal - pan.x).coerceIn(
                                                            0f,
                                                            width * (scale - 1),
                                                        )
                                                    list.dispatchRawDelta(-pan.y)
                                                }
                                            }
                                            e.changes.forEach { it.consume() }
                                        }
                                    }
                                }
                            },
                        state = list,
                        contentPadding = PaddingValues(top = top, bottom = bottom),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        items(book.count, key = { it }) { n ->
                            PdfPage(book, n, list, width, scaled) { horizontal }
                        }
                    }
                    if (visible && panel.isEmpty() && !jumping)
                        PdfScroll(
                            list,
                            book.count,
                            if (sample) layer else null,
                            top,
                            bottom,
                            touches,
                            { motion?.cancel() },
                            { jumping = true },
                        )
                    if (jumping) {
                        var page by remember { mutableStateOf("") }
                        val dest = page.toIntOrNull() ?: 0
                        Sheet("Jump to page", { jumping = false }) {
                            OutlinedTextField(
                                page,
                                { page = it.filter(Char::isDigit).take(8) },
                                singleLine = true,
                                label = { Text("Page 1–${book.count}") },
                                keyboardOptions =
                                    KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton({ jumping = false }) { Text("Cancel") }
                                TextButton(
                                    {
                                        jumping = false
                                        motion?.cancel()
                                        scope.launch { list.scrollToItem(dest - 1) }
                                    },
                                    enabled = dest in 1..book.count,
                                ) {
                                    Text("Go")
                                }
                            }
                        }
                    }
                }
            CompositionLocalProvider(LocalScene provides if (sample) layer else null) {
                AnimatedVisibility(
                    visible && !jumping,
                    Modifier.align(Alignment.TopCenter),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Pane(
                        Modifier.statusBarsPadding()
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Tool("Back", Icons.Default.KeyboardArrowDown, action = close)
                            Text(
                                item.name,
                                Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!readOnly) Tool("Share", Icons.Default.Share) { panel = "Share" }
                            if (!readOnly) Tool("More", Icons.Default.MoreVert) { panel = "More" }
                        }
                    }
                }
                if (!readOnly)
                    Detail(
                        item,
                        vm,
                        memos[item.uri] ?: Memo(item.uri),
                        panel,
                        { panel = it },
                        close,
                    )
            }
        }
    }
}
