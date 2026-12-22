package dev.prism

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

val LocalQuality = compositionLocalOf { 2 }
val LocalReduce = compositionLocalOf { false }
val LocalScene = compositionLocalOf<GraphicsLayer?> { null }
val palette
    @Composable get() = MaterialTheme.colorScheme
val glassShape = RoundedCornerShape(26.dp)

@RequiresApi(33)
internal fun lens(w: Float, h: Float, r: Float): RenderEffect {
    val shader =
        RuntimeShader(
            """
        uniform shader scene;
        uniform float2 bounds;
        uniform float radius;
        half4 main(float2 p) {
            float2 q=p-bounds*0.5;
            float2 delta=abs(q)-(bounds*0.5-radius);
            float2 outside=max(delta,float2(0.0));
            float d=length(outside)+min(max(delta.x,delta.y),0.0)-radius;
            float2 n=sign(q)*outside/max(length(outside),0.01);
            float edge=smoothstep(-radius*0.8,0.0,d);
            float2 shift=n*edge*edge*min(18.0,radius*0.36);
            half4 c=scene.eval(p-shift);
            if (edge > 0.0) {
                c.r=scene.eval(p-shift*1.14).r;
                c.b=scene.eval(p-shift*0.86).b;
            }
            half lum=dot(c.rgb,half3(0.21,0.72,0.07));
            half shine=half(smoothstep(-3.0,0.0,d)*max(0.0,dot(n,float2(-0.42,-0.91))));
            c.rgb=mix(c.rgb,half3(0.52),abs(lum-0.5)*0.25)+shine*0.32;
            return c;
        }
    """
        )
    shader.setFloatUniform("bounds", w, h)
    shader.setFloatUniform("radius", r)
    return RenderEffect.createRuntimeShaderEffect(shader, "scene")
}

fun Modifier.recordScene(scene: GraphicsLayer) = drawWithContent {
    scene.record { this@drawWithContent.drawContent() }
    drawLayer(scene)
}

// The source layer contains only the siblings below this surface, never its labels or icons.
@Composable
fun Pane(
    modifier: Modifier = Modifier,
    scene: GraphicsLayer? = LocalScene.current,
    round: Int = 32,
    content: @Composable BoxScope.() -> Unit,
) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    var pixels by remember { mutableStateOf(IntSize.Zero) }
    val quality = LocalQuality.current
    val shape = remember(round) { RoundedCornerShape(round.dp) }
    val density = LocalDensity.current
    val effect =
        remember(pixels, quality, scene, round, density) {
            if (
                scene != null &&
                    quality != 2 &&
                    Build.VERSION.SDK_INT >= 31 &&
                    minOf(pixels.width, pixels.height) > 0
            ) {
                val blur = with(density) { (if (quality == 1) 9 else 5).dp.toPx() }
                val base = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)
                if (quality == 1 && Build.VERSION.SDK_INT >= 33)
                    runCatching {
                            RenderEffect.createChainEffect(
                                    lens(
                                        pixels.width.toFloat(),
                                        pixels.height.toFloat(),
                                        minOf(
                                            minOf(pixels.width, pixels.height) / 2f,
                                            with(density) { round.dp.toPx() },
                                        ),
                                    ),
                                    base,
                                )
                                .asComposeRenderEffect()
                        }
                        .getOrElse { base.asComposeRenderEffect() }
                else base.asComposeRenderEffect()
            } else null
        }
    val surface = palette.surface
    Box(
        modifier
            .shadow(
                10.dp,
                shape,
                ambientColor = Color.Black.copy(.22f),
                spotColor = Color.Black.copy(.25f),
            )
            .clip(shape)
            .then(
                if (scene != null && quality != 2 && Build.VERSION.SDK_INT >= 31)
                    Modifier.onGloballyPositioned {
                        origin = it.positionInRoot()
                        pixels = it.size
                    }
                else Modifier
            )
    ) {
        if (effect != null && scene != null)
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer { renderEffect = effect }
                    .drawBehind { translate(-origin.x, -origin.y) { drawLayer(scene) } }
            )
        Box(
            Modifier.matchParentSize()
                .background(surface.copy(if (effect != null) .64f else .87f))
                .background(
                    Brush.linearGradient(
                        listOf(Color.White.copy(.095f), Color.Transparent, Color.White.copy(.04f))
                    )
                )
        )
        content()
        Box(
            Modifier.matchParentSize()
                .border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(.52f),
                            Color.White.copy(.06f),
                            Color.White.copy(.23f),
                        )
                    ),
                    shape,
                )
        )
    }
}

@Composable
fun Tool(
    title: String,
    icon: ImageVector,
    tint: Color = LocalContentColor.current,
    action: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by
        animateFloatAsState(
            if (pressed && !LocalReduce.current) .82f else 1f,
            spring(.58f, 550f),
            label = "pressure",
        )
    IconButton(
        action,
        Modifier.size(48.dp).graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
        interactionSource = interaction,
    ) {
        Icon(icon, title, tint = tint)
    }
}

@Composable
fun Choices(labels: List<String>, selected: String, pick: (String) -> Unit) {
    LazyRow(
        Modifier.clip(CircleShape).background(palette.onSurface.copy(.065f)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(labels) { label ->
            val on = label == selected
            Box(
                Modifier.clip(CircleShape)
                    .background(if (on) palette.surface else Color.Transparent)
                    .selectable(on, role = Role.Tab) { pick(label) }
                    .heightIn(min = 42.dp)
                    .padding(horizontal = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
internal fun dockMovement(tab: Int, reduced: Boolean) =
    animateFloatAsState(
        tab.toFloat(),
        if (reduced) snap() else spring(.76f, 410f),
        label = "destination",
    )

@Composable
fun Dock(tab: Int, movement: State<Float>, pick: (Int) -> Unit) {
    val reduced = LocalReduce.current
    val offset by movement
    Pane(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
            val cell = maxWidth / 5
            Box(
                Modifier.matchParentSize()
                    .offset {
                        IntOffset((cell * (if (reduced) tab.toFloat() else offset)).roundToPx(), 0)
                    }
                    .wrapContentWidth(Alignment.Start)
                    .width(cell)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(palette.primary.copy(.15f))
            )
            Row {
                tabs.forEachIndexed { n, title ->
                    val color = if (n == tab) palette.primary else palette.onSurface
                    Column(
                        Modifier.width(cell)
                            .clip(CircleShape)
                            .selectable(n == tab, role = Role.Tab) { pick(n) }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TabMark(n, color)
                        Text(
                            title,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = color,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SearchField(value: String, hint: String, set: (String) -> Unit, submit: () -> Unit = {}) {
    Pane(Modifier.fillMaxWidth(), scene = null) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 15.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, null, tint = palette.onSurfaceVariant)
            BasicTextField(
                value,
                set,
                Modifier.weight(1f).padding(8.dp),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.onSurface),
                cursorBrush = SolidColor(palette.primary),
                keyboardOptions =
                    KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty())
                            Text(hint, color = palette.onSurfaceVariant, maxLines = 1)
                        inner()
                    }
                },
            )
            if (value.isNotEmpty()) Tool("Clear", Icons.Default.Close) { set("") }
        }
    }
}

@Composable
fun ActionRow(
    label: String,
    icon: ImageVector? = null,
    danger: Boolean = false,
    click: () -> Unit,
) {
    val color = if (danger) palette.error else palette.onSurface
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = click)
            .heightIn(min = 50.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = color)
        Text(label, Modifier.weight(1f), color = color, fontWeight = FontWeight.Medium)
        if (!danger)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = color.copy(.45f))
    }
}

@Composable
fun Sheet(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    androidx.activity.compose.BackHandler(onBack = close)
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(.26f))
            .clickable(interactionSource = null, indication = null, onClick = close)
            .safeDrawingPadding()
            .padding(12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Pane(
            Modifier.widthIn(max = 540.dp)
                .fillMaxWidth()
                .fillMaxHeight(.79f)
                .wrapContentHeight(Alignment.Bottom)
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .background(palette.surface.copy(.3f))
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        Modifier.weight(1f).padding(start = 12.dp),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Tool("Close panel", Icons.Default.Close, action = close)
                }
                body()
            }
        }
    }
}

// The same scene and quality as the dock. Keep the moving indicator in the layout phase.
@Composable
fun timelineWidth() = (246 * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)).dp + 48.dp

@Composable
fun Timeline(grouping: String, more: () -> Unit, change: (String) -> Unit) {
    val labels = listOf("Years", "Months", "All")
    val selected = labels.indexOf(grouping).coerceAtLeast(0)
    val reduced = LocalReduce.current
    val position by
        animateFloatAsState(
            selected.toFloat(),
            if (reduced) snap() else spring(.76f, 410f),
            label = "Timeline",
        )
    Pane(Modifier.width(timelineWidth())) {
        Row(Modifier.padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val cell = maxWidth / labels.size
                Box(
                    Modifier.matchParentSize()
                        .offset {
                            IntOffset(
                                (cell * (if (reduced) selected.toFloat() else position))
                                    .roundToPx(),
                                0,
                            )
                        }
                        .wrapContentWidth(Alignment.Start)
                        .width(cell)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(palette.primary.copy(.16f))
                )
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    labels.forEachIndexed { index, label ->
                        val active = index == selected
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape).selectable(
                                active,
                                role = Role.Tab,
                            ) {
                                if (!active) change(label)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) palette.primary else palette.onSurface,
                            )
                        }
                    }
                }
            }
            Tool("More collections", Icons.Default.MoreVert, action = more)
        }
    }
}

@Composable
internal fun AlbumName(
    title: String,
    folder: String?,
    modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Medium,
) {
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            title, Modifier.weight(1f, fill = false),
            fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        folder?.let { CardBadge(it) }
    }
}

@Composable
private fun CollectionOption(entry: CollectionRow, selected: Boolean, pick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .selectable(selected, onClick = pick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(24.dp)) {
            if (selected) Icon(Icons.Default.Check, null, tint = palette.onSurface)
        }
        val folder = entry.volume?.let { "$it:" }
        AlbumName(entry.title, folder, Modifier.weight(1f))
        Text(
            remember(entry.count) { java.text.NumberFormat.getIntegerInstance().format(entry.count) },
            color = palette.onSurface.copy(.75f),
            maxLines = 1,
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = palette.onSurface.copy(.45f))
    }
}

@Composable
internal fun BoxScope.CollectionsPopup(
    visible: Boolean,
    bottom: Dp,
    gallery: PhotoIndex,
    current: String,
    close: () -> Unit,
    pick: (String) -> Unit,
) {
    androidx.activity.compose.BackHandler(visible, onBack = close)
    if (visible)
        Box(
            Modifier.matchParentSize()
                .clickable(interactionSource = null, indication = null, onClick = close)
        )
    val reduced = LocalReduce.current
    val albums = remember(gallery, current) { gallery.rows(current) }
    val pivot = TransformOrigin(.91f, 1f)
    AnimatedVisibility(
        visible,
        modifier =
            Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp)
                .padding(
                    bottom = bottom,
                    top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 8.dp,
                )
                .width(timelineWidth())
                .heightIn(max = 402.dp),
        enter =
            if (reduced) EnterTransition.None
            else fadeIn(tween(130)) + scaleIn(initialScale = .85f, transformOrigin = pivot),
        exit =
            if (reduced) ExitTransition.None
            else fadeOut(tween(100)) + scaleOut(targetScale = .93f, transformOrigin = pivot),
    ) {
        Pane(Modifier.fillMaxWidth(), round = 24) {
            val scroll = rememberLazyListState()
            LazyColumn(
                Modifier.fillMaxWidth().background(palette.surface.copy(.3f)),
                state = scroll,
                contentPadding = PaddingValues(8.dp),
            ) {
                items(albums, key = { it.id }) { entry ->
                    CollectionOption(entry, entry.id == current) { pick(entry.id) }
                }
            }
            FastScroll(scroll, 8.dp, 8.dp) { initial(albums.getOrNull(it)?.title.orEmpty()) }
        }
    }
}
