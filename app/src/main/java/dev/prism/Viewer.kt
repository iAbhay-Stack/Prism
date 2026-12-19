package dev.prism

import androidx.activity.compose.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.view.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.*

val Item.image
    get() = type.startsWith("image/")
val Item.movie
    get() = type.startsWith("video/") || type.startsWith("audio/")
val Item.visual
    get() = image || type.startsWith("video/")

@Composable
fun SystemChrome(hidden: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(hidden, window) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        val bars = WindowInsetsCompat.Type.systemBars()
        val status = c.isAppearanceLightStatusBars
        val nav = c.isAppearanceLightNavigationBars
        val behavior = c.systemBarsBehavior
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.isAppearanceLightStatusBars = false
        c.isAppearanceLightNavigationBars = false
        if (hidden) c.hide(bars) else c.show(bars)
        onDispose {
            c.show(bars)
            c.isAppearanceLightStatusBars = status
            c.isAppearanceLightNavigationBars = nav
            c.systemBarsBehavior = behavior
        }
    }
}

// Freeze the filtered order at launch. A provider refresh can remove the
// original page before Android delivers the result of a trash request.
internal data class ViewerOrder(
    val first: Item,
    val items: List<Item>,
    val advanced: Boolean = false,
) {
    fun afterRemoval(removed: List<Item>): ViewerOrder? {
        val keys = removed.mapTo(hashSetOf()) { it.location.ifBlank { it.uri } }
        val index = items.indexOfFirst { it.location.ifBlank { it.uri } in keys }
        if (index < 0) return this
        val remaining = items.filterNot { it.location.ifBlank { it.uri } in keys }
        if (remaining.isEmpty()) return null
        return ViewerOrder(remaining[index.coerceAtMost(remaining.lastIndex)], remaining, true)
    }

    companion object {
        fun start(first: Item, source: List<Item>): ViewerOrder {
            val visual =
                if (first.visual) source.filter { it.visual }.takeIf { first in it } else null
            return ViewerOrder(first, visual ?: listOf(first))
        }
    }
}

@Composable
internal fun Viewer(
    order: ViewerOrder,
    controls: MutableState<Boolean>,
    vm: Library,
    loader: ImageLoader,
    origin: Rect?,
    playback: PlaybackRequest,
    selecting: Boolean,
    close: () -> Unit,
) {
    val first = order.first
    if (first.pdf) {
        PdfReader(first, vm, close)
        return
    }
    val pages = order.items
    val startIndex = remember(pages, first) { pages.indexOf(first).coerceAtLeast(0) }
    val pager = rememberPagerState(startIndex) { pages.size }
    val item = pages[pager.currentPage.coerceIn(pages.indices)]
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val reduced = LocalReduce.current
    val open = remember { Animatable(if (reduced || first.movie && !order.advanced) 1f else 0f) }
    var expanded by controls
    var sheet by remember(item.uri) { mutableStateOf("") }
    var drag by remember { mutableFloatStateOf(0f) }
    var zoomed by remember { mutableStateOf(false) }
    val active = rememberUpdatedState(item)
    LaunchedEffect(item.uri) {
        zoomed = false
        drag = 0f
    }
    LaunchedEffect(Unit) {
        open.animateTo(1f, if (order.advanced) tween(150) else spring(.86f, 420f))
    }
    fun dismiss() {
        scope.launch {
            if (!reduced && !active.value.movie) open.animateTo(0f, tween(175))
            close()
        }
    }
    BackHandler { dismiss() }
    SystemChrome(!expanded)
    val sample = LocalQuality.current != 2 && item.image
    MaterialTheme(
        colorScheme =
            darkColorScheme(
                primary = Color(0xff90caff),
                surface = Color(0xff171920),
                background = Color.Black,
            )
    ) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        val f = 1f - open.value
                        val bounds = origin.takeIf { item == first }
                        alpha = open.value
                        scaleX =
                            if (order.advanced) 1f
                            else 1f - f * (1f - (bounds?.width?.div(size.width) ?: .8f))
                        scaleY =
                            if (order.advanced) 1f
                            else 1f - f * (1f - (bounds?.height?.div(size.height) ?: .8f))
                        translationX = f * ((bounds?.center?.x ?: size.width / 2) - size.width / 2)
                        translationY =
                            f * ((bounds?.center?.y ?: size.height / 2) - size.height / 2) + drag
                    }
                    .background(Color.Black)
            ) {
                HorizontalPager(
                    pager,
                    Modifier.fillMaxSize()
                        .then(if (sample) Modifier.recordScene(layer) else Modifier),
                    userScrollEnabled = !zoomed,
                    key = { pages[it].uri },
                ) { page ->
                    val i = pages[page]
                    when {
                        i.image ->
                            ZoomPhoto(
                                i,
                                page == pager.currentPage,
                                loader,
                                { expanded = !expanded },
                                { zoomed = it },
                                { drag = it },
                                { dismiss() },
                                { sheet = "Information" },
                            )
                        i.movie && page == pager.currentPage ->
                            Player(
                                i,
                                expanded,
                                sheet.isNotBlank(),
                                { expanded = it },
                                { sheet = "Speed" },
                                { sheet = "" },
                                sheet == "Speed",
                                { dismiss() },
                                vm,
                                playback,
                            )
                        i.movie -> AsyncImage(i.id, i.name, loader, Modifier.fillMaxSize())
                        else ->
                            Box(
                                Modifier.fillMaxSize()
                                    .safeDrawingPadding()
                                    .padding(top = 74.dp, bottom = 76.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                FilePreview(i)
                            }
                    }
                }
                CompositionLocalProvider(LocalScene provides if (sample) layer else null) {
                    val memos by vm.memos.collectAsStateWithLifecycle()
                    val memo = memos[item.uri] ?: Memo(item.uri)
                    val busy by vm.busy.collectAsStateWithLifecycle()
                    val visible = expanded && sheet.isEmpty()
                    AnimatedVisibility(
                        visible,
                        modifier = Modifier.align(Alignment.TopCenter),
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Black.copy(.55f), Color.Transparent)
                                    )
                                )
                                .safeDrawingPadding()
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Pane { Tool("Back", Icons.Default.KeyboardArrowDown) { dismiss() } }
                                val date =
                                    remember(item) {
                                        Instant.ofEpochMilli(item.time)
                                            .atZone(ZoneId.systemDefault())
                                    }
                                Column(
                                    Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        if (item.time > 0)
                                            date.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
                                        else "Details",
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        if (item.time > 0)
                                            date.format(DateTimeFormatter.ofPattern("HH:mm"))
                                        else item.type,
                                        fontSize = 13.sp,
                                    )
                                }
                                Pane { Tool("More", Icons.Default.MoreVert) { sheet = "More" } }
                            }
                            if (busy)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OperationProgress(vm, Modifier.weight(1f))
                                    Tool("Cancel", Icons.Default.Close) { vm.cancel() }
                                }
                        }
                    }
                    AnimatedVisibility(
                        visible,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        Column(
                            Modifier.navigationBarsPadding().padding(bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (pages.size > 1 && item.image)
                                Filmstrip(pages, pager, loader, scope, playback, selecting)
                            Pane(Modifier.widthIn(max = 370.dp).fillMaxWidth(.85f)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(4.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    Tool("Share", Icons.Default.Share) { sheet = "Share" }
                                    Tool(
                                        "Favorite",
                                        if (memo.favorite) Icons.Default.Favorite
                                        else Icons.Default.FavoriteBorder,
                                        if (memo.favorite) Color(0xffff6379) else Color.White,
                                    ) {
                                        vm.runIO {
                                            vm.notes.save(memo.copy(favorite = !memo.favorite))
                                        }
                                    }
                                    Tool("Information", Icons.Default.Info) {
                                        sheet = "Information"
                                    }
                                    if (item.image)
                                        Tool("Edit", Icons.Default.Edit) { sheet = "Edit" }
                                    if (
                                        item.id.authority != "media" ||
                                            android.os.Build.VERSION.SDK_INT >= 30
                                    )
                                        Tool("Delete", Icons.Default.Delete) { sheet = "Trash" }
                                }
                            }
                        }
                    }
                    key(item.uri) { Detail(item, vm, memo, sheet, { sheet = it }, close) }
                }
            }
        }
    }
}

@Composable
private fun Filmstrip(
    items: List<Item>,
    pager: PagerState,
    loader: ImageLoader,
    scope: CoroutineScope,
    playback: PlaybackRequest,
    selecting: Boolean,
) {
    val state = rememberLazyListState(pager.currentPage.coerceIn(items.indices))
    LaunchedEffect(pager.currentPage) {
        if (abs(state.firstVisibleItemIndex - pager.currentPage) > 15)
            state.scrollToItem(pager.currentPage)
        else state.animateScrollToItem(pager.currentPage)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        LazyRow(
            Modifier.fillMaxWidth(),
            state,
            contentPadding =
                PaddingValues(horizontal = ((maxWidth - 44.dp) / 2).coerceAtLeast(0.dp)),
        ) {
            items(items.size, key = { items[it].uri }) { n ->
                val selected = pager.currentPage == n
                val scale by animateFloatAsState(if (selected) 1f else .82f, label = "focus")
                AsyncImage(
                    remember(items[n].uri) { items[n].id },
                    "View item " + (n + 1),
                    loader,
                    Modifier.width(44.dp)
                        .height(52.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .clip(RoundedCornerShape(8.dp))
                        .then(
                            if (selected)
                                Modifier.border(2.dp, Color.White, RoundedCornerShape(8.dp))
                            else Modifier
                        )
                        .clickable {
                            val target = items[n]
                            playback.request(target, selecting)
                            scope.launch {
                                try {
                                    pager.animateScrollToPage(n)
                                } finally {
                                    if (pager.currentPage != n) playback.take(target)
                                }
                            }
                        },
                    contentScale = ContentScale.Crop,
                )
            }
        }
    }
}
