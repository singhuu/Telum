package dev.telum.launcher

import kotlin.math.abs

/** Pure JVM checks for artist-photo 16:9 screen fit, scrim geometry, and ARGB_8888 cache budget. */
fun main() {
    val hd720 = PhotoFit.of(1280, 720)
    check(hd720.matchesSource(1280, 720))
    check(abs(hd720.topScrimHeight * (1920f / 1280f) - 260f) < 0.01f)
    check(abs(hd720.leftScrimWidth - 1280f * 0.65f) < 0.01f)
    check(abs(hd720.bottomScrimTop - 720f * 0.4f) < 0.01f)
    // Three 720p ARGB_8888 pairs (shaded + full-res plain) fit in the 24 MB cache.
    check(3 * (hd720.width * hd720.height * 4 * 2) <= 24 * 1024 * 1024)

    val fhd = PhotoFit.of(1920, 1080)
    check(fhd.matchesSource(1920, 1080))
    check(abs(fhd.topScrimHeight - 260f) < 0.01f)
    // Shaded + full-res unshaded dim copy (both up to 1920 x 1080 ARGB_8888) fit in 24 MB.
    check(fhd.width * fhd.height * 4 * 2 <= 24 * 1024 * 1024)

    val grid = PhotoFit.of(960, 540)
    check(grid.matchesSource(960, 540))
    check(abs(grid.topScrimHeight - 130f) < 0.01f)

    val qhd = PhotoFit.of(2560, 1440)
    check(!qhd.matchesSource(2560, 1440))
    check(qhd == PhotoFit(0, 0, 2560, 1440, 1920, 1080))

    val fourByThree = PhotoFit.of(1280, 960)
    check(!fourByThree.matchesSource(1280, 960))
    check(fourByThree == PhotoFit(0, 120, 1280, 840, 1280, 720))

    val ultraWide = PhotoFit.of(2400, 1000)
    check(!ultraWide.matchesSource(2400, 1000))
    check(ultraWide.width <= 1920 && ultraWide.height == 1000 && ultraWide.cropLeft > 0)

    val offByOne = PhotoFit.of(1280, 721)
    check(!offByOne.matchesSource(1280, 721))
    check(offByOne.width == 1280 && offByOne.height == 720)

    val oddLarge = PhotoFit.of(2559, 1440)
    check(oddLarge.width <= 1920 && oddLarge.height <= 1080)
    check(oddLarge.width * oddLarge.height * 4 * 2 <= 24 * 1024 * 1024)

    // Cross-fade: settling, interrupted turn-back without jump, rapid 3-way switch, and fade to null.
    val cf = PhotoCrossfade<String>()
    check(!cf.update(null, 1f / 60f, fullMotion = true))
    check(cf.current == null && cf.previous == null)

    check(cf.update("A", 1f / 60f, fullMotion = true))
    var frames = 0
    while (cf.update("A", 1f / 60f, fullMotion = true)) { frames++; check(frames < 120) }
    check(cf.current == "A" && cf.previous == null && cf.fade.atRest)

    // Start fading A -> null, then turn back to A mid-fade: A must resume continuously without dropping to 0.
    cf.update(null, 1f / 60f, fullMotion = true)
    repeat(12) { cf.update(null, 1f / 60f, fullMotion = true) }
    val aVisibleBeforeTurnBack = 1f - cf.fade.value
    check(aVisibleBeforeTurnBack in 0.2f..0.8f)
    cf.update("A", 0f, fullMotion = true)
    check(cf.current == "A" && cf.previous == null)
    check(abs(cf.fade.value - aVisibleBeforeTurnBack) < 0.01f)
    frames = 0
    while (cf.update("A", 1f / 60f, fullMotion = true)) { frames++; check(frames < 120) }
    check(cf.previous == null && cf.fade.atRest)

    // Rapid 3-way switch A -> B -> C before halfway keeps the more visible layer (A) as previous.
    cf.update("B", 1f / 60f, fullMotion = true)
    repeat(4) { cf.update("B", 1f / 60f, fullMotion = true) }
    check(cf.fade.value < 0.5f)
    cf.update("C", 1f / 60f, fullMotion = true)
    check(cf.current == "C" && cf.previous == "A")
    frames = 0
    while (cf.update("C", 1f / 60f, fullMotion = true)) { frames++; check(frames < 120) }
    check(cf.current == "C" && cf.previous == null)

    cf.clear()
    check(cf.current == null && cf.previous == null && cf.fade.atRest)

    println("Photo fit checks passed.")
}
