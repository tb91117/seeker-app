package app.tailguard.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * QR decoding with ZXing (pure Java, works offline and without Google Play services), for camera frames and
 * imported images. What the code says is then parsed like pasted text: a mint address, a token link or a
 * Solana Pay URI (`solana:<recipient>?spl-token=<mint>`).
 */
object QrDecoder {

    private val FAST = mapOf<DecodeHintType, Any>(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    private val THOROUGH = FAST + (DecodeHintType.TRY_HARDER to true)

    /**
     * A camera frame's luminance (the Y plane of YUV_420_888), [rowStride] bytes per row. Only a quick pass:
     * the next frame comes a few milliseconds later.
     */
    fun decodeFrame(y: ByteArray, width: Int, height: Int, rowStride: Int = width): String? {
        val data = if (rowStride == width) y else ByteArray(width * height).also { out ->
            for (row in 0 until height) System.arraycopy(y, row * rowStride, out, row * width, width)
        }
        return decode(PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false), thorough = false)
    }

    /** ARGB pixels of an imported picture: a screenshot, a photo of a poster or another phone's screen. */
    fun decodePixels(argb: IntArray, width: Int, height: Int): String? =
        decode(RGBLuminanceSource(width, height, argb), thorough = true)

    fun decode(source: LuminanceSource, thorough: Boolean): String? {
        val hints = if (thorough) THOROUGH else FAST
        val reader = QRCodeReader()
        val candidates = buildList {
            add(BinaryBitmap(HybridBinarizer(source)))
            if (thorough) {
                add(BinaryBitmap(GlobalHistogramBinarizer(source)))
                // Light-on-dark codes (dark-mode screenshots).
                add(BinaryBitmap(HybridBinarizer(source.invert())))
            }
        }
        for (bitmap in candidates) {
            try {
                return reader.decode(bitmap, hints).text?.takeIf { it.isNotBlank() }
            } catch (e: ReaderException) {
                // try the next binarizer
            } catch (e: IllegalArgumentException) {
                return null
            } finally {
                reader.reset()
            }
        }
        return null
    }
}
