package dev.prism

import android.app.*
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.*
import androidx.compose.runtime.*
import androidx.media3.common.*
import androidx.media3.common.Player as Transport
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*

const val OPEN_AUDIO = "dev.prism.OPEN_AUDIO"
private const val CHANNEL = "local-playback"
private const val NOTICE = 25
private const val STOP = "dev.prism.STOP"
private const val TOGGLE = "dev.prism.TOGGLE"

val Item.audio
    get() = type.startsWith("audio/")

fun seekBy(position: Long, duration: Long, delta: Long) =
    (position + delta).coerceIn(0L, duration.coerceAtLeast(0L))

internal fun decodeCover(bytes: ByteArray): Bitmap? {
    if (bytes.size > 12 * 1024 * 1024) return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 640) opts
        .inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

// Preparing a preview must not displace background playback. Only an explicit
// media open or Play can promote it to the one foreground session.
class AudioDeck private constructor(private val app: Application, val item: Item) :
    Transport.Listener {
    companion object {
        var current: AudioDeck? = null
            private set

        fun open(ctx: Context, i: Item): AudioDeck {
            require(i.audio && i.id.scheme in setOf("content", "file"))
            current?.let { if (it.item.uri == i.uri) return it }
            return AudioDeck(ctx.applicationContext as Application, i)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player =
        ExoPlayer.Builder(app).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
        }
    var title by mutableStateOf(item.name)
    var subtitle by mutableStateOf("")
    var cover by mutableStateOf<Bitmap?>(null)
    var failed by mutableStateOf(false)
    private var serviceRef = java.lang.ref.WeakReference<AudioService>(null)
    var service: AudioService?
        get() = serviceRef.get()
        set(value) {
            serviceRef = java.lang.ref.WeakReference(value)
        }

    private var attached = false
    private var art: Job? = null
    var requested = false
        private set

    init {
        player.addListener(this)
        player.setMediaItem(MediaItem.fromUri(item.id))
        player.prepare()
    }

    fun attach() {
        attached = true
    }

    fun detach() {
        attached = false
        if (!requested) release()
    }

    fun playFromViewer() {
        if (current !== this) {
            current?.stop()
            current = this
        }
        play()
    }

    fun play() {
        if (current !== this) return
        try {
            if (!requested) {
                app.startForegroundService(Intent(app, AudioService::class.java))
                requested = true
            }
            failed = false
            if (player.playbackState == Transport.STATE_IDLE) player.prepare()
            if (player.playbackState == Transport.STATE_ENDED) player.seekTo(0)
            player.play()
        } catch (_: Exception) {
            failed = true
            stop()
        }
    }

    fun expire() {
        if (!attached) {
            stop()
            return
        }
        requested = false
        player.pause()
        if (player.playbackState == Transport.STATE_BUFFERING) {
            player.stop()
            failed = true
        }
        service?.finishSession()
    }

    fun stop() {
        if (current !== this) return
        requested = false
        player.pause()
        player.stop()
        player.seekTo(0)
        service?.finishSession()
        if (!attached) release()
    }

    private fun release() {
        if (current === this) current = null
        scope.cancel()
        player.removeListener(this)
        player.release()
    }

    override fun onPlayerError(error: PlaybackException) {
        failed = true
        scope.launch {
            yield()
            stop()
        }
    }

    override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
        title = mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: item.name
        subtitle =
            listOfNotNull(mediaMetadata.artist, mediaMetadata.albumTitle)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        art?.cancel()
        mediaMetadata.artworkData?.let { bytes ->
            art =
                scope.launch {
                    cover =
                        withContext(Dispatchers.Default) {
                            runCatching { decodeCover(bytes) }.getOrNull()
                        }
                    service?.refresh()
                }
        }
    }

    override fun onEvents(player: Transport, events: Transport.Events) {
        if (!requested) return
        if (player.playbackState == Transport.STATE_ENDED) {
            scope.launch {
                yield()
                if (player.playbackState == Transport.STATE_ENDED) stop()
            }
        } else service?.refresh()
    }
}

// Platform MediaSession provides headset, Bluetooth and lock-screen controls.
// No exported playback endpoint accepts caller-supplied URIs.
class AudioService : Service() {
    private var deck: AudioDeck? = null
    private var session: MediaSession? = null
    private var sentArt: Bitmap? = null
    private var sentTrack: Triple<String, String, Long>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val idle = Runnable { deck?.let { if (!it.player.isPlaying) it.expire() } }
    private var idleScheduled = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val d = AudioDeck.current
        if (d == null || !d.requested) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (deck !== d) {
            clear()
            deck = d
            d.service = this
            val p = d.player
            val channel =
                NotificationChannel(CHANNEL, "Local audio", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            session =
                MediaSession(this, "Prism audio").apply {
                    setSessionActivity(openPlayer())
                    setCallback(
                        object : MediaSession.Callback() {
                            override fun onPlay() {
                                d.play()
                            }

                            override fun onPause() {
                                p.pause()
                            }

                            override fun onStop() {
                                d.stop()
                            }

                            override fun onSeekTo(pos: Long) {
                                p.seekTo(pos.coerceIn(0, p.duration.coerceAtLeast(0)))
                            }

                            override fun onFastForward() {
                                p.seekTo(seekBy(p.currentPosition, p.duration, 5000))
                            }

                            override fun onRewind() {
                                p.seekTo(seekBy(p.currentPosition, p.duration, -5000))
                            }
                        }
                    )
                    isActive = true
                }
        }
        when (intent?.action) {
            STOP -> d.stop()
            TOGGLE -> if (d.player.playWhenReady) d.player.pause() else d.play()
        }
        refresh()
        return START_NOT_STICKY
    }

    private fun openPlayer() =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .setAction(OPEN_AUDIO)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun command(action: String) =
        PendingIntent.getService(
            this,
            0,
            Intent(this, AudioService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE,
        )

    fun refresh() {
        val d = deck ?: return
        val s = session ?: return
        val p = d.player
        val running = p.playWhenReady && p.playbackState != Transport.STATE_ENDED
        if (p.isPlaying) {
            handler.removeCallbacks(idle)
            idleScheduled = false
        } else if (!idleScheduled) {
            // Bound stalled preparations and interrupted/paused background sessions.
            handler.postDelayed(idle, 60000)
            idleScheduled = true
        }
        val track = Triple(d.title, d.subtitle, p.duration.coerceAtLeast(0))
        if (sentTrack != track || sentArt !== d.cover) {
            sentArt = d.cover
            sentTrack = track
            s.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, d.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, d.subtitle)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, p.duration.coerceAtLeast(0))
                    .apply { d.cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                    .build()
            )
        }
        val state =
            when {
                p.isPlaying -> PlaybackState.STATE_PLAYING
                running && p.playbackState == Transport.STATE_BUFFERING ->
                    PlaybackState.STATE_BUFFERING
                else -> PlaybackState.STATE_PAUSED
            }
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_FAST_FORWARD or
                        PlaybackState.ACTION_REWIND
                )
                .setState(
                    state,
                    p.currentPosition,
                    if (p.isPlaying) p.playbackParameters.speed else 0f,
                )
                .build()
        )
        val notice =
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.bloom_notification)
                .setContentTitle(d.title)
                .setContentText(d.subtitle)
                .setLargeIcon(d.cover)
                .setContentIntent(openPlayer())
                .setDeleteIntent(command(STOP))
                .setOnlyAlertOnce(true)
                .setOngoing(running)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setStyle(
                    Notification.MediaStyle()
                        .setMediaSession(s.sessionToken)
                        .setShowActionsInCompactView(0, 1)
                )
                .addAction(
                    Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(
                                this,
                                if (running) android.R.drawable.ic_media_pause
                                else android.R.drawable.ic_media_play,
                            ),
                            if (running) "Pause" else "Play",
                            command(TOGGLE),
                        )
                        .build()
                )
                .addAction(
                    Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(
                                this,
                                android.R.drawable.ic_menu_close_clear_cancel,
                            ),
                            "Stop",
                            command(STOP),
                        )
                        .build()
                )
                .build()
        startForeground(NOTICE, notice)
    }

    private fun clear() {
        handler.removeCallbacks(idle)
        idleScheduled = false
        sentArt = null
        sentTrack = null
        deck?.service = null
        deck = null
        session?.release()
        session = null
    }

    fun finishSession() {
        clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        val old = deck
        clear()
        old?.stop()
        super.onDestroy()
    }
}
