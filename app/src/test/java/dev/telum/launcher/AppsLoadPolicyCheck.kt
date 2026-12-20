package dev.telum.launcher

import java.io.ByteArrayInputStream
import java.io.InputStream

/** Pure app-loading and disk-buffer helpers in Apps.kt. No Android runtime required. */
fun main() {
    // Visible-first filtering skips hidden apps and keeps visible apps in exact display order.
    val ordered = listOf("stremio", "plex", "hidden-a", "smarttube", "hidden-b", "settings")
    val hidden = setOf("hidden-a", "hidden-b", "uninstalled")
    check(visibleInOrder(ordered, hidden) { it } == listOf("stremio", "plex", "smarttube", "settings"))
    check(visibleInOrder(ordered, emptySet()) { it } === ordered)
    check(visibleInOrder(ordered, ordered.toSet()) { it }.isEmpty())
    // Unhiding an app puts it back into the visible load list at its saved slot.
    check(visibleInOrder(ordered, hidden - "hidden-a") { it } ==
        listOf("stremio", "plex", "hidden-a", "smarttube", "settings"))

    // Reusable buffer reads exact payloads across chunked streams and rejects short or oversized reads.
    val sharedBuf = ByteArray(16)
    val chunked = object : InputStream() {
        private val data = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        private var pos = 0
        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len, 3, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }
    check(readExact(chunked, sharedBuf, 10))
    check((0 until 10).all { sharedBuf[it] == (it + 1).toByte() })
    // Reusing the same buffer for a smaller payload (e.g., glow after tile art) overwrites its prefix.
    check(readExact(ByteArrayInputStream(byteArrayOf(42, 43, 44, 45)), sharedBuf, 4))
    check(sharedBuf.sliceArray(0 until 4).contentEquals(byteArrayOf(42, 43, 44, 45)))
    check(!readExact(ByteArrayInputStream(byteArrayOf(1, 2, 3)), sharedBuf, 4))
    check(!readExact(ByteArrayInputStream(ByteArray(20)), sharedBuf, 20))
    check(!readExact(ByteArrayInputStream(ByteArray(0)), sharedBuf, -1))
    println("Apps load policy checks passed: visible filtering and reusable buffer reads.")
}
