package dev.telum.launcher

import java.util.Random
import kotlin.math.abs

/**
 * Pure-JVM check for [Art.boxBlur]: verifies bit-exact sliding-window parity against a naive
 * O(w*h*r) integer reference and numerical/visual parity against the previous O(w*h*r) float
 * implementation across opaque, semi-transparent, edge-clamped, and all-transparent inputs, then
 * measures before-vs-after kernel speedup.
 */
fun main() {
    // 1. Opaque (Art.wash dimensions: 96x54, r=4, repeats=3) + solid invariance.
    val solid = IntArray(96 * 54) { 0xFF3A7BD5.toInt() }
    val solidOut = solid.copyOf()
    Art.boxBlur(solidOut, 96, 54, 4, repeats = 3)
    check(solidOut.contentEquals(solid)) { "Solid opaque image changed under boxBlur" }

    val opaque = makeOpaquePattern(96, 54, seed = 42L)
    val opaqueStats = verifyParity("opaque 96x54 r=4 x3", opaque, 96, 54, 4, repeats = 3, maxAlphaDiff = 0, maxRgbDiff = 1)

    // 2. Semi-transparent: transparent edges must not darken adjacent colours.
    val island = IntArray(64 * 36)
    for (y in 12 until 24) {
        for (x in 22 until 42) {
            island[y * 64 + x] = 0xFFFF0000.toInt()
        }
    }
    val islandFast = island.copyOf()
    Art.boxBlur(islandFast, 64, 36, 3, repeats = 3)
    var sawSemiTransparent = false
    for (c in islandFast) {
        val a = c ushr 24
        if (a > 0) {
            if (a < 255) sawSemiTransparent = true
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            check(r == 255 && g == 0 && b == 0) {
                "Transparent edge darkened colour: argb=0x${c.toUInt().toString(16)}"
            }
        }
    }
    check(sawSemiTransparent) { "Expected semi-transparent fringe around blurred island" }
    // Note: across 6 separable passes (3 repeats x 2), the legacy 32-bit float division drifts
    // slightly downward (e.g. 254.99997f.toInt() -> 254 -> 253 -> 252) while integer math stays exact.
    verifyParity("semi-transparent island 64x36 r=3 x3", island, 64, 36, 3, repeats = 3, maxAlphaDiff = 1, maxRgbDiff = 4)

    val semi = makeSemiTransparentPattern(64, 36, seed = 99L)
    val semiStats = verifyParity("semi-transparent random 64x36 r=3 x3", semi, 64, 36, 3, repeats = 3, maxAlphaDiff = 1, maxRgbDiff = 4)

    // 3. Edge-clamped: corners and small dimensions where r >= w or r >= h.
    for ((w, h, r) in listOf(
        Triple(1, 1, 3),
        Triple(1, 5, 4),
        Triple(5, 1, 4),
        Triple(2, 2, 3),
        Triple(3, 5, 4),
        Triple(5, 3, 4),
        Triple(16, 9, 4),
    )) {
        val smallOpaque = makeOpaquePattern(w, h, seed = (w * 31 + h).toLong())
        verifyParity("edge-clamped opaque ${w}x${h} r=$r x3", smallOpaque, w, h, r, repeats = 3, maxAlphaDiff = 0, maxRgbDiff = 1)
        val smallSemi = makeSemiTransparentPattern(w, h, seed = (w * 97 + h).toLong())
        verifyParity("edge-clamped semi ${w}x${h} r=$r x3", smallSemi, w, h, r, repeats = 3, maxAlphaDiff = 1, maxRgbDiff = 4)
    }

    val corners = IntArray(20 * 12)
    corners[0] = 0xFF20E040.toInt()
    corners[19] = 0x80F03010.toInt()
    corners[11 * 20] = 0xC01050F0.toInt()
    corners[11 * 20 + 19] = 0xFFFFD020.toInt()
    verifyParity("corner-clamped 20x12 r=4 x3", corners, 20, 12, 4, repeats = 3, maxAlphaDiff = 1, maxRgbDiff = 4)

    // 4. All-transparent: both zeroed and non-zero RGB with alpha=0 must stay zero.
    for (fill in intArrayOf(0x00000000, 0x00ABCDEF)) {
        val clear = IntArray(64 * 36) { fill }
        val fastClear = clear.copyOf()
        val refClear = clear.copyOf()
        Art.boxBlur(fastClear, 64, 36, 3, repeats = 3)
        referenceFloatBoxBlur(refClear, 64, 36, 3, repeats = 3)
        check(fastClear.all { it == 0 } && fastClear.contentEquals(refClear)) {
            "All-transparent input (0x${fill.toUInt().toString(16)}) did not stay zero"
        }
    }

    // 5. Multi-repeat with reused scratch matches separate single-repeat passes; no-op guards work.
    val multi = semi.copyOf()
    val stepped = semi.copyOf()
    val sharedScratch = IntArray(64 * 36)
    Art.boxBlur(multi, 64, 36, 3, repeats = 3)
    repeat(3) { Art.boxBlur(stepped, 64, 36, 3, repeats = 1, scratch = sharedScratch) }
    check(multi.contentEquals(stepped)) { "Multi-repeat boxBlur differed from repeated single passes" }

    val untouched = semi.copyOf()
    Art.boxBlur(untouched, 64, 36, 0, repeats = 3)
    Art.boxBlur(untouched, 64, 36, 3, repeats = 0)
    check(untouched.contentEquals(semi)) { "Zero radius or zero repeats modified input" }

    // 6. Kernel speedup measurement on Art.wash (96x54 r=4 x3) and Art.glow (64x36 r=3 x3).
    val washBench = benchmark("wash 96x54 r=4 x3", opaque, 96, 54, 4, repeats = 3)
    val glowBench = benchmark("glow 64x36 r=3 x3", semi, 64, 36, 3, repeats = 3)
    check(washBench.afterNs < washBench.beforeNs) {
        "Expected optimized wash blur (${washBench.afterNs} ns) to beat reference (${washBench.beforeNs} ns)"
    }
    check(glowBench.afterNs < glowBench.beforeNs) {
        "Expected optimized glow blur (${glowBench.afterNs} ns) to beat reference (${glowBench.beforeNs} ns)"
    }

    println(
        "Art.boxBlur checks passed: exact sliding-window parity; " +
            "vs legacy float opaque maxDiff=(a=${opaqueStats.maxA}, rgb=${opaqueStats.maxRgb}), " +
            "semi maxDiff=(a=${semiStats.maxA}, rgb=${semiStats.maxRgb}); " +
            "wash ${washBench.summary()}; glow ${glowBench.summary()}"
    )
}

private data class DiffStats(val maxA: Int, val maxRgb: Int)

private data class BenchResult(val label: String, val beforeNs: Long, val afterNs: Long, val iterations: Int) {
    fun summary(): String {
        val beforeUs = beforeNs.toDouble() / iterations / 1_000.0
        val afterUs = afterNs.toDouble() / iterations / 1_000.0
        val speedup = beforeNs.toDouble() / afterNs.toDouble()
        return "%.1f us -> %.1f us (%.2fx)".format(beforeUs, afterUs, speedup)
    }
}

private fun verifyParity(
    name: String,
    input: IntArray,
    w: Int,
    h: Int,
    r: Int,
    repeats: Int,
    maxAlphaDiff: Int,
    maxRgbDiff: Int,
): DiffStats {
    val exactRef = input.copyOf()
    val floatRef = input.copyOf()
    val fast = input.copyOf()
    referenceExactIntBoxBlur(exactRef, w, h, r, repeats)
    referenceFloatBoxBlur(floatRef, w, h, r, repeats)
    Art.boxBlur(fast, w, h, r, repeats)

    check(fast.contentEquals(exactRef)) { "$name differed from naive O(w*h*r) exact integer reference" }

    var worstA = 0
    var worstRgb = 0
    for (i in floatRef.indices) {
        val rc = floatRef[i]
        val fc = fast[i]
        val ra = rc ushr 24
        val fa = fc ushr 24
        val da = abs(ra - fa)
        if (da > worstA) worstA = da
        if (ra > 0 || fa > 0) {
            val dr = abs(((rc ushr 16) and 0xFF) - ((fc ushr 16) and 0xFF))
            val dg = abs(((rc ushr 8) and 0xFF) - ((fc ushr 8) and 0xFF))
            val db = abs((rc and 0xFF) - (fc and 0xFF))
            val dRgb = maxOf(dr, dg, db)
            if (dRgb > worstRgb) worstRgb = dRgb
        }
    }
    check(worstA <= maxAlphaDiff && worstRgb <= maxRgbDiff) {
        "$name parity exceeded threshold: maxA=$worstA (limit $maxAlphaDiff), maxRgb=$worstRgb (limit $maxRgbDiff)"
    }
    return DiffStats(worstA, worstRgb)
}

private fun benchmark(label: String, template: IntArray, w: Int, h: Int, r: Int, repeats: Int): BenchResult {
    val warmup = 300
    val iterations = 1500
    val work = IntArray(template.size)
    var sink = 0

    repeat(warmup) {
        template.copyInto(work)
        referenceFloatBoxBlur(work, w, h, r, repeats)
        sink = sink xor work[it % work.size]
        template.copyInto(work)
        Art.boxBlur(work, w, h, r, repeats)
        sink = sink xor work[it % work.size]
    }

    val t0 = System.nanoTime()
    repeat(iterations) {
        template.copyInto(work)
        referenceFloatBoxBlur(work, w, h, r, repeats)
        sink = sink xor work[it % work.size]
    }
    val beforeNs = System.nanoTime() - t0

    val t1 = System.nanoTime()
    repeat(iterations) {
        template.copyInto(work)
        Art.boxBlur(work, w, h, r, repeats)
        sink = sink xor work[it % work.size]
    }
    val afterNs = System.nanoTime() - t1

    if (sink == Int.MIN_VALUE) println("sink=$sink")
    return BenchResult(label, beforeNs, afterNs, iterations)
}

/** Naive O(w*h*r) exact integer reference verifying sliding-window and edge-clamp math. */
private fun referenceExactIntBoxBlur(px: IntArray, w: Int, h: Int, r: Int, repeats: Int) {
    val tmp = IntArray(px.size)
    repeat(repeats) {
        fun pass(src: IntArray, dst: IntArray, horizontal: Boolean) {
            val lines = if (horizontal) h else w
            val len = if (horizontal) w else h
            val n = 2 * r + 1
            for (line in 0 until lines) {
                for (i in 0 until len) {
                    var sumA = 0
                    var sumR = 0
                    var sumG = 0
                    var sumB = 0
                    for (k in -r..r) {
                        val j = (i + k).coerceIn(0, len - 1)
                        val c = if (horizontal) src[line * w + j] else src[j * w + line]
                        val a = c ushr 24
                        sumA += a
                        sumR += ((c ushr 16) and 0xFF) * a
                        sumG += ((c ushr 8) and 0xFF) * a
                        sumB += (c and 0xFF) * a
                    }
                    val out = if (sumA > 0) {
                        ((sumA / n) shl 24) or ((sumR / sumA) shl 16) or ((sumG / sumA) shl 8) or (sumB / sumA)
                    } else 0
                    if (horizontal) dst[line * w + i] = out else dst[i * w + line] = out
                }
            }
        }
        pass(px, tmp, true)
        pass(tmp, px, false)
    }
}

/** Exact pure-JVM port of the previous O(w*h*r) float Art.boxBlur implementation. */
private fun referenceFloatBoxBlur(px: IntArray, w: Int, h: Int, r: Int, repeats: Int) {
    repeat(repeats) {
        val tmp = IntArray(px.size)
        fun pass(src: IntArray, dst: IntArray, horizontal: Boolean) {
            val lines = if (horizontal) h else w
            val len = if (horizontal) w else h
            for (line in 0 until lines) {
                for (i in 0 until len) {
                    var a = 0f
                    var rr = 0f
                    var g = 0f
                    var b = 0f
                    var n = 0
                    for (k in -r..r) {
                        val j = (i + k).coerceIn(0, len - 1)
                        val c = if (horizontal) src[line * w + j] else src[j * w + line]
                        val ca = (c ushr 24) / 255f
                        a += ca
                        rr += ((c ushr 16) and 0xFF) * ca
                        g += ((c ushr 8) and 0xFF) * ca
                        b += (c and 0xFF) * ca
                        n++
                    }
                    val outA = a / n
                    val c = if (a > 0f) {
                        (((outA * 255).toInt() and 0xFF) shl 24) or
                            (((rr / a).toInt() and 0xFF) shl 16) or
                            (((g / a).toInt() and 0xFF) shl 8) or
                            ((b / a).toInt() and 0xFF)
                    } else 0
                    if (horizontal) dst[line * w + i] = c else dst[i * w + line] = c
                }
            }
        }
        pass(px, tmp, true)
        pass(tmp, px, false)
    }
}

private fun makeOpaquePattern(w: Int, h: Int, seed: Long): IntArray {
    val rnd = Random(seed)
    return IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val r = if (x < w / 2) (x * 255 / maxOf(1, w - 1)) else rnd.nextInt(256)
        val g = if (y < h / 2) (y * 255 / maxOf(1, h - 1)) else rnd.nextInt(256)
        val b = rnd.nextInt(256)
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

private fun makeSemiTransparentPattern(w: Int, h: Int, seed: Long): IntArray {
    val rnd = Random(seed)
    return IntArray(w * h) {
        val a = if (rnd.nextInt(10) < 3) 0 else rnd.nextInt(256)
        val r = rnd.nextInt(256)
        val g = rnd.nextInt(256)
        val b = rnd.nextInt(256)
        (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
