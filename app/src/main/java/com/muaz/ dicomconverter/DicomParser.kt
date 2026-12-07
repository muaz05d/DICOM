package com.muaz.dicomconverter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

data class DicomData(
    val width: Int,
    val height: Int,
    val bitsAllocated: Int,
    val bitsStored: Int,
    val highBit: Int,
    val pixelRepresentation: Int,
    val samplesPerPixel: Int,
    val planarConfiguration: Int,
    val photometricInterpretation: String,
    val transferSyntaxUid: String,
    val modality: String,
    val patientName: String,
    val numberOfFrames: Int,
    val rescaleSlope: Double,
    val rescaleIntercept: Double,
    val defaultWindowCenter: Double?,
    val defaultWindowWidth: Double?,
    val isEncapsulated: Boolean,
    val isBigEndian: Boolean,
    val rawPixelData: ByteArray?,
    val encapsulatedFrames: List<ByteArray>
) {
    val isJpegLossless: Boolean
        get() = transferSyntaxUid == TS_JPEG_LOSSLESS_57 ||
                transferSyntaxUid == TS_JPEG_LOSSLESS_70

    val isGrayscaleAdjustable: Boolean
        get() = samplesPerPixel == 1 &&
                (!isEncapsulated || transferSyntaxUid == TS_RLE_LOSSLESS || isJpegLossless)

    companion object {
        const val TS_IMPLICIT_LE = "1.2.840.10008.1.2"
        const val TS_EXPLICIT_LE = "1.2.840.10008.1.2.1"
        const val TS_EXPLICIT_BE = "1.2.840.10008.1.2.2"
        const val TS_RLE_LOSSLESS = "1.2.840.10008.1.2.5"
        const val TS_JPEG_LOSSLESS_57 = "1.2.840.10008.1.2.4.57"
        const val TS_JPEG_LOSSLESS_70 = "1.2.840.10008.1.2.4.70"

        fun describeTransferSyntax(uid: String): String = when (uid) {
            TS_IMPLICIT_LE -> "Uncompressed (Implicit LE)"
            TS_EXPLICIT_LE -> "Uncompressed (Explicit LE)"
            TS_EXPLICIT_BE -> "Uncompressed (Big Endian)"
            TS_RLE_LOSSLESS -> "RLE Lossless"
            "1.2.840.10008.1.2.4.50", "1.2.840.10008.1.2.4.51" -> "JPEG Baseline/Extended"
            TS_JPEG_LOSSLESS_57, TS_JPEG_LOSSLESS_70 -> "JPEG Lossless"
            "1.2.840.10008.1.2.4.80", "1.2.840.10008.1.2.4.81" -> "JPEG-LS"
            "1.2.840.10008.1.2.4.90", "1.2.840.10008.1.2.4.91" -> "JPEG 2000"
            else -> "Bilinmeyen ($uid)"
        }
    }
}

data class FrameStats(
    val minValue: Double,
    val maxValue: Double,
    val suggestedCenter: Double,
    val suggestedWidth: Double
)

object DicomParser {

    private val LONG_VRS = setOf(
        "OB", "OD", "OF", "OL", "OV", "OW", "SQ", "SV", "UC", "UN", "UR", "UT", "UV"
    )

    fun parse(inputStream: InputStream): DicomData {
        val bytes = inputStream.readBytes()
        if (bytes.size < 16) {
            throw IllegalArgumentException("Dosya geçerli bir DICOM verisi içermiyor.")
        }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        var inMetaHeader = false
        var isExplicitVr = true
        var isBigEndian = false

        if (bytes.size >= 132 &&
            bytes[128] == 'D'.code.toByte() &&
            bytes[129] == 'I'.code.toByte() &&
            bytes[130] == 'C'.code.toByte() &&
            bytes[131] == 'M'.code.toByte()
        ) {
            buf.position(132)
            inMetaHeader = true
        } else {
            buf.position(0)
            isExplicitVr = sniffExplicitVr(bytes)
        }

        var transferSyntaxUid = DicomData.TS_IMPLICIT_LE
        var modality = "-"
        var patientName = "-"
        var samplesPerPixel = 1
        var photometricInterpretation = "MONOCHROME2"
        var planarConfiguration = 0
        var numberOfFrames = 1
        var rows = 0
        var cols = 0
        var bitsAllocated = 8
        var bitsStored = 8
        var highBit = 7
        var pixelRepresentation = 0
        var windowCenter: Double? = null
        var windowWidth: Double? = null
        var rescaleIntercept = 0.0
        var rescaleSlope = 1.0

        var isEncapsulated = false
        var rawPixelData: ByteArray? = null
        val encapsulatedFrames = mutableListOf<ByteArray>()

        while (buf.remaining() >= 8) {
            val group = readU16(buf)
            val element = readU16(buf)

            if (inMetaHeader && group != 0x0002) {
                inMetaHeader = false
                buf.position(buf.position() - 4)
                val ts = transferSyntaxUid.trim()
                isExplicitVr = ts != DicomData.TS_IMPLICIT_LE
                isBigEndian = ts == DicomData.TS_EXPLICIT_BE
                buf.order(if (isBigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
                continue
            }

            if (group == 0xFFFE) {
                readU32(buf)
                continue
            }

            val currentExplicit = if (inMetaHeader) true else isExplicitVr
            val (vr, length) = readVrAndLength(buf, currentExplicit)

            val tag = (group shl 16) or element

            if (tag == 0x7FE00010) {
                if (length == 0xFFFFFFFFL) {
                    isEncapsulated = true
                    val fragments = readEncapsulatedFragments(buf)
                    if (numberOfFrames <= 1 && fragments.size > 1) {
                        val merged = ByteArrayOutputStream()
                        fragments.forEach { merged.write(it) }
                        encapsulatedFrames.add(merged.toByteArray())
                    } else {
                        encapsulatedFrames.addAll(fragments)
                    }
                } else {
                    val safeLen = min(length, buf.remaining().toLong()).toInt()
                    val data = ByteArray(safeLen)
                    buf.get(data)
                    rawPixelData = data
                }
                break
            }

            if (length == 0xFFFFFFFFL) {
                skipUndefinedSequence(buf, currentExplicit)
                continue
            }

            if (vr == "SQ") {
                skipBytes(buf, length)
                continue
            }

            if (length > buf.remaining()) {
                break
            }

            val valueLen = length.toInt()
            when (tag) {
                0x00020010 -> transferSyntaxUid = readAscii(buf, valueLen).trim()
                0x00080060 -> modality = readAscii(buf, valueLen).trim().ifEmpty { "-" }
                0x00100010 -> patientName = readAscii(buf, valueLen).replace("^", " ").trim().ifEmpty { "-" }
                0x00280002 -> samplesPerPixel = readNumericU16(buf, valueLen)
                0x00280004 -> photometricInterpretation = readAscii(buf, valueLen).trim().uppercase()
                0x00280006 -> planarConfiguration = readNumericU16(buf, valueLen)
                0x00280008 -> numberOfFrames = readAscii(buf, valueLen).trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
                0x00280010 -> rows = readNumericU16(buf, valueLen)
                0x00280011 -> cols = readNumericU16(buf, valueLen)
                0x00280100 -> bitsAllocated = readNumericU16(buf, valueLen)
                0x00280101 -> bitsStored = readNumericU16(buf, valueLen)
                0x00280102 -> highBit = readNumericU16(buf, valueLen)
                0x00280103 -> pixelRepresentation = readNumericU16(buf, valueLen)
                0x00281050 -> windowCenter = parseFirstDouble(readAscii(buf, valueLen))
                0x00281051 -> windowWidth = parseFirstDouble(readAscii(buf, valueLen))
                0x00281052 -> rescaleIntercept = parseFirstDouble(readAscii(buf, valueLen)) ?: 0.0
                0x00281053 -> rescaleSlope = parseFirstDouble(readAscii(buf, valueLen)) ?: 1.0
                else -> skipBytes(buf, length)
            }
        }

        if (rawPixelData == null && encapsulatedFrames.isEmpty()) {
            throw IllegalStateException("DICOM dosyasında piksel verisi (7FE0,0010) bulunamadı.")
        }

        val actualFrames = if (isEncapsulated && encapsulatedFrames.isNotEmpty()) {
            encapsulatedFrames.size
        } else {
            numberOfFrames
        }

        return DicomData(
            width = cols,
            height = rows,
            bitsAllocated = bitsAllocated,
            bitsStored = bitsStored,
            highBit = highBit,
            pixelRepresentation = pixelRepresentation,
            samplesPerPixel = samplesPerPixel,
            planarConfiguration = planarConfiguration,
            photometricInterpretation = photometricInterpretation,
            transferSyntaxUid = transferSyntaxUid,
            modality = modality,
            patientName = patientName,
            numberOfFrames = actualFrames,
            rescaleSlope = rescaleSlope,
            rescaleIntercept = rescaleIntercept,
            defaultWindowCenter = windowCenter,
            defaultWindowWidth = windowWidth,
            isEncapsulated = isEncapsulated,
            isBigEndian = isBigEndian,
            rawPixelData = rawPixelData,
            encapsulatedFrames = encapsulatedFrames
        )
    }

    fun computeFrameStats(dicom: DicomData, frameIndex: Int): FrameStats {
        if (!dicom.isGrayscaleAdjustable) {
            return FrameStats(0.0, 255.0, 128.0, 255.0)
        }
        val rawFrame = getUncompressedFrameBytes(dicom, frameIndex)
        val pixelCount = dicom.width * dicom.height
        val values = extractMonochromeValues(dicom, rawFrame, pixelCount)

        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY
        for (v in values) {
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        if (!minV.isFinite() || !maxV.isFinite()) {
            return FrameStats(0.0, 255.0, 128.0, 255.0)
        }
        val autoW = max(1.0, maxV - minV)
        val autoC = (minV + maxV) / 2.0
        val wc = dicom.defaultWindowCenter ?: autoC
        val ww = dicom.defaultWindowWidth?.takeIf { it > 0.0 } ?: autoW
        return FrameStats(minV, maxV, wc, ww)
    }

    fun renderFrame(
        dicom: DicomData,
        frameIndex: Int,
        windowCenter: Double? = null,
        windowWidth: Double? = null,
        invert: Boolean = false
    ): Bitmap {
        val safeFrame = frameIndex.coerceIn(0, (dicom.numberOfFrames - 1).coerceAtLeast(0))

        if (dicom.isEncapsulated &&
            dicom.transferSyntaxUid != DicomData.TS_RLE_LOSSLESS &&
            !dicom.isJpegLossless
        ) {
            val frameData = dicom.encapsulatedFrames.getOrNull(safeFrame)
                ?: throw IllegalStateException("Kare verisi bulunamadı.")
            val decoded = BitmapFactory.decodeByteArray(frameData, 0, frameData.size)
                ?: throw UnsupportedOperationException(
                    "Desteklenmeyen sıkıştırma: ${DicomData.describeTransferSyntax(dicom.transferSyntaxUid)}\nUID: ${dicom.transferSyntaxUid}"
                )
            return if (invert) invertBitmap(decoded) else decoded
        }

        if (dicom.width <= 0 || dicom.height <= 0) {
            throw IllegalStateException("Geçersiz görüntü çözünürlüğü (${dicom.width}x${dicom.height}).")
        }

        val rawFrame = getUncompressedFrameBytes(dicom, safeFrame)
        val pixelCount = dicom.width * dicom.height
        val pixels = IntArray(pixelCount)

        if (dicom.samplesPerPixel == 3) {
            val isYbr = dicom.photometricInterpretation.startsWith("YBR")
            if (dicom.planarConfiguration == 1 && !dicom.isJpegLossless) {
                for (i in 0 until pixelCount) {
                    val c0 = rawFrame.getOrElse(i) { 0 }.toInt() and 0xFF
                    val c1 = rawFrame.getOrElse(pixelCount + i) { 0 }.toInt() and 0xFF
                    val c2 = rawFrame.getOrElse(2 * pixelCount + i) { 0 }.toInt() and 0xFF
                    pixels[i] = packColor(c0, c1, c2, isYbr, invert)
                }
            } else {
                for (i in 0 until pixelCount) {
                    val base = i * 3
                    val c0 = rawFrame.getOrElse(base) { 0 }.toInt() and 0xFF
                    val c1 = rawFrame.getOrElse(base + 1) { 0 }.toInt() and 0xFF
                    val c2 = rawFrame.getOrElse(base + 2) { 0 }.toInt() and 0xFF
                    pixels[i] = packColor(c0, c1, c2, isYbr, invert)
                }
            }
        } else {
            val values = extractMonochromeValues(dicom, rawFrame, pixelCount)

            val wc: Double
            val ww: Double
            if (windowCenter != null && windowWidth != null && windowWidth > 0.0) {
                wc = windowCenter
                ww = windowWidth
            } else if (dicom.defaultWindowCenter != null && dicom.defaultWindowWidth != null && dicom.defaultWindowWidth > 0.0) {
                wc = dicom.defaultWindowCenter
                ww = dicom.defaultWindowWidth
            } else {
                var minV = Double.POSITIVE_INFINITY
                var maxV = Double.NEGATIVE_INFINITY
                for (v in values) {
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
                ww = max(1.0, maxV - minV)
                wc = (minV + maxV) / 2.0
            }

            val low = wc - ww / 2.0
            val mono1 = dicom.photometricInterpretation == "MONOCHROME1"
            val shouldInvert = mono1 xor invert

            for (i in 0 until pixelCount) {
                val norm = ((values[i] - low) / ww).coerceIn(0.0, 1.0)
                var gray = (norm * 255.0).toInt()
                if (shouldInvert) gray = 255 - gray
                pixels[i] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
            }
        }

        val bitmap = Bitmap.createBitmap(dicom.width, dicom.height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, dicom.width, 0, 0, dicom.width, dicom.height)
        return bitmap
    }

    private fun getUncompressedFrameBytes(dicom: DicomData, frameIndex: Int): ByteArray {
        val pixelCount = dicom.width * dicom.height
        val bytesPerSample = (dicom.bitsAllocated + 7) / 8
        val frameSize = pixelCount * dicom.samplesPerPixel * bytesPerSample

        if (dicom.transferSyntaxUid == DicomData.TS_RLE_LOSSLESS) {
            val compressed = dicom.encapsulatedFrames.getOrNull(frameIndex)
                ?: throw IllegalStateException("RLE kare verisi bulunamadı.")
            return decodeRleFrame(compressed, pixelCount, dicom.bitsAllocated, dicom.samplesPerPixel)
        }

        if (dicom.isJpegLossless) {
            val compressed = dicom.encapsulatedFrames.getOrNull(frameIndex)
                ?: throw IllegalStateException("JPEG Lossless kare verisi bulunamadı.")
            return JpegLosslessDecoder.decode(compressed, dicom.bitsAllocated)
        }

        val raw = dicom.rawPixelData ?: throw IllegalStateException("Ham piksel verisi eksik.")
        val start = frameIndex * frameSize
        if (start >= raw.size) return raw
        val end = min(start + frameSize, raw.size)
        return raw.copyOfRange(start, end)
    }

    private fun extractMonochromeValues(
        dicom: DicomData,
        rawFrame: ByteArray,
        pixelCount: Int
    ): DoubleArray {
        val out = DoubleArray(pixelCount)
        val is16Bit = dicom.bitsAllocated > 8
        val isBe = dicom.isBigEndian &&
                dicom.transferSyntaxUid != DicomData.TS_RLE_LOSSLESS &&
                !dicom.isJpegLossless
        val shiftRight = if (dicom.isJpegLossless) 0 else (dicom.highBit + 1 - dicom.bitsStored).coerceAtLeast(0)
        val mask = if (dicom.bitsStored >= 16) 0xFFFF else (1 shl dicom.bitsStored) - 1
        val signShift = (32 - dicom.bitsStored).coerceIn(0, 31)

        if (is16Bit) {
            for (i in 0 until pixelCount) {
                val idx = i * 2
                if (idx + 1 >= rawFrame.size) break
                val b0 = rawFrame[idx].toInt() and 0xFF
                val b1 = rawFrame[idx + 1].toInt() and 0xFF
                val rawVal = if (isBe) (b0 shl 8) or b1 else b0 or (b1 shl 8)
                val aligned = rawVal ushr shiftRight
                val sample = if (dicom.pixelRepresentation == 1) {
                    (aligned shl signShift) shr signShift
                } else {
                    aligned and mask
                }
                out[i] = sample * dicom.rescaleSlope + dicom.rescaleIntercept
            }
        } else {
            for (i in 0 until pixelCount) {
                if (i >= rawFrame.size) break
                val sample = if (dicom.pixelRepresentation == 1) {
                    rawFrame[i].toInt()
                } else {
                    rawFrame[i].toInt() and 0xFF
                }
                out[i] = sample * dicom.rescaleSlope + dicom.rescaleIntercept
            }
        }
        return out
    }

    private fun decodeRleFrame(
        compressed: ByteArray,
        pixelCount: Int,
        bitsAllocated: Int,
        samplesPerPixel: Int
    ): ByteArray {
        if (compressed.size < 64) throw IllegalStateException("Bozuk RLE başlığı.")
        val header = ByteBuffer.wrap(compressed, 0, 64).order(ByteOrder.LITTLE_ENDIAN)
        val numSegments = header.int.coerceIn(1, 15)
        val offsets = IntArray(numSegments) { header.int }

        val segments = Array(numSegments) { s ->
            val start = offsets[s]
            val end = if (s + 1 < numSegments && offsets[s + 1] > start) {
                min(offsets[s + 1], compressed.size)
            } else {
                compressed.size
            }
            decodePackBits(compressed, start, end, pixelCount)
        }

        return when {
            samplesPerPixel == 1 && bitsAllocated > 8 && numSegments >= 2 -> {
                val out = ByteArray(pixelCount * 2)
                for (i in 0 until pixelCount) {
                    out[i * 2] = segments[1][i]
                    out[i * 2 + 1] = segments[0][i]
                }
                out
            }
            samplesPerPixel == 3 && numSegments >= 3 -> {
                val out = ByteArray(pixelCount * 3)
                for (i in 0 until pixelCount) {
                    out[i * 3] = segments[0][i]
                    out[i * 3 + 1] = segments[1][i]
                    out[i * 3 + 2] = segments[2][i]
                }
                out
            }
            else -> segments[0]
        }
    }

    private fun decodePackBits(src: ByteArray, start: Int, end: Int, expectedLen: Int): ByteArray {
        val out = ByteArray(expectedLen)
        var pos = start
        var outPos = 0
        while (pos < end && outPos < expectedLen) {
            val n = src[pos++].toInt()
            when {
                n in 0..127 -> {
                    val count = min(n + 1, min(end - pos, expectedLen - outPos))
                    System.arraycopy(src, pos, out, outPos, count)
                    pos += n + 1
                    outPos += count
                }
                n in -127..-1 -> {
                    if (pos >= end) break
                    val value = src[pos++]
                    val count = min(-n + 1, expectedLen - outPos)
                    for (k in 0 until count) {
                        out[outPos++] = value
                    }
                }
                else -> Unit
            }
        }
        return out
    }

    private fun packColor(c0: Int, c1: Int, c2: Int, isYbr: Boolean, invert: Boolean): Int {
        var r: Int
        var g: Int
        var b: Int
        if (isYbr) {
            val y = c0.toDouble()
            val cb = c1 - 128.0
            val cr = c2 - 128.0
            r = (y + 1.402 * cr).toInt().coerceIn(0, 255)
            g = (y - 0.344136 * cb - 0.714136 * cr).toInt().coerceIn(0, 255)
            b = (y + 1.772 * cb).toInt().coerceIn(0, 255)
        } else {
            r = c0
            g = c1
            b = c2
        }
        if (invert) {
            r = 255 - r
            g = 255 - g
            b = 255 - b
        }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun invertBitmap(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = 255 - ((p shr 16) and 0xFF)
            val g = 255 - ((p shr 8) and 0xFF)
            val b = 255 - (p and 0xFF)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun readEncapsulatedFragments(buf: ByteBuffer): List<ByteArray> {
        val fragments = mutableListOf<ByteArray>()
        var isFirstItem = true
        while (buf.remaining() >= 8) {
            val g = readU16(buf)
            val e = readU16(buf)
            val len = readU32(buf)
            if (g == 0xFFFE && e == 0xE0DD) break
            if (g == 0xFFFE && e == 0xE000) {
                val safeLen = min(len, buf.remaining().toLong()).toInt()
                if (isFirstItem) {
                    isFirstItem = false
                    buf.position(buf.position() + safeLen)
                } else if (safeLen > 0) {
                    val frag = ByteArray(safeLen)
                    buf.get(frag)
                    fragments.add(frag)
                }
            } else {
                break
            }
        }
        return fragments
    }

    private fun skipUndefinedSequence(buf: ByteBuffer, explicitVr: Boolean) {
        while (buf.remaining() >= 8) {
            val g = readU16(buf)
            val e = readU16(buf)
            val len = readU32(buf)
            if (g == 0xFFFE && e == 0xE0DD) return
            if (g == 0xFFFE && e == 0xE000) {
                if (len == 0xFFFFFFFFL) {
                    skipUndefinedItem(buf, explicitVr)
                } else {
                    skipBytes(buf, len)
                }
            } else {
                return
            }
        }
    }

    private fun skipUndefinedItem(buf: ByteBuffer, explicitVr: Boolean) {
        while (buf.remaining() >= 8) {
            val g = readU16(buf)
            val e = readU16(buf)
            if (g == 0xFFFE && e == 0xE00D) {
                readU32(buf)
                return
            }
            val (_, len) = readVrAndLength(buf, explicitVr)
            if (len == 0xFFFFFFFFL) {
                skipUndefinedSequence(buf, explicitVr)
            } else {
                skipBytes(buf, len)
            }
        }
    }

    private fun readVrAndLength(buf: ByteBuffer, explicitVr: Boolean): Pair<String, Long> {
        if (!explicitVr) return Pair("", readU32(buf))
        if (buf.remaining() < 4) return Pair("", 0L)
        val c1 = buf.get().toInt().toChar()
        val c2 = buf.get().toInt().toChar()
        val vr = "$c1$c2"
        return if (vr in LONG_VRS) {
            if (buf.remaining() < 6) return Pair(vr, 0L)
            buf.short
            Pair(vr, readU32(buf))
        } else {
            Pair(vr, readU16(buf).toLong())
        }
    }

    private fun sniffExplicitVr(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        val c1 = bytes[4].toInt().toChar()
        val c2 = bytes[5].toInt().toChar()
        return c1 in 'A'..'Z' && c2 in 'A'..'Z'
    }

    private fun readU16(buf: ByteBuffer): Int = buf.short.toInt() and 0xFFFF
    private fun readU32(buf: ByteBuffer): Long = buf.int.toLong() and 0xFFFFFFFFL

    private fun readNumericU16(buf: ByteBuffer, len: Int): Int {
        return if (len >= 2) {
            val v = readU16(buf)
            if (len > 2) skipBytes(buf, (len - 2).toLong())
            v
        } else {
            skipBytes(buf, len.toLong())
            0
        }
    }

    private fun readAscii(buf: ByteBuffer, len: Int): String {
        val arr = ByteArray(len)
        buf.get(arr)
        return String(arr, Charsets.ISO_8859_1).trim('\u0000', ' ')
    }

    private fun parseFirstDouble(raw: String): Double? {
        return raw.split('\\').firstOrNull()?.trim()?.toDoubleOrNull()
    }

    private fun skipBytes(buf: ByteBuffer, count: Long) {
        val next = (buf.position().toLong() + count).coerceAtMost(buf.limit().toLong()).toInt()
        buf.position(next)
    }
}
