package dev.telum.launcher

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * What the hero builds from a track's artwork, once per track: the blurred full-screen backdrop,
 * the large soft-edged artwork, and the glow and colours.
 */
class TrackVisuals(val wash: Bitmap, val faded: Bitmap, val glow: Bitmap, val mood: Mood) {
    companion object {
        fun of(art: Bitmap): TrackVisuals? = try {
            TrackVisuals(Art.wash(art), Art.faded(art), Art.glow(art), Palette.moodOf(art))
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

/** What another app is playing, as its media session describes it. */
class NowPlaying(
    val pkg: String,
    val title: String,
    /** "Artist · Album", or empty. */
    val subtitle: String,
    /** The first artist alone, for looking up an artist photo; or empty. */
    val artist: String,
    val playing: Boolean,
    private val position: Long,
    val duration: Long,
    private val updatedAt: Long,
    private val speed: Float,
    /** The session's own artwork, scaled down; or null with [artUri] to load instead. */
    val art: Bitmap?,
    val artUri: String?,
    val canNext: Boolean,
    val canPrevious: Boolean,
) {
    /** Same track from the same app (play and pause keep the key). */
    val key: String get() = "$pkg|$title|$subtitle"

    fun positionNow(): Long {
        if (!playing || updatedAt <= 0) return position
        return (position + (SystemClock.elapsedRealtime() - updatedAt) * speed).toLong().coerceIn(0, max(duration, position))
    }

    /** Whether [other] says exactly the same, as when an app repeats a callback without changing anything. */
    fun sameAs(other: NowPlaying?): Boolean = other != null && pkg == other.pkg && title == other.title &&
        subtitle == other.subtitle && artist == other.artist && playing == other.playing && position == other.position &&
        duration == other.duration && updatedAt == other.updatedAt && speed == other.speed && art === other.art &&
        artUri == other.artUri && canNext == other.canNext && canPrevious == other.canPrevious

    internal fun withArt(art: Bitmap?, artUri: String?): NowPlaying = NowPlaying(
        pkg = pkg,
        title = title,
        subtitle = subtitle,
        artist = artist,
        playing = playing,
        position = position,
        duration = duration,
        updatedAt = updatedAt,
        speed = speed,
        art = art,
        artUri = artUri,
        canNext = canNext,
        canPrevious = canPrevious,
    )
}

/**
 * Follows other apps' media sessions while Home is in front, and sends them play, pause and skip.
 * Android allows this only once the user grants Telum notification access (Settings › Apps ›
 * Special app access › Notification access); see [MediaListener]. Nothing runs while Telum is
 * hidden: callbacks are registered in [start] and removed in [stop].
 */
class Media(private val context: Context, private val prefs: Prefs) {

    private val component = ComponentName(context, MediaListener::class.java)
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "telum-media").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val artEpoch = AtomicLong()
    private val uriEpoch = AtomicLong()

    private var granted = check()
    private var listening = false
    private var controllers: List<MediaController> = emptyList()
    private var active: MediaController? = null
    private var onChange: (() -> Unit)? = null

    /** The track to show: one that is playing, otherwise a paused one that can still be resumed. */
    var now: NowPlaying? = null
        private set

    /** Scaled-down session artwork, and what the hero makes from it, for the current track only. */
    private var artFor: String? = null
    private var artGeneration: Int? = null
    private var artPending = false
    private var artSmall: Bitmap? = null
    private var visuals: TrackVisuals? = null
    /** The previous track's visuals too, so its fade-out keeps its own artwork. */
    private val recent = LinkedHashMap<String, TrackVisuals>()
    /** Visuals for artwork named by address (rare: most sessions hand over the image itself). */
    private val uriVisuals = object : LinkedHashMap<String, TrackVisuals>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackVisuals>) = size > 3
    }
    private val uriLoading = HashSet<String>()
    private val uriFailed = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>) = size > 16
    }

    fun visualsFor(key: String): TrackVisuals? = recent[key]

    /**
     * Visuals for URI-loaded artwork if ready; otherwise builds them on the background worker
     * and invokes [onReady] on the main thread when finished.
     */
    fun visualsForUri(uri: String, art: Bitmap, onReady: () -> Unit): TrackVisuals? {
        uriVisuals[uri]?.let { return it }
        val gen = art.generationId
        if (!listening || !enabled || uriFailed[uri] == gen || !uriLoading.add(uri)) return null
        val epoch = uriEpoch.get()
        try {
            worker.execute {
                if (uriEpoch.get() != epoch) return@execute
                val built = TrackVisuals.of(art)
                main.post {
                    if (uriEpoch.get() != epoch || !listening || !enabled) return@post
                    uriLoading.remove(uri)
                    if (built != null) {
                        uriFailed.remove(uri)
                        uriVisuals[uri] = built
                        onReady()
                    } else {
                        uriFailed[uri] = gen
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            uriLoading.remove(uri)
        }
        return null
    }

    private fun check(): Boolean = try {
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
    } catch (_: Exception) {
        false
    }

    /** Notification access is granted (cached; read again on every start). */
    fun granted(): Boolean = granted

    val enabled: Boolean get() = granted && prefs.musicOn

    fun start(changed: () -> Unit) {
        onChange = changed
        granted = check()
        if (!enabled || listening) { if (!enabled) clear(); return }
        try {
            sessions.addOnActiveSessionsChangedListener(listener, component, main)
            listening = true
            setControllers(sessions.getActiveSessions(component))
        } catch (_: SecurityException) {
            granted = false
            clear()
        }
    }

    private fun cancelArtWork() {
        artEpoch.incrementAndGet()
        if (artPending) {
            artPending = false
            artGeneration = null
        }
    }

    fun stop() {
        cancelArtWork()
        uriEpoch.incrementAndGet()
        uriLoading.clear()
        if (listening) {
            try { sessions.removeOnActiveSessionsChangedListener(listener) } catch (_: Exception) {}
            listening = false
        }
        for (c in controllers) c.unregisterCallback(callback)
        controllers = emptyList()
    }

    /** Turned off: stop following and forget the track. */
    fun clear() {
        stop()
        active = null
        now = null
        artFor = null; artGeneration = null; artPending = false; artSmall = null; visuals = null
        recent.clear()
        uriVisuals.clear()
        uriFailed.clear()
        onChange?.invoke()
    }

    fun close() {
        stop()
        onChange = null
        worker.shutdownNow()
    }

    fun playPause() {
        val c = active ?: return
        if (now?.playing == true) c.transportControls.pause() else c.transportControls.play()
    }

    fun next() { active?.transportControls?.skipToNext() }

    fun previous() { active?.transportControls?.skipToPrevious() }

    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        if (listening && enabled) setControllers(list ?: emptyList())
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { update() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { update(metadataChanged = true) }
        override fun onSessionDestroyed() { update() }
    }

    private fun setControllers(list: List<MediaController>) {
        for (c in controllers) c.unregisterCallback(callback)
        controllers = list.filter { it.packageName != context.packageName }
        for (c in controllers) c.registerCallback(callback, main)
        update(metadataChanged = true)
    }

    private fun update(metadataChanged: Boolean = false) {
        if (!listening || !enabled) return
        // Sessions come most important first. A playing one wins; otherwise a paused one with a
        // track, which the controls can resume. Stopped or empty sessions are ignored.
        fun state(c: MediaController) = c.playbackState?.state ?: PlaybackState.STATE_NONE
        val c = controllers.firstOrNull { state(it) == PlaybackState.STATE_PLAYING || state(it) == PlaybackState.STATE_BUFFERING }
            ?: controllers.firstOrNull { state(it) == PlaybackState.STATE_PAUSED && it.metadata != null }
        val changedSession = active?.sessionToken != c?.sessionToken
        active = c
        val next = c?.let { build(it, metadataChanged || changedSession) }
        if (next == null) cancelArtWork()
        // Home redraws only when something it shows has changed.
        if (if (next == null) now == null else next.sameAs(now)) return
        now = next
        onChange?.invoke()
    }

    private fun build(c: MediaController, refreshArtwork: Boolean): NowPlaying? {
        val m = c.metadata ?: return null
        val title = (m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
            ?.takeIf { it.isNotBlank() } ?: return null
        val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val album = m.getString(MediaMetadata.METADATA_KEY_ALBUM)
        val subtitle = listOfNotNull(artist, album).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        val s = c.playbackState
        val state = s?.state ?: PlaybackState.STATE_NONE
        val actions = s?.actions ?: 0L
        val key = "${c.packageName}|$title|$subtitle"
        val fallbackUri = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: m.getString(MediaMetadata.METADATA_KEY_ART_URI) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        val changedTrack = key != artFor
        val bmp = if (changedTrack || refreshArtwork) {
            m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        } else null
        if (changedTrack || (refreshArtwork && bmp?.generationId != artGeneration)) {
            val epoch = artEpoch.incrementAndGet()
            artFor = key
            val bmpGen = bmp?.generationId
            artGeneration = bmpGen
            if (changedTrack || bmp == null) {
                artSmall = null
                visuals = null
                recent.remove(key)
            }
            if (bmp != null) {
                artPending = true
                try {
                    worker.execute {
                        if (artEpoch.get() != epoch) return@execute
                        val small = try { scaled(bmp) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                        if (artEpoch.get() != epoch) return@execute
                        val built = small?.let { TrackVisuals.of(it) }
                        main.post {
                            if (artEpoch.get() != epoch || !listening || !enabled) return@post
                            if (artFor != key || artGeneration != bmpGen) return@post
                            artPending = false
                            artSmall = small
                            visuals = built
                            recent.remove(key)
                            built?.let { recent[key] = it }
                            while (recent.size > 2) recent.remove(recent.keys.first())
                            val current = now
                            if (current != null && current.key == key) {
                                now = current.withArt(small, if (small != null) null else fallbackUri)
                                onChange?.invoke()
                            }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    artPending = false
                }
            } else {
                artPending = false
            }
        }
        return NowPlaying(
            pkg = c.packageName,
            title = title,
            subtitle = subtitle,
            artist = artist?.split(',', '&', ';')?.firstOrNull()?.trim().orEmpty(),
            playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING,
            position = s?.position ?: 0L,
            duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION),
            updatedAt = s?.lastPositionUpdateTime ?: 0L,
            speed = s?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            art = artSmall,
            artUri = if (artSmall != null || artPending) null else fallbackUri,
            canNext = actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L,
            canPrevious = actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
        )
    }

    /** At most 400 px a side: enough for the large hero artwork, and the session's bitmap is not kept. */
    private fun scaled(b: Bitmap): Bitmap {
        val longest = max(b.width, b.height)
        if (longest <= 400) return b.copy(Bitmap.Config.ARGB_8888, false) ?: b
        val k = 400f / longest
        return Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
    }
}
