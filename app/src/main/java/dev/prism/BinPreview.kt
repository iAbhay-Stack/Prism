package dev.prism

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.memory.MemoryCache
import coil.request.*

@Composable
fun rememberBinLoader(): ImageLoader {
    val ctx = LocalContext.current.applicationContext
    val loader =
        remember(ctx) {
            ImageLoader.Builder(ctx)
                .memoryCache { MemoryCache.Builder(ctx).maxSizeBytes(8 * 1024 * 1024).build() }
                .diskCachePolicy(CachePolicy.DISABLED)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
        }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    return loader
}

fun binRequest(ctx: android.content.Context, uri: Uri, record: Recovery, edge: Int) =
    ImageRequest.Builder(ctx)
        .data(uri)
        .size(edge, edge)
        .precision(coil.size.Precision.EXACT)
        .scale(coil.size.Scale.FIT)
        .apply {
            // The verified payload is named "data", so the file fetcher has no extension
            // from which to infer video. Use the stored media type without renaming it.
            if (record.item.type.startsWith("video/")) {
                decoderFactory { result, options, _ -> VideoFrameDecoder(result.source, options) }
            }
        }
        .memoryCacheKey("recycle/${record.key}/${record.deleted}/${record.expires}/$edge")
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .build()

@Composable
private fun FileSymbol(item: Item) {
    val kind =
        when {
            item.visual -> "Preview unavailable"
            fileCategory(item, "Audio", false) -> "Audio"
            fileCategory(item, "Archives", false) -> "Archive"
            fileCategory(item, "Documents", false) -> "Document"
            else -> "File"
        }
    val ink = palette.primary
    Canvas(Modifier.size(30.dp).semantics { contentDescription = kind }) {
        val u = size.width / 24
        val stroke = Stroke(1.65f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(vararg p: Int) {
            drawPath(
                Path().apply {
                    moveTo(p[0] * u, p[1] * u)
                    for (i in 2 until p.size step 2) lineTo(p[i] * u, p[i + 1] * u)
                },
                ink,
                style = stroke,
            )
        }
        when (kind) {
            "Audio" -> {
                line(8, 18, 8, 6, 20, 3, 20, 15)
                drawCircle(ink, 3.4f * u, Offset(5 * u, 18 * u))
                drawCircle(ink, 3.4f * u, Offset(17 * u, 15 * u))
            }
            "Archive" -> {
                line(2, 4, 22, 4, 22, 9, 2, 9, 2, 4)
                line(4, 9, 4, 21, 20, 21, 20, 9)
                line(10, 13, 14, 13)
            }
            "Preview unavailable" -> {
                line(3, 6, 3, 21, 18, 21)
                line(7, 3, 21, 3, 21, 17)
                line(2, 2, 22, 22)
            }
            else -> {
                line(5, 2, 14, 2, 20, 8, 20, 22, 5, 22, 5, 2)
                line(14, 2, 14, 8, 20, 8)
                if (kind == "Document") {
                    line(9, 12, 16, 12)
                    line(9, 16, 14, 16)
                }
            }
        }
    }
}

@Composable
fun BinThumbnail(rec: Recovery, store: LocalBin, loader: ImageLoader, preview: () -> Unit) {
    val item = rec.item
    val ctx = LocalContext.current
    val edge =
        with(androidx.compose.ui.platform.LocalDensity.current) {
            56.dp.roundToPx().coerceAtMost(224)
        }
    val style =
        Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(palette.primary.copy(.09f))
    Box(
        if (item.visual) style.clickable(onClickLabel = "Preview deleted media", onClick = preview)
        else style,
        contentAlignment = Alignment.Center,
    ) {
        if (item.visual) {
            var loaded by remember(rec) { mutableStateOf(false) }
            if (!loaded) FileSymbol(item)
            AsyncImage(
                remember(rec, edge) { binRequest(ctx, store.previewUri(rec), rec, edge) },
                "Preview " + item.name,
                loader,
                Modifier.fillMaxSize().semantics {
                    stateDescription = if (loaded) "Loaded" else "Unavailable"
                },
                contentScale = ContentScale.Crop,
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
            if (!item.image)
                Icon(
                    Icons.Default.PlayArrow,
                    "Video",
                    Modifier.align(Alignment.BottomEnd)
                        .padding(3.dp)
                        .size(18.dp)
                        .background(Color.Black.copy(.6f), CircleShape),
                    Color.White,
                )
        } else if (item.folder) FolderMark(Modifier.size(48.dp)) else FileSymbol(item)
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun BinPreview(
    rec: Recovery,
    store: LocalBin,
    loader: ImageLoader,
    playback: PlaybackRequest,
    close: () -> Unit,
) {
    val ctx = LocalContext.current
    val uri = remember(rec) { store.previewUri(rec) }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var failed by remember(rec) { mutableStateOf(false) }
        Box(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            if (failed)
                Text(
                    "Preview unavailable. Android may restrict access to deleted media.",
                    Modifier.padding(32.dp),
                    color = Color.White,
                )
            else if (rec.item.image) {
                var loaded by remember { mutableStateOf(false) }
                if (!loaded) CircularProgressIndicator()
                AsyncImage(
                    remember(rec) { binRequest(ctx, uri, rec, 1800) },
                    "Deleted image preview",
                    loader,
                    Modifier.fillMaxSize().semantics {
                        stateDescription = if (loaded) "Loaded" else "Loading"
                    },
                    contentScale = ContentScale.Fit,
                    onSuccess = { loaded = true },
                    onError = { failed = true },
                )
            } else {
                val owner = LocalLifecycleOwner.current
                val player = remember(uri) { ExoPlayer.Builder(ctx.applicationContext).build() }
                DisposableEffect(player, owner) {
                    player.setAudioAttributes(AudioAttributes.DEFAULT, true)
                    player.setHandleAudioBecomingNoisy(true)
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_PAUSE) player.pause()
                    }
                    owner.lifecycle.addObserver(observer)
                    player.addListener(
                        object : Player.Listener {
                            override fun onPlayWhenReadyChanged(
                                playWhenReady: Boolean,
                                reason: Int,
                            ) {
                                if (playWhenReady) AudioDeck.current?.stop()
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                failed = true
                            }
                        }
                    )
                    player.setMediaItem(MediaItem.fromUri(uri))
                    player.prepare()
                    if (playback.take(rec.item)) playLocal(player)
                    onDispose {
                        owner.lifecycle.removeObserver(observer)
                        player.release()
                    }
                }
                AndroidView(
                    {
                        PlayerView(it).also { view ->
                            view.player = player
                            view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        }
                    },
                    Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(12.dp)
                    .background(Color.Black.copy(.65f), CircleShape)
            ) {
                Tool("Close preview", Icons.Default.Close, Color.White, close)
            }
        }
    }
}
