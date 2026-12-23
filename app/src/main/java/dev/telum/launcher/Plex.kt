package dev.telum.launcher

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

internal const val PLEX_APP = "com.plexapp.android"

/** A code the user enters at plex.tv/link to let Telum in. */
internal class PlexPin(val id: Long, val code: String, val expiresInSeconds: Long)

/** A Plex Media Server the user can reach, with the token for it alone. */
internal class PlexServer(val id: String, val token: String, val addresses: List<String>)

/** [viewedAt] is in seconds, only for ordering the rows of several servers. */
internal class PlexItem(val viewedAt: Long, val programme: Programme)

/** What Plex sends, parsed into the types above. Malformed JSON throws. */
internal object PlexApi {
    private val CONTINUE_HUBS = setOf("home.continue", "home.ondeck")

    fun pin(json: String): PlexPin = JSONObject(json).let { PlexPin(it.getLong("id"), checkNotNull(it.str("code")), it.getLong("expiresIn")) }

    /** Null until the user has entered the code. */
    fun pinToken(json: String): String? = JSONObject(json).str("authToken")

    /** The account's servers with a direct https address, those on the home network first. */
    fun servers(json: String): List<PlexServer> = JSONArray(json).objects().mapNotNull { device ->
        if ("server" !in device.str("provides").orEmpty().split(',')) return@mapNotNull null
        val addresses = device.optJSONArray("connections").objects()
            .filter { !it.optBoolean("relay") }
            .sortedByDescending { it.optBoolean("local") }
            .mapNotNull { it.str("uri") }.filter { it.startsWith("https://") }
            .map { it.removeSuffix("/") }
        PlexServer(
            id = device.str("clientIdentifier") ?: return@mapNotNull null,
            token = device.str("accessToken") ?: return@mapNotNull null,
            addresses = addresses.ifEmpty { return@mapNotNull null },
        )
    }

    /** Films and episodes to continue, in the server's order. The endpoint can return other hubs too. */
    fun continueWatching(json: String, serverId: String, address: String): List<PlexItem> {
        val metadata = JSONObject(json).optJSONObject("MediaContainer")?.optJSONArray("Hub").objects()
            .filter { it.str("hubIdentifier") in CONTINUE_HUBS }
            .flatMap { it.optJSONArray("Metadata").objects() }
        // An unwatched next episode has no view time. It counts as recent as the item after it, so
        // merging with another server doesn't sink it to the end.
        var viewedAt = 0L
        return metadata.asReversed().mapNotNull { m ->
            viewedAt = m.optLong("lastViewedAt", viewedAt)
            programme(m, serverId, address)?.let { PlexItem(viewedAt, it) }
        }.asReversed().distinctBy { it.programme.key }
    }

    /** One server keeps its own order; several are merged, most recently watched first. */
    fun mergeRows(rows: Collection<List<PlexItem>>): List<Programme> {
        val filled = rows.filter { it.isNotEmpty() }
        return (filled.singleOrNull() ?: filled.flatten().sortedByDescending { it.viewedAt }).map { it.programme }
    }

    private fun programme(m: JSONObject, serverId: String, address: String): Programme? {
        val episode = when (m.str("type")) {
            "episode" -> true
            "movie" -> false
            else -> return null
        }
        val id = m.str("ratingKey") ?: return null
        val title = m.str("title")
        val position = m.optLong("viewOffset")
        val poster = (if (episode) m.str("grandparentThumb") ?: m.str("parentThumb") else null) ?: m.str("thumb")
        return Programme(
            key = "plex:$serverId:$id",
            title = (if (episode) m.str("grandparentTitle") else null) ?: title ?: return null,
            detail = if (episode) episodeDetail(m.str("parentIndex"), m.str("index"), title) else "",
            position = position,
            duration = m.optLong("duration"),
            art = poster?.let { art(it, address) },
            portrait = true,
            // The link the Plex app writes into its own Watch Next rows.
            intent = "plex://watch/video?uri=" +
                encode("server://$serverId/com.plexapp.plugins.library/library/metadata/$id") + "&offset=${position / 1000}",
        )
    }

    /** Never holds the token: the address is also the artwork's cache key. */
    private fun art(path: String, address: String): String? = when {
        path.startsWith("/") ->
            "$address/photo/:/transcode?width=280&height=420&minSize=1&upscale=1&format=jpeg&url=${encode(path)}"
        path.startsWith("https://") -> path
        else -> null
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    /** Android's optString gives the text "null" for a JSON null. */
    private fun JSONObject.str(name: String): String? = if (isNull(name)) null else optString(name).ifEmpty { null }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}

/** Where linking has got to. */
sealed interface PlexLink {
    class Code(val code: String) : PlexLink
    object Linked : PlexLink
    object Expired : PlexLink
    object Failed : PlexLink
}

enum class PlexStatus(val label: String) {
    NOT_LINKED("Not linked"),
    LINKED("Linked"),
    /** Linked, but no server answered the last read, or the account has none. */
    OFFLINE("Server offline"),
}

/**
 * The optional Plex link. The Plex app gives Android TV only recommendations, so Telum asks the
 * user's own Plex servers what they're watching. Only requests and parsing leave the main thread.
 * Nothing is logged.
 */
class Plex(private val prefs: Prefs) {

    private companion object {
        const val API = "https://clients.plex.tv/api/v2"
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "telum-plex").apply { priority = Thread.MIN_PRIORITY } }
    private val client by lazy { prefs.plexClient }

    /** Moves on when a read's answers no longer count: a newer read, leaving Home, clearing or unlinking. */
    @Volatile private var generation = 0

    @Volatile private var servers: List<PlexServer> = emptyList()
    /** Each server's last good row. A server that is asleep keeps its row. */
    private val rows = HashMap<String, List<PlexItem>>()
    /** The address that last worked for each server. */
    private val reached = HashMap<String, String>()
    /** A server didn't answer, so its addresses may have changed. */
    private var stale = false
    private var offline = false

    val status: PlexStatus
        get() = when {
            prefs.plexToken == null -> PlexStatus.NOT_LINKED
            offline -> PlexStatus.OFFLINE
            else -> PlexStatus.LINKED
        }

    val items: List<Programme> get() = PlexApi.mergeRows(rows.values)

    /** The token for an address on one of the user's servers; null for any other. Safe on any thread. */
    fun tokenFor(uri: String): String? =
        servers.firstOrNull { server -> server.addresses.any { uri.startsWith("$it/") } }?.token

    /**
     * Gets a code and waits until the user has entered it at plex.tv/link. [update] runs on the
     * main thread. Returns a function that cancels, after which [update] isn't called again.
     */
    fun link(update: (PlexLink) -> Unit): () -> Unit {
        val cancelled = AtomicBoolean()
        fun tell(state: PlexLink, token: String? = null) = main.post {
            if (cancelled.get()) return@post
            if (token != null) prefs.plexToken = token
            update(state)
        }
        io.execute {
            try {
                val pin = PlexApi.pin(request("$API/pins", method = "POST").second)
                val expires = SystemClock.elapsedRealtime() + pin.expiresInSeconds * 1000
                tell(PlexLink.Code(pin.code))
                while (true) {
                    Thread.sleep(2000)
                    if (cancelled.get()) return@execute
                    if (SystemClock.elapsedRealtime() > expires) { tell(PlexLink.Expired); return@execute }
                    // One failed check doesn't end the wait: the code stays good until it expires.
                    val token = try { PlexApi.pinToken(request("$API/pins/${pin.id}").second) } catch (_: Exception) { null }
                    if (token != null) { tell(PlexLink.Linked, token); return@execute }
                }
            } catch (_: Exception) {
                tell(PlexLink.Failed)
            }
        }
        return { cancelled.set(true) }
    }

    /** Reads every server's row. [changed] runs on the main thread as each one answers or fails. */
    fun refresh(changed: () -> Unit) {
        val token = prefs.plexToken ?: return
        val epoch = ++generation
        if (servers.isNotEmpty() && !stale) return readRows(epoch, changed)
        inBackground(epoch, {
            val (code, body) = request("$API/resources?includeHttps=1", token)
            code to if (code == 200) PlexApi.servers(body) else null
        }) { answer ->
            // The user removed Telum from their Plex account.
            if (answer?.first == 401) { forget(); changed(); return@inBackground }
            answer?.second?.let { found ->
                servers = found
                rows.keys.retainAll(found.map { it.id }.toSet())
                stale = false
            }
            readRows(epoch, changed)
        }
    }

    private fun readRows(epoch: Int, changed: () -> Unit) {
        if (servers.isEmpty()) { offline = true; changed(); return }
        var waiting = servers.size
        var answered = false
        for (server in servers) {
            val addresses = server.addresses.sortedByDescending { it == reached[server.id] }
            inBackground(epoch, { readRow(server, addresses, epoch) }) { row ->
                if (row != null) {
                    answered = true
                    offline = false
                    reached[server.id] = row.first
                    rows[server.id] = row.second
                } else {
                    stale = true
                }
                if (--waiting == 0) offline = !answered
                changed()
            }
        }
    }

    /** The first address that answers, with its row; null when none does. */
    private fun readRow(server: PlexServer, addresses: List<String>, epoch: Int): Pair<String, List<PlexItem>>? {
        for (address in addresses) {
            if (epoch != generation) return null
            try {
                val body = request("$address/hubs/continueWatching?count=20", server.token).second
                return address to PlexApi.continueWatching(body, server.id, address)
            } catch (_: Exception) {} // Asleep or not reachable this way: try the next address.
        }
        return null
    }

    /** Hands [work]'s result to the main thread, null if it failed, unless the read no longer counts. */
    private fun <T> inBackground(epoch: Int, work: () -> T?, done: (T?) -> Unit) = io.execute {
        val result = try { work() } catch (_: Exception) { null }
        main.post { if (epoch == generation) done(result) }
    }

    /** Telum is no longer in front: answers still on their way are dropped. */
    fun stop() { generation++ }

    /** Forgets everything read, but not the link. */
    fun clear() {
        stop()
        servers = emptyList()
        rows.clear()
        reached.clear()
        stale = false
        offline = false
    }

    private fun forget() {
        clear()
        prefs.plexToken = null
    }

    /** Unlinks here at once, then asks Plex to sign Telum out. [done] says whether Plex did. */
    fun unlink(done: (Boolean) -> Unit) {
        val token = prefs.plexToken ?: return
        forget()
        io.execute {
            val signedOut = try {
                request("$API/users/signout", token, "DELETE").first in 200..299
            } catch (_: Exception) { false }
            main.post { done(signedOut) }
        }
    }

    fun close() {
        stop()
        io.shutdownNow()
    }

    /**
     * One https request: the status code, and the body when it succeeded. The token goes only in a
     * header, and redirects aren't followed, so no other address can receive it.
     */
    private fun request(url: String, token: String? = null, method: String = "GET"): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpsURLConnection
        c.requestMethod = method
        c.connectTimeout = 3000
        c.readTimeout = 6000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Telum-TV-Launcher")
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("X-Plex-Product", "Telum")
        c.setRequestProperty("X-Plex-Version", BuildConfig.VERSION_NAME)
        c.setRequestProperty("X-Plex-Client-Identifier", client)
        if (token != null) c.setRequestProperty("X-Plex-Token", token)
        try {
            if (method == "POST") { c.doOutput = true; c.outputStream.close() } // An empty body.
            val code = c.responseCode
            val body = if (code in 200..299) c.inputStream.use { readArtworkBytes(it) } else null
            return code to String(body ?: ByteArray(0))
        } finally {
            c.disconnect()
        }
    }
}
