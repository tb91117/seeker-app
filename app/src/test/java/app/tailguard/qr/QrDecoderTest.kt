package app.tailguard.qr

import app.tailguard.domain.TargetParser
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class QrDecoderTest {

    private val bonk = "DezXAZ8z7PnrnRJjz3wXBoRgixCa6xjnB7YaB1pPB263"

    /** A QR code rendered as ARGB pixels (black on white, or inverted). */
    private fun qr(text: String, size: Int = 360, inverted: Boolean = false): IntArray {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val dark = if (inverted) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        val light = if (inverted) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
        return IntArray(size * size) { i -> if (matrix.get(i % size, i / size)) dark else light }
    }

    @Test
    fun decodesAPlainMintAddress() {
        assertEquals(bonk, QrDecoder.decodePixels(qr(bonk), 360, 360))
    }

    @Test
    fun decodesASolanaPayRequestAndTheParserFindsTheToken() {
        val uri = "solana:9Wz2nxuPMqX5Y2DAHvpwUmBaURb7W6UadDL8DG8f2o4k?amount=5&spl-token=$bonk&label=Shop"
        val text = QrDecoder.decodePixels(qr(uri, 420), 420, 420)
        assertEquals(uri, text)
        assertEquals(bonk, TargetParser.parse(text)!!.address)
    }

    @Test
    fun decodesLightOnDarkCodes() {
        val link = "https://www.geckoterminal.com/solana/tokens/$bonk"
        assertEquals(link, QrDecoder.decodePixels(qr(link, inverted = true), 360, 360))
    }

    @Test
    fun decodesACameraFrameWithRowPadding() {
        val w = 360
        val h = 360
        val stride = 384 // camera planes often pad rows
        val pixels = qr(bonk, w)
        val y = ByteArray(stride * h)
        for (row in 0 until h) for (col in 0 until w) {
            y[row * stride + col] = (if (pixels[row * w + col] == 0xFF000000.toInt()) 16 else 235).toByte()
        }
        assertEquals(bonk, QrDecoder.decodeFrame(y, w, h, stride))
    }

    @Test
    fun noiseHasNoCode() {
        val random = Random(7)
        val noise = IntArray(200 * 200) { if (random.nextBoolean()) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        assertNull(QrDecoder.decodePixels(noise, 200, 200))
    }
}
