package com.anowar.syncmusic.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * Self-contained QR Code encoder (ISO/IEC 18004), written from the spec.
 * No external libraries.
 *
 * Scope (deliberately narrow, everything SyncMusic needs):
 *  - Byte mode only (payload encoded as UTF-8)
 *  - Error-correction level M only
 *  - Versions 1..10, smallest version that fits is chosen
 *    (version 10-M holds up to 213 bytes, well above our ~55-byte join URL)
 *  - Mask chosen by the four penalty rules of the spec
 *
 * [encode] uses no Android APIs and is unit-testable on the JVM.
 */
object QrCode {

    /**
     * Encodes [text] and returns the square module matrix WITHOUT quiet zone.
     * `result[y][x] == true` means a dark module. Size is `17 + 4 * version`.
     *
     * @throws IllegalArgumentException if the UTF-8 payload exceeds version 10-M
     *         byte capacity (213 bytes).
     */
    fun encode(text: String): Array<BooleanArray> {
        val payload = text.toByteArray(Charsets.UTF_8)
        val version = chooseVersion(payload.size)
        val dataCodewords = makeDataCodewords(payload, version)
        val finalCodewords = addEccAndInterleave(dataCodewords, version)

        // Try every mask, keep the one with the lowest penalty score.
        var best: Array<BooleanArray>? = null
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0..7) {
            val matrix = drawMatrix(version, finalCodewords, mask)
            val penalty = penaltyScore(matrix)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                best = matrix
            }
        }
        return best!!
    }

    /**
     * Renders [text] as a [sizePx] x [sizePx] bitmap: black modules on white,
     * including the mandatory 4-module quiet zone on every side.
     */
    fun toBitmap(text: String, sizePx: Int): Bitmap {
        require(sizePx > 0) { "sizePx must be positive" }
        val matrix = encode(text)
        val modules = matrix.size + 2 * QUIET_ZONE
        val cell = sizePx.toFloat() / modules
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            color = Color.BLACK
            isAntiAlias = false
        }
        for (y in matrix.indices) {
            for (x in matrix.indices) {
                if (matrix[y][x]) {
                    val left = (x + QUIET_ZONE) * cell
                    val top = (y + QUIET_ZONE) * cell
                    // +1px overlap avoids hairline gaps from float rounding.
                    canvas.drawRect(left, top, left + cell + 1f, top + cell + 1f, paint)
                }
            }
        }
        return bitmap
    }

    private const val QUIET_ZONE = 4
    private const val MIN_VERSION = 1
    private const val MAX_VERSION = 10

    // ------------------------------------------------------------------
    // Capacity / block tables for EC level M, versions 1..10.
    // (ISO/IEC 18004 Table 9: number of error correction codewords and blocks)
    // ------------------------------------------------------------------

    /** EC codewords per block, indexed by version - 1. */
    private val ECC_PER_BLOCK_M = intArrayOf(10, 16, 26, 18, 24, 16, 18, 22, 22, 26)

    /** Number of EC blocks, indexed by version - 1. */
    private val NUM_BLOCKS_M = intArrayOf(1, 1, 1, 2, 2, 4, 4, 4, 5, 5)

    /** Alignment pattern centre coordinates, indexed by version - 1. */
    private val ALIGNMENT_CENTERS: Array<IntArray> = arrayOf(
        intArrayOf(),                  // 1
        intArrayOf(6, 18),             // 2
        intArrayOf(6, 22),             // 3
        intArrayOf(6, 26),             // 4
        intArrayOf(6, 30),             // 5
        intArrayOf(6, 34),             // 6
        intArrayOf(6, 22, 38),         // 7
        intArrayOf(6, 24, 42),         // 8
        intArrayOf(6, 26, 46),         // 9
        intArrayOf(6, 28, 50),         // 10
    )

    /** Remainder bits after the final codeword, indexed by version - 1. */
    private val REMAINDER_BITS = intArrayOf(0, 7, 7, 7, 7, 7, 0, 0, 0, 0)

    /** Total codewords (data + EC) that fit in the symbol. */
    private fun totalCodewords(version: Int): Int {
        // Raw data modules formula from the spec.
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val numAlign = version / 7 + 2
            result -= (25 * numAlign - 10) * numAlign - 55
            if (version >= 7) result -= 36
        }
        return result / 8
    }

    /** Data codewords available at EC level M. */
    private fun dataCodewords(version: Int): Int =
        totalCodewords(version) - ECC_PER_BLOCK_M[version - 1] * NUM_BLOCKS_M[version - 1]

    /** Character-count field width for byte mode. */
    private fun countBits(version: Int): Int = if (version <= 9) 8 else 16

    private fun chooseVersion(payloadBytes: Int): Int {
        for (version in MIN_VERSION..MAX_VERSION) {
            val neededBits = 4 + countBits(version) + payloadBytes * 8
            if (neededBits <= dataCodewords(version) * 8) return version
        }
        throw IllegalArgumentException(
            "Payload of $payloadBytes bytes exceeds QR version $MAX_VERSION-M byte capacity"
        )
    }

    // ------------------------------------------------------------------
    // Bitstream -> data codewords
    // ------------------------------------------------------------------

    private class BitBuffer {
        val bits = ArrayList<Boolean>()
        fun append(value: Int, length: Int) {
            for (i in length - 1 downTo 0) bits.add(((value ushr i) and 1) != 0)
        }
        val size: Int get() = bits.size
    }

    private fun makeDataCodewords(payload: ByteArray, version: Int): ByteArray {
        val capacityBits = dataCodewords(version) * 8
        val bb = BitBuffer()
        bb.append(0b0100, 4)                        // byte mode indicator
        bb.append(payload.size, countBits(version)) // character count
        for (b in payload) bb.append(b.toInt() and 0xFF, 8)

        // Terminator and padding to a codeword boundary.
        bb.append(0, minOf(4, capacityBits - bb.size))
        bb.append(0, (8 - bb.size % 8) % 8)
        // Pad bytes 0xEC, 0x11 alternating.
        var pad = 0xEC
        while (bb.size < capacityBits) {
            bb.append(pad, 8)
            pad = pad xor 0xEC xor 0x11
        }

        val out = ByteArray(capacityBits / 8)
        for (i in out.indices) {
            var byte = 0
            for (j in 0 until 8) byte = (byte shl 1) or if (bb.bits[i * 8 + j]) 1 else 0
            out[i] = byte.toByte()
        }
        return out
    }

    // ------------------------------------------------------------------
    // Reed-Solomon over GF(256), primitive polynomial x^8+x^4+x^3+x^2+1 (0x11D),
    // generator element 2. Generator polynomial roots are alpha^0..alpha^(n-1).
    // ------------------------------------------------------------------

    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            if (((y ushr i) and 1) != 0) z = z xor x
        }
        return z and 0xFF
    }

    /** Coefficients (highest degree first, leading 1 omitted) of the RS divisor. */
    private fun rsDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree) // starts as polynomial "1"
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in result.indices) {
                result[j] = gfMultiply(result[j].toInt() and 0xFF, root).toByte()
                if (j + 1 < result.size) {
                    result[j] = (result[j].toInt() xor (result[j + 1].toInt() and 0xFF)).toByte()
                }
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    private fun rsRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val result = ByteArray(divisor.size)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor (result[0].toInt() and 0xFF)
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.size - 1] = 0
            for (i in result.indices) {
                result[i] = (result[i].toInt() xor
                    gfMultiply(divisor[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return result
    }

    /**
     * Splits data into blocks (short group first, then long group differing by
     * one codeword), computes EC per block, and interleaves data then EC.
     */
    private fun addEccAndInterleave(data: ByteArray, version: Int): ByteArray {
        val numBlocks = NUM_BLOCKS_M[version - 1]
        val eccLen = ECC_PER_BLOCK_M[version - 1]
        val total = totalCodewords(version)
        val shortBlockLen = total / numBlocks          // total codewords in a short block
        val longBlocks = total % numBlocks             // blocks with one extra data codeword
        val shortDataLen = shortBlockLen - eccLen

        val divisor = rsDivisor(eccLen)
        val blocks = ArrayList<ByteArray>(numBlocks)   // each: data || ecc
        var offset = 0
        for (i in 0 until numBlocks) {
            val dataLen = shortDataLen + if (i >= numBlocks - longBlocks) 1 else 0
            val blockData = data.copyOfRange(offset, offset + dataLen)
            offset += dataLen
            blocks.add(blockData + rsRemainder(blockData, divisor))
        }

        // Interleave data codewords first (short blocks contribute one fewer),
        // then interleave the EC codewords.
        val out = ByteArray(total)
        var pos = 0
        val maxDataLen = shortDataLen + if (longBlocks > 0) 1 else 0
        for (i in 0 until maxDataLen) {
            for (block in blocks) {
                val dataLen = block.size - eccLen
                if (i < dataLen) out[pos++] = block[i]
            }
        }
        for (i in 0 until eccLen) {
            for (block in blocks) out[pos++] = block[block.size - eccLen + i]
        }
        check(pos == total) { "Interleaving produced $pos of $total codewords" }
        return out
    }

    // ------------------------------------------------------------------
    // Matrix drawing
    // ------------------------------------------------------------------

    private fun drawMatrix(version: Int, codewords: ByteArray, mask: Int): Array<BooleanArray> {
        val size = version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        fun setFunction(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y][x] = dark
                isFunction[y][x] = true
            }
        }

        // Timing patterns (drawn first; finder patterns overwrite the ends).
        for (i in 0 until size) {
            setFunction(6, i, i % 2 == 0)
            setFunction(i, 6, i % 2 == 0)
        }

        // Finder patterns with separators, at three corners.
        fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    if (dist != 2 && dist != 4) setFunction(cx + dx, cy + dy, true)
                    else setFunction(cx + dx, cy + dy, false)
                }
            }
        }
        finder(3, 3)
        finder(size - 4, 3)
        finder(3, size - 4)

        // Alignment patterns (skipping the three that would overlap finders).
        val centers = ALIGNMENT_CENTERS[version - 1]
        for ((i, cy) in centers.withIndex()) {
            for ((j, cx) in centers.withIndex()) {
                val overlapsFinder = (i == 0 && j == 0) ||
                    (i == 0 && j == centers.lastIndex) ||
                    (i == centers.lastIndex && j == 0)
                if (overlapsFinder) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        setFunction(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
                    }
                }
            }
        }

        // Reserve format information areas (filled in after masking) and draw
        // version information for version >= 7.
        drawFormatBits(modules, isFunction, 0) // placeholder values; marks function modules
        if (version >= 7) {
            var rem = version
            repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
            val bits = (version shl 12) or rem
            for (i in 0 until 18) {
                val dark = ((bits ushr i) and 1) != 0
                setFunction(size - 11 + i % 3, i / 3, dark)
                setFunction(i / 3, size - 11 + i % 3, dark)
            }
        }

        // Place data bits in the zigzag, applying the mask to data modules only.
        var bitIndex = 0
        val totalBits = codewords.size * 8 + REMAINDER_BITS[version - 1]
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5 // skip vertical timing column
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunction[y][x]) {
                        var dark = false
                        if (bitIndex < codewords.size * 8) {
                            dark = ((codewords[bitIndex ushr 3].toInt() ushr (7 - (bitIndex and 7))) and 1) != 0
                        }
                        if (maskApplies(mask, x, y)) dark = !dark
                        modules[y][x] = dark
                        bitIndex++
                    }
                }
            }
            right -= 2
        }
        check(bitIndex == totalBits) { "Placed $bitIndex bits, expected $totalBits" }

        drawFormatBits(modules, isFunction, mask)
        return modules
    }

    /**
     * Writes both copies of the 15-bit format information (EC level M = 0b00)
     * plus the always-dark module, marking them as function modules.
     */
    private fun drawFormatBits(
        modules: Array<BooleanArray>,
        isFunction: Array<BooleanArray>,
        mask: Int,
    ) {
        val size = modules.size
        val data = mask // EC level M indicator bits are 00, so data = 0b00mmm
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        val bits = ((data shl 10) or rem) xor 0x5412

        fun set(x: Int, y: Int, dark: Boolean) {
            modules[y][x] = dark
            isFunction[y][x] = true
        }
        fun bit(i: Int) = ((bits ushr i) and 1) != 0

        // First copy, around the top-left finder.
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6))
        set(8, 8, bit(7))
        set(7, 8, bit(8))
        for (i in 9..14) set(14 - i, 8, bit(i))

        // Second copy, split along the other two finders.
        for (i in 0..7) set(size - 1 - i, 8, bit(i))
        for (i in 8..14) set(8, size - 15 + i, bit(i))
        set(8, size - 8, true) // dark module
    }

    private fun maskApplies(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> (y / 2 + x / 3) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
        else -> throw IllegalArgumentException("mask $mask")
    }

    // ------------------------------------------------------------------
    // Mask penalty evaluation (spec rules 1-4)
    // ------------------------------------------------------------------

    private fun penaltyScore(m: Array<BooleanArray>): Int {
        val size = m.size
        var score = 0

        // Rule 1: runs of >=5 same-colour modules in rows/columns.
        for (y in 0 until size) {
            score += runPenalty(size) { x -> m[y][x] }
            score += runPenalty(size) { x -> m[x][y] }
        }

        // Rule 2: 2x2 blocks of the same colour.
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = m[y][x]
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3
            }
        }

        // Rule 3: finder-like patterns 1011101 with a 4-module light run on
        // either side (treated as preceded/followed by quiet zone at edges).
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (x + 7 <= size && isFinderLike { dx -> m[y][x + dx] }) {
                    if ((x >= 4 && (x - 4 until x).all { !m[y][it] }) ||
                        (x + 11 <= size && (x + 7 until x + 11).all { !m[y][it] })
                    ) score += 40
                }
                if (y + 7 <= size && isFinderLike { dy -> m[y + dy][x] }) {
                    if ((y >= 4 && (y - 4 until y).all { !m[it][x] }) ||
                        (y + 11 <= size && (y + 7 until y + 11).all { !m[it][x] })
                    ) score += 40
                }
            }
        }

        // Rule 4: deviation of dark-module ratio from 50%, in 5% steps.
        val dark = m.sumOf { row -> row.count { it } }
        val total = size * size
        val k = maxOf(0, (kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1)
        score += k * 10

        return score
    }

    private inline fun runPenalty(length: Int, cell: (Int) -> Boolean): Int {
        var score = 0
        var runColor = cell(0)
        var runLength = 1
        for (i in 1 until length) {
            if (cell(i) == runColor) {
                runLength++
            } else {
                if (runLength >= 5) score += 3 + (runLength - 5)
                runColor = cell(i)
                runLength = 1
            }
        }
        if (runLength >= 5) score += 3 + (runLength - 5)
        return score
    }

    private inline fun isFinderLike(cell: (Int) -> Boolean): Boolean =
        cell(0) && !cell(1) && cell(2) && cell(3) && cell(4) && !cell(5) && cell(6)
}
