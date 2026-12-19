package dev.prism

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.common.Player as Transport
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*

// One-shot, deliberately not saveable. Restoring an activity, prefetching
// a page or reconnecting to a notification does not express play intent.
class PlaybackRequest {
    private var target: String? = null

    fun request(item: Item, selecting: Boolean) {
        target = if (!selecting && item.movie && !item.folder) item.uri else null
    }

    fun clear() {
        target = null
    }

    fun take(item: Item): Boolean {
        if (target != item.uri) return false
        clear()
        return true
    }
}

fun playLocal(player: Transport, deck: AudioDeck? = null) {
    if (deck != null) deck.playFromViewer()
    else {
        AudioDeck.current?.stop()
        if (player.playbackState == Transport.STATE_IDLE) player.prepare()
        if (player.playbackState == Transport.STATE_ENDED) player.seekTo(0)
        player.play()
    }
}

fun clockText(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(sec / 60, sec % 60)
}

@Composable
fun Player(
    item: Item,
    visible: Boolean,
    panel: Boolean,
    show: (Boolean) -> Unit,
    speedMenu: () -> Unit,
    hideMenu: () -> Unit,
    choosing: Boolean,
    stop: () -> Unit,
    vm: Library,
    playback: PlaybackRequest,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val deck = remember(item.uri) { if (item.audio) AudioDeck.open(context, item) else null }
    var position by rememberSaveable(item.uri) { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var advancing by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var interaction by remember { mutableIntStateOf(0) }
    val player =
        remember(item.uri) {
            deck?.player
                ?: ExoPlayer.Builder(context.applicationContext).build().apply {
                    setAudioAttributes(AudioAttributes.DEFAULT, true)
                    setHandleAudioBecomingNoisy(true)
                    setMediaItem(MediaItem.fromUri(item.id), position)
                    volume = if (muted) 0f else 1f
                    setPlaybackSpeed(speed)
                }
        }
    var repeating by remember { mutableStateOf(false) }
    DisposableEffect(player, owner) {
        deck?.attach()
        fun sync(p: Transport) {
            preparing = p.playbackState == Transport.STATE_BUFFERING
            advancing = p.isPlaying
            playing = p.playWhenReady && p.playbackState != Transport.STATE_ENDED
            duration = p.duration.coerceAtLeast(0)
            position = p.currentPosition
            speed = p.playbackParameters.speed
            muted = p.volume == 0f
            repeating = p.repeatMode == Transport.REPEAT_MODE_ONE
        }
        sync(player)
        var pending = playback.take(item)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && pending) {
                pending = false
                playLocal(player, deck)
            }
            if (event == Lifecycle.Event.ON_PAUSE) pending = false
            if (deck == null && event == Lifecycle.Event.ON_PAUSE) {
                position = player.currentPosition
                player.pause()
            }
        }
        val listener =
            object : androidx.media3.common.Player.Listener {
                override fun onEvents(
                    p: androidx.media3.common.Player,
                    events: androidx.media3.common.Player.Events,
                ) {
                    sync(p)
                    if (p.playbackState == androidx.media3.common.Player.STATE_ENDED) show(true)
                }

                override fun onPlayerError(error: PlaybackException) {
                    vm.message.value = "Playback unavailable. Check access or try Open with."
                    show(true)
                }
            }
        player.addListener(listener)
        if (deck == null) player.prepare()
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            if (deck == null) player.release() else deck.detach()
        }
    }
    LaunchedEffect(advancing, visible, panel, seeking, interaction) {
        if (deck == null && advancing && visible && !panel && seeking == null) {
            delay(3200)
            show(false)
        }
    }
    LaunchedEffect(advancing, visible) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (advancing && visible) {
                position = player.currentPosition
                delay(300)
            }
        }
    }
    fun skip(n: Int) {
        interaction++
        player.seekTo(seekBy(player.currentPosition, duration, n * 1000L))
    }
    Box(Modifier.fillMaxSize()) {
        if (deck != null) AudioArt(deck, visible)
        else
            AndroidView(
                {
                    PlayerView(it).also { view ->
                        view.useController = false
                        view.player = player
                        view.isClickable = false
                    }
                },
                Modifier.fillMaxSize(),
                onRelease = { it.player = null },
            )
        Box(
            Modifier.matchParentSize().pointerInput(visible) {
                detectTapGestures { show(!visible) }
            }
        )
        if (preparing && visible && !panel) {
            Text(
                "Preparing…",
                Modifier.align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 76.dp)
                    .background(Color.Black.copy(.65f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                color = Color.White,
            )
        }
        val compact =
            with(LocalDensity.current) {
                LocalWindowInfo.current.containerSize.height <
                    500.dp.roundToPx() + 2 * WindowInsets.safeDrawing.getBottom(this)
            }
        // A layout switch can remove the old Slider before its drag-end callback.
        LaunchedEffect(compact) {
            seeking?.let { fraction ->
                if (duration > 0) player.seekTo((fraction * duration).toLong())
                seeking = null
            }
        }
        AnimatedVisibility(
            visible && !panel,
            Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                    )
                )
                .padding(start = 14.dp, end = 14.dp, bottom = if (compact) 74.dp else 80.dp),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // In a short window the stack reaches the centre of the video.
                // Anchor the transport at the start of the timeline to keep it clear.
                Pane(
                    if (compact) Modifier.align(Alignment.Start).padding(start = 10.dp)
                    else Modifier
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ skip(-5) }) { Text("−5", color = Color.White) }
                        IconButton(
                            { if (playing) player.pause() else playLocal(player, deck) },
                            Modifier.size(if (compact) 48.dp else 56.dp),
                        ) {
                            if (playing)
                                Canvas(
                                    Modifier.size(24.dp).semantics { contentDescription = "Pause" }
                                ) {
                                    for (x in listOf(.2f, .58f)) drawRoundRect(
                                        Color.White,
                                        Offset(size.width * x, 0f),
                                        Size(size.width * .22f, size.height),
                                        CornerRadius(3f),
                                    )
                                }
                            else Icon(Icons.Default.PlayArrow, "Play", Modifier.size(34.dp))
                        }
                        IconButton({ skip(5) }) { Text("+5", color = Color.White) }
                    }
                }
                Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                Pane(Modifier.widthIn(max = 600.dp)) {
                    @Composable
                    fun SeekBar(modifier: Modifier) {
                        val seek =
                            seeking ?: if (duration > 0) position.toFloat() / duration else 0f
                        val now = (seek * duration).toLong()
                        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                            Text(clockText(now), fontSize = 12.sp)
                            Slider(
                                seek,
                                { seeking = it },
                                Modifier.weight(1f).padding(horizontal = 8.dp),
                                enabled = duration > 0,
                                onValueChangeFinished = {
                                    player.seekTo(((seeking ?: seek) * duration).toLong())
                                    seeking = null
                                },
                            )
                            Text(clockText(duration), fontSize = 12.sp)
                        }
                    }
                    @Composable
                    fun Actions(modifier: Modifier) {
                        Row(modifier, horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton({
                                interaction++
                                muted = !muted
                                player.volume = if (muted) 0f else 1f
                            }) {
                                Text(if (muted) "Unmute" else "Mute", color = Color.White)
                            }
                            TextButton(speedMenu) { Text("$speed×", color = Color.White) }
                            if (deck == null)
                                TextButton({ show(false) }) {
                                    Text("Full screen", color = Color.White)
                                }
                            else {
                                TextButton({
                                    player.repeatMode =
                                        if (repeating) Transport.REPEAT_MODE_OFF
                                        else Transport.REPEAT_MODE_ONE
                                }) {
                                    Text(
                                        if (repeating) "Repeat on" else "Repeat",
                                        color = if (repeating) palette.primary else Color.White,
                                    )
                                }
                                TextButton({
                                    deck.stop()
                                    stop()
                                }) {
                                    Text("Stop", color = Color.White)
                                }
                            }
                        }
                    }
                    val controls = Modifier.padding(horizontal = if (deck != null) 8.dp else 16.dp)
                    Column(controls) {
                        SeekBar(
                            Modifier.fillMaxWidth()
                                .height(if (compact) 36.dp else 48.dp)
                                .semantics { contentDescription = "Playback position" }
                        )
                        Actions(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()))
                    }
                }
            }
        }
        if (choosing)
            Sheet("Playback speed", hideMenu) {
                listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                    ActionRow("$rate×", if (speed == rate) Icons.Default.Check else null) {
                        speed = rate
                        player.setPlaybackSpeed(rate)
                        hideMenu()
                    }
                }
            }
    }
}

@Composable
private fun AudioArt(deck: AudioDeck, visible: Boolean) {
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xff25365b), Color(0xff121221), Color(0xff080911))
                )
            )
            .safeDrawingPadding()
    ) {
        val compact = maxHeight < 500.dp
        @Composable
        fun Cover(modifier: Modifier) {
            Box(
                modifier
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xff56bde3), Color(0xff6653bc), Color(0xffeb8b9f))
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = deck.cover
                if (bitmap != null)
                    Image(
                        bitmap.asImageBitmap(),
                        "Album artwork",
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                else
                    Canvas(
                        Modifier.fillMaxSize(.72f).semantics {
                            contentDescription = "Audio artwork"
                        }
                    ) {
                        val w = size.width
                        repeat(5) { n ->
                            drawCircle(
                                Color.White.copy(.18f),
                                w * (.26f + n * .055f),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(w * .008f),
                            )
                        }
                        for ((n, h) in
                            listOf(.14f, .27f, .43f, .23f, .33f, .15f, .09f).withIndex()) {
                            drawLine(
                                Color.White,
                                Offset(w * (.32f + .06f * n), w * (1 - h) / 2),
                                Offset(w * (.32f + .06f * n), w * (1 + h) / 2),
                                w * .03f,
                                StrokeCap.Round,
                            )
                        }
                    }
            }
        }
        @Composable
        fun Titles() {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    deck.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleLarge,
                )
                if (deck.subtitle.isNotBlank())
                    Text(
                        deck.subtitle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        color = Color(0xffc6d1e9),
                    )
                if (deck.failed)
                    Text(
                        "Playback unavailable. Check file access or format.",
                        textAlign = TextAlign.Center,
                        color = Color(0xffffb8b8),
                    )
            }
        }
        if (compact)
            Row(
                Modifier.align(Alignment.Center)
                    .fillMaxSize()
                    .padding(horizontal = 32.dp)
                    .padding(
                        top = if (visible) 64.dp else 0.dp,
                        bottom = if (visible) 215.dp else 0.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Cover(Modifier.fillMaxHeight(.88f))
                Spacer(Modifier.width(18.dp))
                Titles()
            }
        else
            Column(
                Modifier.fillMaxSize()
                    .padding(horizontal = 26.dp)
                    .padding(
                        top = if (visible) 76.dp else 0.dp,
                        bottom = if (visible) 250.dp else 0.dp,
                    ),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Cover(
                    Modifier.size(
                        minOf(
                            360.dp,
                            this@BoxWithConstraints.maxWidth * .78f,
                            (this@BoxWithConstraints.maxHeight - 440.dp).coerceAtLeast(72.dp),
                        )
                    )
                )
                Spacer(Modifier.height(20.dp))
                Titles()
            }
    }
}
