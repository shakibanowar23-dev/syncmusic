package com.anowar.syncmusic

import com.anowar.syncmusic.network.Protocol
import com.anowar.syncmusic.ui.QrCode
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Proves our hand-written QR encoder produces codes a real decoder (ZXing) can read. */
class QrDecodeTest {

    private class MatrixSource(private val m: Array<BooleanArray>) :
        LuminanceSource(m[0].size + 8, m.size + 8) {
        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val r = row?.takeIf { it.size >= width } ?: ByteArray(width)
            for (x in 0 until width) {
                val mx = x - 4; val my = y - 4
                val dark = my in m.indices && mx in m[0].indices && m[my][mx]
                r[x] = if (dark) 0 else 255.toByte()
            }
            return r
        }
        override fun getMatrix(): ByteArray {
            val out = ByteArray(width * height)
            for (y in 0 until height) {
                val row = getRow(y, null)
                System.arraycopy(row, 0, out, y * width, width)
            }
            return out
        }
    }

    @Test
    fun qrPayloadDecodesWithZxing() {
        val payload = Protocol.joinLink("192.168.43.1", 47821, "1234",
            hostName = "Redmi 12", ssid = "My Hotspot", pass = "secret123")
        val matrix = QrCode.encode(payload)
        // Scale up 8x like a phone camera would see it.
        val scale = 8
        val big = Array(matrix.size * scale) { y ->
            BooleanArray(matrix[0].size * scale) { x -> matrix[y / scale][x / scale] }
        }
        val bitmap = BinaryBitmap(HybridBinarizer(MatrixSource(big)))
        val decoded = QRCodeReader().decode(bitmap).text
        assertEquals(payload, decoded)
    }
}
