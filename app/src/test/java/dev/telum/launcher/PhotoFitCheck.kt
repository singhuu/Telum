package dev.telum.launcher

import kotlin.math.abs

/** Pure JVM checks for artist-photo 16:9 screen fit, scrim geometry, and RGB_565 cache budget. */
fun main() {
    val hd720 = PhotoFit.of(1280, 720)
    check(hd720.matchesSource(1280, 720))
    check(abs(hd720.topScrimHeight * (1920f / 1280f) - 260f) < 0.01f)
    check(abs(hd720.leftScrimWidth - 1280f * 0.65f) < 0.01f)
    check(abs(hd720.bottomScrimTop - 720f * 0.4f) < 0.01f)

    val fhd = PhotoFit.of(1920, 1080)
    check(fhd.matchesSource(1920, 1080))
    check(abs(fhd.topScrimHeight - 260f) < 0.01f)
    // Shaded (up to 1920 x 1080 RGB_565) + unshaded dim copy (up to 960 x 540 RGB_565) fits in 6 MB.
    check(fhd.width * fhd.height * 2 + 960 * 540 * 2 <= 6 * 1024 * 1024)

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
    check(oddLarge.width * oddLarge.height * 2 + 960 * 540 * 2 <= 6 * 1024 * 1024)

    println("Photo fit checks passed.")
}
