package dev.prism

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

fun LazyGridState.headerOffset(): Int {
    val first = layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0
    return if (first.index == 0) -first.offset.y else Int.MAX_VALUE
}

@Composable
fun headerSpace() =
    WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() +
        maxOf(64.dp, with(LocalDensity.current) { (48.dp * fontScale.coerceIn(1f, 1.35f)) + 14.dp })

@Composable
fun CollapsingHeader(
    title: String,
    offset: () -> Int,
    back: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    val distance = with(LocalDensity.current) { 60.dp.toPx() }
    // Read the offset in a layer so scrolling doesn't remeasure the title or shader.
    val readOffset by rememberUpdatedState(offset)
    val collapse by
        remember(distance) { derivedStateOf { (readOffset() / distance).coerceIn(0f, 1f) } }
    val compact by remember(distance) { derivedStateOf { collapse > .5f } }
    val dark = palette.background.luminance() < .5f
    val titleScale = LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.safeDrawing)
                .background(if (dark) Color.Black.copy(.74f) else Color.White.copy(.8f))
        )
        Row(
            Modifier.windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
                )
                .padding(start = 14.dp, end = 14.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back != null) Pane { back() }
            BoxWithConstraints(
                Modifier.weight(1f).semantics {
                    stateDescription = if (compact) "Collapsed" else "Expanded"
                },
                contentAlignment = Alignment.CenterStart,
            ) {
                val average = if (title == "Recycle Bin") 5.45f else title.length * .57f
                val size =
                    minOf(34.dp * titleScale, (maxWidth - 14.dp) / average).coerceAtLeast(18.dp)
                val scale = (18.dp * titleScale / size).coerceAtMost(1f)
                Pane(Modifier.graphicsLayer { alpha = collapse }) {
                    Text(
                        title,
                        Modifier.padding(horizontal = 16.dp, vertical = 11.dp)
                            .clearAndSetSemantics {}
                            .graphicsLayer { alpha = 0f },
                        fontWeight = FontWeight.Bold,
                        fontSize = with(LocalDensity.current) { (size * scale).toSp() },
                        maxLines = 1,
                    )
                }
                Text(
                    title,
                    Modifier.graphicsLayer {
                            transformOrigin = TransformOrigin(0f, .5f)
                            scaleX = 1 - (1 - scale) * collapse
                            scaleY = scaleX
                            translationX = (16.dp - 6.dp * scale).toPx() * collapse
                        }
                        .padding(start = 6.dp),
                    fontWeight = FontWeight.Bold,
                    fontSize = with(LocalDensity.current) { size.toSp() },
                    letterSpacing = (-.6f).sp,
                    maxLines = 1,
                )
            }
            Pane { Row(content = actions) }
        }
    }
}

@Composable
fun BoxScope.PhotoCheck(item: Item, checked: Boolean, toggle: () -> Unit) {
    Box(
        Modifier.align(Alignment.BottomEnd)
            .size(48.dp)
            .semantics { contentDescription = "Select " + item.name }
            .toggleable(checked, role = Role.Checkbox) { toggle() }
            .padding(6.dp),
        contentAlignment = Alignment.BottomEnd,
    ) {
        SelectionCircle(checked)
    }
}

@Composable
fun SelectionCircle(checked: Boolean) {
    val focus by
        animateFloatAsState(
            if (checked) 1f else .9f,
            if (LocalReduce.current) snap() else spring(.68f, 540f),
            label = "Check",
        )
    Box(
        Modifier.size(22.dp)
            .graphicsLayer {
                scaleX = focus
                scaleY = focus
            }
            .background(if (checked) Color(0xff087bf5) else Color.Black.copy(.32f), CircleShape)
            .border(1.6.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(Icons.Default.Check, null, Modifier.size(16.dp), Color.White)
    }
}

@Composable
fun SelectionBar(
    count: Int,
    all: Boolean,
    cancel: () -> Unit,
    selectAll: () -> Unit,
    share: () -> Unit,
    favorite: () -> Unit,
    album: () -> Unit,
    trash: () -> Unit,
    containsFolder: Boolean = false,
    mediaOnly: Boolean = true,
    move: () -> Unit,
    copy: () -> Unit,
    more: (Rect) -> Unit,
) {
    Pane(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().background(palette.surface.copy(.40f))) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tool("Cancel selection", Icons.Default.Close, action = cancel)
                Text("$count selected", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                if (count > 0 && !containsFolder && mediaOnly)
                    Tool("Add to album", Icons.Default.AddCircle, action = album)
                TextButton(selectAll) { Text(if (all) "Deselect all" else "Select all") }
                Spacer(Modifier.width(6.dp))
            }
            if (count > 0)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Tool(
                        if (containsFolder) "Share as ZIP" else "Share selected",
                        Icons.Default.Share,
                        action = share,
                    )
                    Tool("Move", Icons.AutoMirrored.Filled.ArrowForward, action = move)
                    Tool("Copy", CopyMark, action = copy)
                    Tool("Favorite selected", Icons.Default.Favorite, action = favorite)
                    Tool("Delete", Icons.Default.Delete, palette.error, trash)
                    var anchor by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    Box(Modifier.onPlaced { anchor = it }) {
                        Tool("More options", Icons.Default.MoreVert) {
                            anchor?.takeIf { it.isAttached }?.let { more(it.boundsInRoot()) }
                        }
                    }
                }
        }
    }
}

private val CopyMark by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder("Copy", 24.dp, 24.dp, 24f, 24f)
        .apply {
            addPath(
                androidx.compose.ui.graphics.vector
                    .PathParser()
                    .parsePathString("M7 7 H21 V22 H7 Z M3 2 H16 V4 H5 V17 H3 Z M9 9 V20 H19 V9 Z")
                    .toNodes(),
                pathFillType = PathFillType.EvenOdd,
                fill = SolidColor(Color.Black),
            )
        }
        .build()
}
