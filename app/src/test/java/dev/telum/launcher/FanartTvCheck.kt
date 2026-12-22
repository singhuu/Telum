package dev.telum.launcher

/** Pure JVM checks for Fanart.tv MBID validation, URL normalization, selection, and key handling. */
fun main() {
    // MBID validation: strict UUID only (prevents path/query injection).
    check(FanartTv.isValidMbid("6897b46a-9236-4480-9ed7-300f6b85d62f"))
    check(FanartTv.isValidMbid("  5B11F4CE-A62D-471E-81FC-A69A8278C7DA  "))
    check(!FanartTv.isValidMbid(""))
    check(!FanartTv.isValidMbid("6897b46a-9236-4480-9ed7-300f6b85d62"))
    check(!FanartTv.isValidMbid("6897b46a-9236-4480-9ed7-300f6b85d62g"))
    check(!FanartTv.isValidMbid("../6897b46a-9236-4480-9ed7-300f6b85d62f"))
    check(!FanartTv.isValidMbid("6897b46a-9236-4480-9ed7-300f6b85d62f?api_key=x"))

    // URL normalization: Fanart.tv asset hosts only, HTTP upgraded to HTTPS, other hosts/schemes rejected.
    check(FanartTv.normalizeUrl("https://assets.fanart.tv/fanart/music/a.jpg") == "https://assets.fanart.tv/fanart/music/a.jpg")
    check(FanartTv.normalizeUrl("https://images.fanart.tv/fanart/music/a.jpg") == "https://images.fanart.tv/fanart/music/a.jpg")
    check(FanartTv.normalizeUrl("http://assets.fanart.tv/fanart/music/a.jpg") == "https://assets.fanart.tv/fanart/music/a.jpg")
    check(FanartTv.normalizeUrl("HTTP://IMAGES.FANART.TV/fanart/music/a.jpg") == "https://IMAGES.FANART.TV/fanart/music/a.jpg")
    check(FanartTv.normalizeUrl("https://example.com/a.jpg") == null)
    check(FanartTv.normalizeUrl("http://example.com/a.jpg") == null)
    check(FanartTv.normalizeUrl("javascript:alert(1)") == null)
    check(FanartTv.normalizeUrl("   ") == null)

    // HTTP response classification: 200 found/empty, 401/403 rejected, 404 miss, 429/5xx transient.
    check(FanartTv.classifyResponse(200, "https://assets.fanart.tv/a.jpg") == FanartTv.ResponseKind.FOUND)
    check(FanartTv.classifyResponse(200, null) == FanartTv.ResponseKind.NOT_FOUND)
    check(FanartTv.classifyResponse(401, null) == FanartTv.ResponseKind.REJECTED)
    check(FanartTv.classifyResponse(403, null) == FanartTv.ResponseKind.REJECTED)
    check(FanartTv.classifyResponse(404, null) == FanartTv.ResponseKind.NOT_FOUND)
    check(FanartTv.classifyResponse(429, null) == FanartTv.ResponseKind.TRANSIENT)
    check(FanartTv.classifyResponse(503, null) == FanartTv.ResponseKind.TRANSIENT)

    // Likes parsing.
    check(FanartTv.parseLikes("4") == 4)
    check(FanartTv.parseLikes(" 12 ") == 12)
    check(FanartTv.parseLikes(7) == 7)
    check(FanartTv.parseLikes(-3) == 0)
    check(FanartTv.parseLikes("bad") == 0)
    check(FanartTv.parseLikes(null) == 0)

    // Selection: prefers 1080p highest likes, preserves first on tie, falls back to 4K only when 1080p absent.
    val picked1080 = FanartTv.pickBackground(
        backgrounds1080 = listOf(
            FanartTv.Candidate("http://example.com/ignored.jpg", 99),
            FanartTv.Candidate("https://assets.fanart.tv/a.jpg", 2),
            FanartTv.Candidate("http://assets.fanart.tv/b.jpg", 5),
            FanartTv.Candidate("https://assets.fanart.tv/c.jpg", 5),
        ),
        backgrounds4k = listOf(
            FanartTv.Candidate("https://assets.fanart.tv/4k.jpg", 50),
        ),
    )
    check(picked1080 == "https://assets.fanart.tv/b.jpg")

    val fallback4k = FanartTv.pickBackground(
        backgrounds1080 = listOf(FanartTv.Candidate("http://bad.example/x.jpg", 10)),
        backgrounds4k = listOf(
            FanartTv.Candidate("https://assets.fanart.tv/4k-low.jpg", 1),
            FanartTv.Candidate("http://assets.fanart.tv/4k-high.jpg", 8),
        ),
    )
    check(fallback4k == "https://assets.fanart.tv/4k-high.jpg")
    check(FanartTv.pickBackground(emptyList(), emptyList()) == null)

    // Key sanitization, resolution, and status labels.
    check(FanartTv.sanitizeKey("  abc123def  ") == "abc123def")
    check(FanartTv.sanitizeKey("abc\r\nX-Injected: 1") == "")
    check(FanartTv.sanitizeKey("has space") == "")
    check(FanartTv.resolveApiKey("userkey", "buildkey") == "userkey")
    check(FanartTv.resolveApiKey("", "buildkey") == "buildkey")
    check(FanartTv.resolveApiKey("   ", "") == "")
    check(FanartTv.keyStatusLabel("userkey", "buildkey") == "Custom")
    check(FanartTv.keyStatusLabel("", "buildkey") == "Built-in")
    check(FanartTv.keyStatusLabel("", "") == "Off")

    println("Fanart.tv checks passed.")
}
