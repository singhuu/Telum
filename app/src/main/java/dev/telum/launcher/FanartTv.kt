package dev.telum.launcher

/**
 * Pure helpers for optional Fanart.tv v3 1080p artist backdrop selection and key handling.
 * Kept free of Android framework types so [FanartTvCheck] can verify every rule on the JVM.
 */
internal object FanartTv {
    data class Candidate(val url: String, val likes: Int)

    enum class ResponseKind { FOUND, NOT_FOUND, REJECTED, TRANSIENT }

    private val MBID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    fun isValidMbid(value: String): Boolean = MBID.matches(value.trim())

    /**
     * Accepts only Fanart.tv asset hosts (`assets.fanart.tv` and `images.fanart.tv`), upgrading
     * plain HTTP to HTTPS because Android blocks cleartext traffic for Telum.
     */
    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith("https://assets.fanart.tv/") -> trimmed
            lower.startsWith("https://images.fanart.tv/") -> trimmed
            lower.startsWith("http://assets.fanart.tv/") -> "https://" + trimmed.substring(7)
            lower.startsWith("http://images.fanart.tv/") -> "https://" + trimmed.substring(7)
            else -> null
        }
    }

    fun classifyResponse(code: Int, pickedUrl: String?): ResponseKind = when {
        code == 200 -> if (pickedUrl != null) ResponseKind.FOUND else ResponseKind.NOT_FOUND
        code == 401 || code == 403 -> ResponseKind.REJECTED
        code == 404 -> ResponseKind.NOT_FOUND
        else -> ResponseKind.TRANSIENT
    }

    fun parseLikes(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt().coerceAtLeast(0)
        is String -> raw.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        else -> 0
    }

    /**
     * Prefers 1920 x 1080 [backgrounds1080] (exact 1:1 match on 1080p TV UI surfaces) and falls
     * back to [backgrounds4k] only when no valid 1080p backdrop exists. Highest likes wins; ties
     * preserve the API's order.
     */
    fun pickBackground(
        backgrounds1080: List<Candidate>,
        backgrounds4k: List<Candidate> = emptyList(),
    ): String? = pickBest(backgrounds1080) ?: pickBest(backgrounds4k)

    private fun pickBest(list: List<Candidate>): String? {
        var bestUrl: String? = null
        var bestLikes = -1
        for (c in list) {
            val url = normalizeUrl(c.url) ?: continue
            val likes = c.likes.coerceAtLeast(0)
            if (likes > bestLikes) {
                bestLikes = likes
                bestUrl = url
            }
        }
        return bestUrl
    }

    /** Trims a pasted key and rejects whitespace/control characters unsafe for HTTP headers. */
    fun sanitizeKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.all { it in '!'..'~' }) trimmed else ""
    }

    fun resolveApiKey(userKey: String, buildKey: String): String =
        sanitizeKey(userKey).ifEmpty { sanitizeKey(buildKey) }

    fun keyStatusLabel(userKey: String, buildKey: String): String = when {
        sanitizeKey(userKey).isNotEmpty() -> "Custom"
        sanitizeKey(buildKey).isNotEmpty() -> "Built-in"
        else -> "Off"
    }
}
