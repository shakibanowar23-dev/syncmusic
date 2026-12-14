package com.anowar.syncmusic

import com.anowar.syncmusic.ui.QrCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies [QrCode] by decoding its output from scratch: the matrix is read
 * back (function modules skipped, mask removed, blocks de-interleaved),
 * Reed-Solomon syndromes must be zero, and the byte-mode payload must equal
 * the input. Tables below are transcribed independently of the encoder.
 */
class QrCodeTest {

    private val exampleUrl = "syncmusic://join?ip=192.168.43.1&port=47821&code=1234"

    // EC level M, versions 1..10: (EC codewords per block, block groups as
    // count to data-codewords-per-block, short group first).
    private val ecPerBlock = intArrayOf(10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
    private val blockGroups: Array<List<Pair<Int, Int>>> = arrayOf(
        listOf(1 to 16),
        listOf(1 to 28),
        listOf(1 to 44),
        listOf(2 to 32),
        listOf(2 to 43),
        listOf(4 to 27),
        listOf(4 to 31),
        listOf(2 to 38, 2 to 39),
        listOf(3 to 36, 2 to 37),
        listOf(4 to 43, 1 to 44),
    )
    private val alignmentCenters: Array<IntArray> = arrayOf(
        intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26),
        intArrayOf(6, 30), intArrayOf(6, 34), intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42), intArrayOf(6, 26, 46), intArrayOf(6, 28, 50),
    )

    @Test
    fun matrixSizeMatchesVersion() {
        // Byte capacities at EC-M: v1=14, v2=26, v3=42, v4=62, v5=84, v6=106.
        assertEquals(21, QrCode.encode("A".repeat(14)).size)  // v1
        assertEquals(25, QrCode.encode("A".repeat(15)).size)  // v2
        assertEquals(33, QrCode.encode(exampleUrl).size)      // 53 bytes -> v4
        assertEquals(41, QrCode.encode("A".repeat(100)).size) // v6
        assertEquals(57, QrCode.encode("A".repeat(213)).size) // v10, max
        for (m in listOf(QrCode.encode("x"), QrCode.encode(exampleUrl))) {
            assertTrue(m.all { it.size == m.size }, "matrix must be square")
            assertEquals(0, (m.size - 17) % 4, "size must be 17 + 4*version")
        }
    }

    @Test
    fun smallestVersionIsChosen() {
        val capacities = intArrayOf(14, 26, 42, 62, 84, 106, 122, 152, 180, 213)
        for ((i, cap) in capacities.withIndex()) {
            assertEquals(17 + 4 * (i + 1), QrCode.encode("B".repeat(cap)).size,
                "$cap bytes should fit exactly in version ${i + 1}")
            if (i < capacities.lastIndex) {
                assertEquals(17 + 4 * (i + 2), QrCode.encode("B".repeat(cap + 1)).size,
                    "${cap + 1} bytes should need version ${i + 2}")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            QrCode.encode("B".repeat(214))
        }
    }

    @Test
    fun finderTimingAndDarkModule() {
        val m = QrCode.encode(exampleUrl)
        val size = m.size
        // Finder patterns: 7x7, dark border + 3x3 core, light ring.
        for ((ox, oy) in listOf(0 to 0, size - 7 to 0, 0 to size - 7)) {
            for (dy in 0..6) for (dx in 0..6) {
                val ring = maxOf(kotlin.math.abs(dx - 3), kotlin.math.abs(dy - 3))
                assertEquals(ring != 2, m[oy + dy][ox + dx], "finder at ($ox,$oy) cell ($dx,$dy)")
            }
        }
        // Separators are light.
        for (i in 0..7) {
            assertFalse(m[7][i]); assertFalse(m[i][7])
            assertFalse(m[7][size - 1 - i]); assertFalse(m[i][size - 8])
            assertFalse(m[size - 8][i]); assertFalse(m[size - 1 - i][7])
        }
        // Timing patterns alternate, dark on even coordinates.
        for (i in 8 until size - 8) {
            assertEquals(i % 2 == 0, m[6][i], "horizontal timing at $i")
            assertEquals(i % 2 == 0, m[i][6], "vertical timing at $i")
        }
        // Dark module.
        assertTrue(m[size - 8][8], "dark module at (8, size-8)")
        // Alignment pattern (v4 centre 26,26): dark border + centre, light ring.
        for (dy in -2..2) for (dx in -2..2) {
            val ring = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
            assertEquals(ring != 1, m[26 + dy][26 + dx], "alignment cell ($dx,$dy)")
        }
    }

    @Test
    fun formatBitsDecodeToLevelMAndValidBch() {
        for (text in listOf("x", exampleUrl, "A".repeat(100), "A".repeat(200))) {
            val m = QrCode.encode(text)
            val first = readFormatBits(m, secondCopy = false)
            val second = readFormatBits(m, secondCopy = true)
            assertEquals(first, second, "both format copies must agree")
            val unmasked = first xor 0x5412
            val data = unmasked ushr 10
            assertEquals(0b00, data ushr 3, "EC level indicator must be M (00)")
            assertTrue(data and 0b111 in 0..7, "mask in range")
            // BCH: the 15-bit codeword must be divisible by generator 0x537.
            var rem = unmasked
            for (i in 14 downTo 10) {
                if ((rem ushr i) and 1 != 0) rem = rem xor (0x537 shl (i - 10))
            }
            assertEquals(0, rem, "format BCH remainder must be zero")
        }
    }

    @Test
    fun versionInformationForVersion7Plus() {
        val m = QrCode.encode("A".repeat(200)) // version 10
        val size = m.size
        var bits = 0
        var bitsT = 0
        for (i in 0 until 18) {
            if (m[i / 3][size - 11 + i % 3]) bits = bits or (1 shl i)
            if (m[size - 11 + i % 3][i / 3]) bitsT = bitsT or (1 shl i)
        }
        assertEquals(bits, bitsT, "both version-info copies must agree")
        assertEquals(10, bits ushr 12, "version field")
        var rem = bits
        for (i in 17 downTo 12) {
            if ((rem ushr i) and 1 != 0) rem = rem xor (0x1F25 shl (i - 12))
        }
        assertEquals(0, rem, "version BCH remainder must be zero")
    }

    @Test
    fun payloadRoundTripAndZeroSyndromes() {
        val payloads = listOf(
            "",
            "x",
            exampleUrl,
            "A".repeat(14),          // exact v1 capacity
            "A".repeat(15),          // spills to v2
            "0123456789".repeat(10), // 100 bytes
            "syncmusic://join?ip=10.0.0.5&port=47821&code=9876&name=সিঙ্ক",
            "Z".repeat(213),         // exact v10 capacity
        )
        for (text in payloads) {
            val decoded = decode(QrCode.encode(text))
            assertEquals(text, decoded, "round-trip for ${text.length}-char payload")
        }
    }

    // ------------------------------------------------------------------
    // Independent decoder used only by these tests
    // ------------------------------------------------------------------

    private fun readFormatBits(m: Array<BooleanArray>, secondCopy: Boolean): Int {
        val size = m.size
        var bits = 0
        fun put(i: Int, dark: Boolean) { if (dark) bits = bits or (1 shl i) }
        if (!secondCopy) {
            for (i in 0..5) put(i, m[i][8])
            put(6, m[7][8]); put(7, m[8][8]); put(8, m[8][7])
            for (i in 9..14) put(i, m[8][14 - i])
        } else {
            for (i in 0..7) put(i, m[8][size - 1 - i])
            for (i in 8..14) put(i, m[size - 15 + i][8])
        }
        return bits
    }

    private fun functionModules(version: Int): Array<BooleanArray> {
        val size = 17 + 4 * version
        val f = Array(size) { BooleanArray(size) }
        fun mark(x: Int, y: Int) { if (x in 0 until size && y in 0 until size) f[y][x] = true }
        for (i in 0 until size) { mark(6, i); mark(i, 6) }          // timing
        for (y in 0..7) for (x in 0..7) {                            // finders+separators
            mark(x, y); mark(size - 1 - x, y); mark(x, size - 1 - y)
        }
        val centers = alignmentCenters[version - 1]
        for ((i, cy) in centers.withIndex()) for ((j, cx) in centers.withIndex()) {
            val corner = (i == 0 && j == 0) || (i == 0 && j == centers.lastIndex) ||
                (i == centers.lastIndex && j == 0)
            if (!corner) for (dy in -2..2) for (dx in -2..2) mark(cx + dx, cy + dy)
        }
        for (i in 0..8) { mark(8, i); mark(i, 8) }                   // format, copy 1
        for (i in 0..7) mark(size - 1 - i, 8)                        // format, copy 2
        for (i in 0..7) mark(8, size - 1 - i)                        // incl. dark module
        if (version >= 7) for (i in 0 until 18) {                    // version info
            mark(size - 11 + i % 3, i / 3); mark(i / 3, size - 11 + i % 3)
        }
        return f
    }

    private fun maskApplies(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (y / 2 + x / 3) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }

    /** Extracts codewords, de-interleaves, checks syndromes, returns payload. */
    private fun decode(m: Array<BooleanArray>): String {
        val size = m.size
        val version = (size - 17) / 4
        val mask = ((readFormatBits(m, false) xor 0x5412) ushr 10) and 0b111
        val function = functionModules(version)

        // Zigzag read, unmasking data modules.
        val bits = ArrayList<Boolean>()
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val y = if (((right + 1) and 2) == 0) size - 1 - vert else vert
                    if (!function[y][x]) bits.add(m[y][x] xor maskApplies(mask, x, y))
                }
            }
            right -= 2
        }
        val codewords = IntArray(bits.size / 8) { i ->
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or if (bits[i * 8 + j]) 1 else 0
            v
        }

        // De-interleave into blocks.
        val groups = blockGroups[version - 1]
        val dataLens = groups.flatMap { (count, len) -> List(count) { len } }
        val ecLen = ecPerBlock[version - 1]
        assertEquals(dataLens.sum() + ecLen * dataLens.size, codewords.size,
            "total codewords for version $version")
        val blocks = dataLens.map { IntArray(it + ecLen) }
        var pos = 0
        for (i in 0 until dataLens.max()) {
            for ((b, len) in dataLens.withIndex()) {
                if (i < len) blocks[b][i] = codewords[pos++]
            }
        }
        for (i in 0 until ecLen) {
            for ((b, len) in dataLens.withIndex()) blocks[b][len + i] = codewords[pos++]
        }
        assertEquals(codewords.size, pos)

        // Reed-Solomon syndromes: each block polynomial must vanish at
        // alpha^0 .. alpha^(ecLen-1) in GF(256)/0x11D.
        for ((b, block) in blocks.withIndex()) {
            for (s in 0 until ecLen) {
                assertEquals(0, gfEvaluate(block, gfPow(2, s)),
                    "block $b syndrome $s (version $version)")
            }
        }

        // Parse byte-mode bitstream from concatenated data codewords.
        val data = blocks.withIndex().flatMap { (b, block) -> block.take(dataLens[b]) }
        var bitPos = 0
        fun read(n: Int): Int {
            var v = 0
            repeat(n) {
                v = (v shl 1) or ((data[bitPos / 8] ushr (7 - bitPos % 8)) and 1)
                bitPos++
            }
            return v
        }
        assertEquals(0b0100, read(4), "byte mode indicator")
        val count = read(if (version <= 9) 8 else 16)
        val bytes = ByteArray(count) { read(8).toByte() }
        return String(bytes, Charsets.UTF_8)
    }

    // GF(256) with primitive polynomial 0x11D, via exp/log tables.
    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x; gfLog[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) gfExp[i] = gfExp[i - 255]
    }

    private fun gfPow(base: Int, exp: Int): Int =
        if (base == 0) 0 else gfExp[(gfLog[base] * exp) % 255]

    private fun gfEvaluate(polyHighestFirst: IntArray, x: Int): Int {
        var result = 0
        for (coef in polyHighestFirst) {
            result = if (result == 0 || x == 0) coef
            else gfExp[gfLog[result] + gfLog[x]] xor coef
        }
        return result
    }
}
