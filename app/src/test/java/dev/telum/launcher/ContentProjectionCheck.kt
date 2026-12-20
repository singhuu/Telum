package dev.telum.launcher

import java.io.ByteArrayInputStream

/** Pure TV provider projection and stream-cap checks for Content.kt. No Android runtime required. */
fun main() {
    // Projections have no duplicates and cover every column read by Content.read() and programme().
    for (proj in listOf(WATCH_NEXT_PROJECTION, CHANNELS_PROJECTION, PREVIEW_PROGRAMS_PROJECTION)) {
        check(proj.size == proj.toSet().size) { "Duplicate column in projection: ${proj.toList()}" }
    }
    check(setOf(
        "_id", "package_name", "watch_next_type", "last_engagement_time_utc_millis",
        "title", "season_display_number", "episode_display_number", "episode_title",
        "poster_art_uri", "thumbnail_uri", "poster_art_aspect_ratio", "thumbnail_aspect_ratio",
        "last_playback_position_millis", "duration_millis", "intent_uri",
    ) == WATCH_NEXT_PROJECTION.toSet())
    check(CHANNELS_PROJECTION.toSet() == setOf("_id", "package_name", "type", "display_name"))
    check(setOf(
        "_id", "channel_id", "browsable", "weight",
        "title", "season_display_number", "episode_display_number", "episode_title",
        "poster_art_uri", "thumbnail_uri", "poster_art_aspect_ratio", "thumbnail_aspect_ratio",
        "last_playback_position_millis", "duration_millis", "intent_uri",
    ) == PREVIEW_PROGRAMS_PROJECTION.toSet())

    // Oversized stream guard still enforces the exact byte cap.
    check(readArtworkBytes(ByteArrayInputStream(ByteArray(4)), limit = 4)?.size == 4)
    check(readArtworkBytes(ByteArrayInputStream(ByteArray(5)), limit = 4) == null)
    println("Content projection checks passed: column lists and stream byte guard.")
}
