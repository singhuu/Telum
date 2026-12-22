package dev.telum.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.media.tv.TvContract
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Rejects oversized streams even when the server or provider does not declare a length. */
internal fun readArtworkBytes(input: InputStream, limit: Int = 6 * 1024 * 1024): ByteArray? {
    val output = ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
        if (count < 0) return output.toByteArray()
        if (output.size() + count > limit) return null
        output.write(buffer, 0, count)
    }
}

internal val PROGRAMME_PROJECTION_COLUMNS = arrayOf(
    "_id",
    "title",
    "season_display_number",
    "episode_display_number",
    "episode_title",
    "poster_art_uri",
    "thumbnail_uri",
    "poster_art_aspect_ratio",
    "thumbnail_aspect_ratio",
    "last_playback_position_millis",
    "duration_millis",
    "intent_uri",
)

internal val WATCH_NEXT_PROJECTION = arrayOf(
    "package_name",
    "watch_next_type",
    "last_engagement_time_utc_millis",
) + PROGRAMME_PROJECTION_COLUMNS

internal val CHANNELS_PROJECTION = arrayOf(
    "_id",
    "package_name",
    "type",
    "display_name",
)

internal val PREVIEW_PROGRAMS_PROJECTION = arrayOf(
    "channel_id",
    "browsable",
    "weight",
) + PROGRAMME_PROJECTION_COLUMNS

/** One programme an app published for the TV home screen. */
class Programme(
    /** Stable for the same row: "<table>:<id>". */
    val key: String,
    val title: String,
    /** Episode line such as "S1 E3 · The long way home", or empty. */
    val detail: String,
    val position: Long,
    val duration: Long,
    val art: String?,
    val portrait: Boolean,
    val intent: String?,
) {
    val hasProgress: Boolean get() = position > 0 && duration > 0

    /** "24 min left", "1 hr 2 min left", or empty without progress. */
    val remaining: String
        get() {
            if (!hasProgress) return ""
            val min = ((duration - position).coerceAtLeast(0) + 59_999) / 60_000
            return when {
                min <= 1 -> "Almost done"
                min < 60 -> "$min min left"
                min % 60 == 0L -> "${min / 60} hr left"
                else -> "${min / 60} hr ${min % 60} min left"
            }
        }
}

/** A row of programmes from one app, under the app's own name for it. */
class Shelf(val pkg: String, val name: String, val items: List<Programme>) {
    /** True when the row carries viewing progress: real continue watching. */
    val progress: Boolean = items.any { it.hasProgress }
    val portrait: Boolean = items.count { it.portrait } * 2 > items.size
}

/**
 * Reads what other apps publish to the TV provider (Watch Next and their preview channels) and
 * loads the artwork. Needs the user's "read TV listings" permission. Queries and downloads run on background threads, and only while
 * Telum is in front. Nothing is written to the provider.
 */
class Content(private val context: Context, private val prefs: Prefs) {

    companion object {
        const val PERMISSION = "android.permission.READ_TV_LISTINGS"
        private const val MONTH_MS = 30L * 24 * 60 * 60 * 1000
        /** Longest side of decoded artwork: covers the hero poster (163 units tall) at 1080p. */
        private const val ART_PX = 420
        private const val DISK_FILES = 80
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "telum-content").apply { priority = Thread.MIN_PRIORITY } }
    private val artIo = Executors.newFixedThreadPool(2) { r -> Thread(r, "telum-art").apply { priority = Thread.MIN_PRIORITY } }
    private val generation = AtomicLong()
    private val artistGen = AtomicLong()
    private val diskLock = Any()

    /**
     * Whether Android allows reading the rows. Asking Android is a call into another process, so
     * the answer is cached: it is read again on every start and after the permission prompt.
     * Android restarts the app if the user revokes the permission in Settings.
     */
    private var granted = checkPermission()

    private fun checkPermission() = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun permitted(): Boolean = granted

    fun permissionChanged() { granted = checkPermission() }

    /** The feature is on and Android still allows it. Cheap: safe to call every frame. */
    val enabled: Boolean get() = prefs.watchingOn && granted

    /** Rows by package, in the provider's order. */
    @Volatile var shelves: Map<String, List<Shelf>> = emptyMap()
        private set

    private var querying = false
    private var queued = false
    private var visible = false
    private var onChange: (() -> Unit)? = null

    // ------------------------------------------------------------------ rows

    /** The row the hero shows for [pkg]: the user's choice, else a row with progress, else none. */
    fun shelfFor(pkg: String): Shelf? {
        if (!enabled) return null
        val list = shelves[pkg] ?: return null
        val pick = when (val choice = prefs.rowChoice(pkg)) {
            null -> list.firstOrNull { it.progress }
            "off" -> null
            else -> list.firstOrNull { it.name == choice } ?: list.firstOrNull { it.progress }
        }
        return pick?.takeIf { it.items.isNotEmpty() }
    }

    private var observing = false

    /** Starts watching the provider while Telum is in front. */
    fun start(changed: () -> Unit) {
        visible = true
        onChange = changed
        granted = checkPermission()
        if (!enabled) return
        if (!observing) {
            try {
                context.contentResolver.registerContentObserver(Uri.parse("content://${TvContract.AUTHORITY}"), true, observer)
                observing = true
            } catch (_: Exception) {}
        }
        refresh()
    }

    fun stop() {
        visible = false
        invalidateWork()
        onChange = null
        stopObserving()
    }

    private fun stopObserving() {
        main.removeCallbacks(debounced)
        if (observing) {
            try { context.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) {}
            observing = false
        }
    }

    /** Trims artist-photo native memory when Android asks the backgrounded process to release everything. */
    fun trimPhotos() {
        photos.evictAll()
    }

    /** Clears cached artist photo lookups and bitmaps so a new Fanart.tv key takes effect immediately. */
    fun clearArtistPhotos() {
        artistGen.incrementAndGet()
        photos.evictAll()
        photoUrls.clear()
        photoFallbacks.clear()
        looking.clear()
        photoLoading.clear()
        fanartKeyRejected = null
        failed.keys.removeAll { it.startsWith("artist:") }
    }

    /** Turned off: forget everything read and every image. */
    fun clear() {
        invalidateWork()
        stopObserving()
        shelves = emptyMap()
        memory.evictAll()
        glows.evictAll()
        photos.evictAll()
        photoUrls.clear()
        photoFallbacks.clear()
        fanartKeyRejected = null
        failed.clear()
        artIo.execute { synchronized(diskLock) { File(context.cacheDir, "watching").deleteRecursively() } }
    }

    private fun invalidateWork() {
        generation.incrementAndGet()
        artistGen.incrementAndGet()
        querying = false
        queued = false
        loading.clear()
        looking.clear()
        photoLoading.clear()
    }

    private val debounced = Runnable { refresh() }

    // Apps update their rows in bursts (one insert per programme): refresh once it settles.
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            main.removeCallbacks(debounced)
            main.postDelayed(debounced, 1500L)
        }
    }

    fun refresh() {
        if (!enabled || !visible) return
        if (querying) { queued = true; return }
        querying = true
        val epoch = generation.get()
        io.execute {
            if (generation.get() != epoch) return@execute
            val read = try { read() } catch (_: Exception) { null }
            main.post {
                if (generation.get() != epoch || !visible || !enabled) return@post
                querying = false
                if (read != null) {
                    shelves = read
                    onChange?.invoke()
                }
                if (queued) { queued = false; refresh() }
            }
        }
    }

    /**
     * One read for setup, which offers each app's rows before Live Activities is switched on.
     * Needs only the permission. Loads no artwork and keeps nothing.
     */
    fun preview(result: (Map<String, List<Shelf>>) -> Unit) {
        granted = checkPermission()
        if (!granted) { result(emptyMap()); return }
        try {
            io.execute {
                val read = try { read() } catch (_: Exception) { null }
                main.post { result(read ?: emptyMap()) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {} // closed with the activity
    }

    private class ProgrammeColumns(c: Cursor) {
        val id = c.getColumnIndex("_id")
        val title = c.getColumnIndex("title")
        val season = c.getColumnIndex("season_display_number")
        val episode = c.getColumnIndex("episode_display_number")
        val episodeTitle = c.getColumnIndex("episode_title")
        val poster = c.getColumnIndex("poster_art_uri")
        val thumb = c.getColumnIndex("thumbnail_uri")
        val posterAspect = c.getColumnIndex("poster_art_aspect_ratio")
        val thumbAspect = c.getColumnIndex("thumbnail_aspect_ratio")
        val position = c.getColumnIndex("last_playback_position_millis")
        val duration = c.getColumnIndex("duration_millis")
        val intent = c.getColumnIndex("intent_uri")
    }

    /** Whole tables with no selection: the provider refuses a selection from callers without full access. */
    private fun read(): Map<String, List<Shelf>> {
        val own = context.packageName
        val out = LinkedHashMap<String, MutableList<Shelf>>()
        val now = System.currentTimeMillis()

        // Watch Next: continue and next-episode rows from the last month, most recent first.
        val next = ArrayList<Pair<Long, Pair<String, Programme>>>()
        query(TvContract.WatchNextPrograms.CONTENT_URI, WATCH_NEXT_PROJECTION) { c ->
            val pkgCol = c.getColumnIndex("package_name")
            val typeCol = c.getColumnIndex("watch_next_type")
            val engagedCol = c.getColumnIndex("last_engagement_time_utc_millis")
            val cols = ProgrammeColumns(c)
            while (c.moveToNext()) {
                val pkg = c.str(pkgCol) ?: continue
                if (pkg == own) continue
                val type = c.long(typeCol) ?: continue
                val engaged = c.long(engagedCol) ?: 0L
                if ((type == 0L || type == 1L) && now - engaged < MONTH_MS) {
                    programme(c, cols, "wn:${c.long(cols.id)}")?.let { next += engaged to (pkg to it) }
                }
            }
        }
        for ((pkg, items) in next.sortedByDescending { it.first }.map { it.second }.groupBy({ it.first }, { it.second })) {
            out.getOrPut(pkg) { ArrayList() } += Shelf(pkg, "Continue watching", items)
        }

        // Preview channels, by their own names.
        class Channel(val pkg: String, val name: String)
        val channels = LinkedHashMap<Long, Channel>()
        query(TvContract.Channels.CONTENT_URI, CHANNELS_PROJECTION) { c ->
            val idCol = c.getColumnIndex("_id")
            val pkgCol = c.getColumnIndex("package_name")
            val typeCol = c.getColumnIndex("type")
            val nameCol = c.getColumnIndex("display_name")
            while (c.moveToNext()) {
                val pkg = c.str(pkgCol) ?: continue
                if (pkg == own || c.str(typeCol) != TvContract.Channels.TYPE_PREVIEW) continue
                channels[c.long(idCol) ?: continue] = Channel(pkg, c.str(nameCol) ?: "")
            }
        }
        val byChannel = HashMap<Long, MutableList<Pair<Long, Programme>>>()
        query(TvContract.PreviewPrograms.CONTENT_URI, PREVIEW_PROGRAMS_PROJECTION) { c ->
            val channelCol = c.getColumnIndex("channel_id")
            val browsableCol = c.getColumnIndex("browsable")
            val weightCol = c.getColumnIndex("weight")
            val cols = ProgrammeColumns(c)
            while (c.moveToNext()) {
                val id = c.long(channelCol) ?: continue
                if (id !in channels || c.long(browsableCol) == 0L) continue
                val p = programme(c, cols, "pp:${c.long(cols.id)}") ?: continue
                byChannel.getOrPut(id) { ArrayList() } += (c.long(weightCol) ?: 0L) to p
            }
        }
        for ((id, ch) in channels) {
            val items = byChannel[id] ?: continue
            // Apps that weight their programmes want them in that order; otherwise keep the provider's.
            val ordered = if (items.any { it.first != 0L }) items.sortedByDescending { it.first } else items
            out.getOrPut(ch.pkg) { ArrayList() } += Shelf(ch.pkg, ch.name, ordered.map { it.second })
        }
        return out
    }

    private fun query(uri: Uri, projection: Array<String>, block: (Cursor) -> Unit) {
        val cursor = try {
            context.contentResolver.query(uri, projection, null, null, null)
        } catch (_: Exception) {
            null
        } ?: context.contentResolver.query(uri, null, null, null, null)
        cursor?.use(block)
    }

    private fun programme(c: Cursor, cols: ProgrammeColumns, key: String): Programme? {
        val title = c.str(cols.title)?.takeIf { it.isNotBlank() } ?: return null
        val season = c.str(cols.season)
        val episode = c.str(cols.episode)
        val number = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" }).joinToString(" ")
        val detail = listOf(number, c.str(cols.episodeTitle) ?: "").filter { it.isNotBlank() }.joinToString(" · ")
        val poster = c.str(cols.poster)
        val art = poster ?: c.str(cols.thumb)
        // 4 is 2:3 and 5 the movie-poster shape; Stremio sends posters.
        val aspect = if (poster != null) c.long(cols.posterAspect) else c.long(cols.thumbAspect)
        return Programme(
            key = key,
            title = title,
            detail = detail,
            position = c.long(cols.position) ?: 0L,
            duration = c.long(cols.duration) ?: 0L,
            art = art,
            portrait = aspect == 4L || aspect == 5L,
            intent = c.str(cols.intent),
        )
    }

    private fun Cursor.str(index: Int): String? = if (index >= 0 && !isNull(index)) getString(index) else null
    private fun Cursor.long(index: Int): Long? = if (index >= 0 && !isNull(index)) getLong(index) else null

    // ------------------------------------------------------------------ artwork

    /** Decoded artwork, bounded by bytes (RGB_565 posters are about 0.2 MB each). */
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** The backdrop glow and colours made from each poster. */
    private val glows = LruCache<String, Pair<Bitmap, Mood>>(12)
    private val loading = HashSet<String>()
    /** Addresses that failed to load, and when. Drawing asks on every frame, so each waits a minute before another try. */
    private val failed = HashMap<String, Long>()

    private fun recentlyFailed(uri: String) = failed[uri]?.let { SystemClock.uptimeMillis() - it < 60_000L } == true

    /** The artwork if loaded; otherwise starts loading it (while Telum is in front) and returns null. */
    fun art(uri: String, forMusic: Boolean = false): Bitmap? {
        fun allowed() = if (forMusic) prefs.musicOn else enabled
        if (!allowed()) return null
        memory.get(uri)?.let { return it }
        if (!visible || recentlyFailed(uri) || !loading.add(uri)) return null
        val epoch = generation.get()
        artIo.execute {
            if (generation.get() != epoch) return@execute
            val bmp = try { load(uri, epoch = epoch, allowed = ::allowed) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            val glow = bmp?.let { try { Art.glow(it) to Palette.moodOf(it) } catch (_: Exception) { null } }
            main.post {
                if (generation.get() != epoch || !visible) return@post
                loading.remove(uri)
                if (!allowed()) return@post
                if (bmp != null) {
                    memory.put(uri, bmp)
                    glow?.let { glows.put(uri, it) }
                    onChange?.invoke()
                } else {
                    failed[uri] = SystemClock.uptimeMillis()
                }
            }
        }
        return null
    }

    fun glow(uri: String): Pair<Bitmap, Mood>? = glows.get(uri)

    // ------------------------------------------------------------------ artist photos (opt-in)

    /** A downloaded artist photo: pre-shaded for the hero backdrop, and unshaded for the dim display. */
    class ArtistPhoto(val shaded: Bitmap, val plain: Bitmap)

    /** Pre-shaded photo + full-res unshaded dim-display copy (up to 1920 x 1080 ARGB_8888, <= 16.6 MB per artist). */
    private val photos = object : LruCache<String, ArtistPhoto>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ArtistPhoto) = value.shaded.byteCount + value.plain.byteCount
    }
    /** Artist name to photo address, or "" when the lookup found none; kept while Telum runs. */
    private val photoUrls = HashMap<String, String>()
    /** Fanart.tv image URL to TheAudioDB 720p fallback, used if the Fanart.tv download or decode fails. */
    private val photoFallbacks = HashMap<String, String>()
    private val looking = HashSet<String>()
    private val photoLoading = HashSet<String>()
    /** Non-null when Fanart.tv returned 401/403 for this exact key, avoiding repeated auth errors. */
    private var fanartKeyRejected: String? = null

    private class ArtistLookupResult(
        val url: String?,
        val fallbackUrl: String? = null,
        val transient: Boolean = false,
        val fanartRejected: Boolean = false,
    )

    private fun activeFanartApiKey(): String = FanartTv.resolveApiKey(prefs.fanartApiKey, BuildConfig.FANART_API_KEY)

    fun fanartStatusLabel(): String {
        val active = activeFanartApiKey()
        if (active.isNotEmpty() && active == fanartKeyRejected) return "Rejected"
        return FanartTv.keyStatusLabel(prefs.fanartApiKey, BuildConfig.FANART_API_KEY)
    }

    /** True while an artist photo lookup or image download for [artist] is actively in flight. */
    fun artistPhotoPending(artist: String): Boolean {
        if (!prefs.artistPhotos || !prefs.musicOn || artist.isEmpty() || !visible) return false
        val url = photoUrls[artist] ?: return looking.contains(artist)
        if (url.isEmpty()) return false
        return photos.get(url) == null && photoLoading.contains(url)
    }

    /**
     * The address of a wide (16:9) photo of [artist], if one is known; otherwise starts a lookup
     * on TheAudioDB (and Fanart.tv for 1080p backdrops when an API key is configured) and returns
     * null. Used only when the user has turned on artist photos.
     */
    fun artistPhotoUrl(artist: String): String? {
        if (!prefs.artistPhotos || !prefs.musicOn) return null
        photoUrls[artist]?.let { return it.ifEmpty { null } }
        val failKey = "artist:$artist"
        if (!visible || recentlyFailed(failKey) || !looking.add(artist)) return null
        val epoch = generation.get()
        val artEpoch = artistGen.get()
        val configuredKey = activeFanartApiKey()
        val fanartKey = if (configuredKey.isNotEmpty() && configuredKey != fanartKeyRejected) configuredKey else ""
        val fanartClientKey = if (fanartKey.isNotEmpty()) FanartTv.sanitizeKey(BuildConfig.FANART_CLIENT_KEY) else ""
        artIo.execute {
            if (generation.get() != epoch || artistGen.get() != artEpoch) return@execute
            val result = if (prefs.artistPhotos && prefs.musicOn) {
                try {
                    lookUpArtist(artist, fanartKey, fanartClientKey)
                } catch (_: Exception) {
                    ArtistLookupResult(null, transient = true, fanartRejected = false)
                }
            } else {
                ArtistLookupResult(null, transient = true, fanartRejected = false)
            }
            main.post {
                if (generation.get() != epoch || artistGen.get() != artEpoch || !visible) return@post
                looking.remove(artist)
                if (!prefs.artistPhotos || !prefs.musicOn) return@post
                if (result.fanartRejected && fanartKey.isNotEmpty()) fanartKeyRejected = fanartKey
                if (result.transient) {
                    failed[failKey] = SystemClock.uptimeMillis()
                } else {
                    photoUrls[artist] = result.url ?: ""
                    if (result.url != null && result.fallbackUrl != null) {
                        photoFallbacks[result.url] = result.fallbackUrl
                    }
                }
                onChange?.invoke()
            }
        }
        return null
    }

    private fun lookUpArtist(artist: String, fanartKey: String, fanartClientKey: String): ArtistLookupResult {
        // TheAudioDB's public key; its free tier allows 30 requests a minute.
        val q = URLEncoder.encode(artist, "UTF-8")
        val adb = fetch("https://www.theaudiodb.com/api/v1/json/123/search.php?s=$q")
        if (adb.code != 200 || adb.body == null) {
            return ArtistLookupResult(null, transient = true)
        }
        val root = JSONObject(String(adb.body))
        // A real miss returns {"artists":null}; an error body without "artists" is transient.
        if (!root.has("artists")) return ArtistLookupResult(null, transient = true)
        val a = root.optJSONArray("artists")?.optJSONObject(0)
            ?: return ArtistLookupResult(null)
        // Only a clear match: a photo of the wrong artist is worse than none.
        fun norm(s: String) = s.lowercase().removePrefix("the ").filter { it.isLetterOrDigit() }
        if (norm(a.optString("strArtist")) != norm(artist)) {
            return ArtistLookupResult(null)
        }
        // "Fanart" is TheAudioDB's 16:9 artist photo (1280 x 720), used directly or as fallback.
        val audioDbUrl = listOf("strArtistFanart", "strArtistFanart2", "strArtistFanart3", "strArtistFanart4")
            .map { a.optString(it, "") }.firstOrNull { it.startsWith("https://") }
        val mbid = a.optString("strMusicBrainzID", "").trim()
        var fanartRejected = false
        var fanartTransient = false
        if (fanartKey.isNotEmpty() && FanartTv.isValidMbid(mbid)) {
            val headers = HashMap<String, String>(2)
            headers["api-key"] = fanartKey
            if (fanartClientKey.isNotEmpty()) headers["client-key"] = fanartClientKey
            try {
                val res = fetch("https://webservice.fanart.tv/v3/music/$mbid", headers)
                val picked = if (res.code == 200 && res.body != null) parseFanartBackgrounds(String(res.body)) else null
                when (FanartTv.classifyResponse(res.code, picked)) {
                    FanartTv.ResponseKind.FOUND ->
                        return ArtistLookupResult(picked, fallbackUrl = audioDbUrl)
                    FanartTv.ResponseKind.REJECTED -> fanartRejected = true
                    FanartTv.ResponseKind.TRANSIENT -> fanartTransient = true
                    FanartTv.ResponseKind.NOT_FOUND -> {}
                }
            } catch (_: Exception) {
                fanartTransient = true
            }
        }
        // If Fanart.tv failed transiently while TheAudioDB had a 720p photo, pin the working 720p
        // photo for this run (reset by restart or re-saving the key) rather than flashing empty.
        if (audioDbUrl != null) return ArtistLookupResult(audioDbUrl, fanartRejected = fanartRejected)
        return ArtistLookupResult(null, transient = fanartTransient, fanartRejected = fanartRejected)
    }

    private fun parseFanartBackgrounds(body: String): String? {
        val root = JSONObject(body)
        fun candidates(key: String): List<FanartTv.Candidate> {
            val arr = root.optJSONArray(key) ?: return emptyList()
            return List(arr.length()) { i ->
                val obj = arr.optJSONObject(i)
                FanartTv.Candidate(
                    url = obj?.optString("url", "") ?: "",
                    likes = FanartTv.parseLikes(obj?.opt("likes")),
                )
            }
        }
        return FanartTv.pickBackground(candidates("artistbackground"), candidates("artist4kbackground"))
    }

    /** A full-screen artist photo if loaded; otherwise starts loading it and returns null. */
    fun photo(url: String): ArtistPhoto? {
        if (!prefs.artistPhotos || !prefs.musicOn) return null
        photos.get(url)?.let { return it }
        if (!visible || recentlyFailed(url) || !photoLoading.add(url)) return null
        val epoch = generation.get()
        val artEpoch = artistGen.get()
        val alive = { generation.get() == epoch && artistGen.get() == artEpoch }
        artIo.execute {
            if (!alive()) return@execute
            val photo = try {
                load(url, PhotoFit.MAX_WIDTH, epoch, config = Bitmap.Config.ARGB_8888, isAlive = alive) {
                    prefs.artistPhotos && prefs.musicOn
                }?.let { preparePhoto(it) }
            } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            main.post {
                if (!alive() || !visible) return@post
                photoLoading.remove(url)
                if (!prefs.artistPhotos || !prefs.musicOn) return@post
                if (photo != null) {
                    photos.put(url, photo)
                    photoFallbacks.remove(url)
                } else {
                    failed[url] = SystemClock.uptimeMillis()
                    photoFallbacks.remove(url)?.let { fb ->
                        photoUrls.entries.filter { it.value == url }.forEach { it.setValue(fb) }
                    }
                }
                onChange?.invoke()
            }
        }
        return null
    }

    private fun preparePhoto(b: Bitmap): ArtistPhoto {
        // Shade from the full-resolution source before fitPlain may scale down non-16:9 images.
        val shaded = fitAndShadePhoto(b)
        val plain = fitPlain(b)
        return ArtistPhoto(shaded, plain)
    }

    /** Full-resolution unshaded 32-bit copy for the dim music display, bounded to 1920 x 1080. */
    private fun fitPlain(b: Bitmap): Bitmap {
        if (b.width <= PhotoFit.MAX_WIDTH && b.height <= PhotoFit.MAX_HEIGHT &&
            b.config == Bitmap.Config.ARGB_8888 && !b.hasAlpha()
        ) {
            return b
        }
        val k = minOf(1f, PhotoFit.MAX_WIDTH.toFloat() / b.width, PhotoFit.MAX_HEIGHT.toFloat() / b.height)
        val w = (b.width * k).toInt().coerceAtLeast(1)
        val h = (b.height * k).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.BLACK)
        cv.drawBitmap(b, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        out.setHasAlpha(false)
        b.recycle()
        return out
    }

    /**
     * Fits a downloaded artist photo to 16:9 within 1920 x 1080 as opaque 32-bit ARGB_8888 and
     * bakes the three static legibility scrims in once off the UI thread with 8-bit dithering.
     */
    private fun fitAndShadePhoto(source: Bitmap): Bitmap {
        val fit = PhotoFit.of(source.width, source.height)
        val out = Bitmap.createBitmap(fit.width, fit.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.BLACK)
        cv.drawBitmap(
            source,
            Rect(fit.cropLeft, fit.cropTop, fit.cropRight, fit.cropBottom),
            Rect(0, 0, fit.width, fit.height),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val p = Paint(Paint.DITHER_FLAG)
        val leftW = fit.leftScrimWidth
        p.shader = LinearGradient(
            0f, 0f, leftW, 0f,
            intArrayOf(0xC0000000.toInt(), 0x60000000, 0x00000000),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        cv.drawRect(0f, 0f, ceil(leftW).coerceAtMost(w), h, p)
        val bottomTop = fit.bottomScrimTop
        p.shader = LinearGradient(
            0f, bottomTop, 0f, h,
            intArrayOf(0x00000000, 0x99000000.toInt(), 0xE6000000.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        cv.drawRect(0f, floor(bottomTop).coerceAtLeast(0f), w, h, p)
        val topH = fit.topScrimHeight
        p.shader = LinearGradient(
            0f, 0f, 0f, topH,
            intArrayOf(0x80000000.toInt(), 0x00000000),
            null, Shader.TileMode.CLAMP,
        )
        cv.drawRect(0f, 0f, w, ceil(topH).coerceAtMost(h), p)
        out.setHasAlpha(false)
        return out
    }

    private fun load(
        uri: String,
        maxPx: Int = ART_PX,
        epoch: Long,
        config: Bitmap.Config = Bitmap.Config.RGB_565,
        isAlive: () -> Boolean = { generation.get() == epoch },
        allowed: () -> Boolean = { true },
    ): Bitmap? {
        if (!isAlive() || !allowed()) return null
        val u = Uri.parse(uri)
        val bytes: ByteArray = when (u.scheme) {
            "https" -> fromDisk(uri) ?: download(uri)?.also { toDisk(uri, it, isAlive, allowed) } ?: return null
            "content", "android.resource" -> context.contentResolver.openInputStream(u)?.use { readArtworkBytes(it) } ?: return null
            else -> return null // Android blocks plain http for this app.
        }
        if (!isAlive() || !allowed()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = config
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private class FetchResult(val code: Int, val body: ByteArray?)

    private fun fetch(uri: String, headers: Map<String, String> = emptyMap()): FetchResult {
        val c = URL(uri).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 8000
        // Never forward API key headers across an unexpected redirect.
        if (headers.isNotEmpty()) c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Telum-TV-Launcher")
        for ((k, v) in headers) c.setRequestProperty(k, v)
        try {
            val code = c.responseCode
            if (code != 200) return FetchResult(code, null)
            if (c.contentLengthLong > 6L * 1024 * 1024) return FetchResult(code, null)
            return FetchResult(code, c.inputStream.use { readArtworkBytes(it) })
        } finally {
            c.disconnect()
        }
    }

    private fun download(uri: String): ByteArray? = fetch(uri).body

    private fun diskFile(uri: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "watching"), hash)
    }

    private fun fromDisk(uri: String): ByteArray? = synchronized(diskLock) {
        diskFile(uri).takeIf { it.exists() }?.let {
            it.setLastModified(System.currentTimeMillis())
            it.inputStream().use { input -> readArtworkBytes(input) }
        }
    }

    /** Keeps the newest [DISK_FILES] downloads (a few MB of posters). */
    private fun toDisk(uri: String, bytes: ByteArray, isAlive: () -> Boolean, allowed: () -> Boolean) = synchronized(diskLock) {
        if (!isAlive() || !allowed()) return@synchronized
        val f = diskFile(uri)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        val files = f.parentFile?.listFiles() ?: return@synchronized
        if (files.size > DISK_FILES) files.sortedBy { it.lastModified() }.take(files.size - DISK_FILES).forEach { it.delete() }
    }

    fun close() {
        stop()
        io.shutdownNow()
        artIo.shutdownNow()
    }
}
