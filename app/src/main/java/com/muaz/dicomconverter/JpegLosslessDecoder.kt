package com.muaz.dicomconverter

object JpegLosslessDecoder {

    private class HuffmanTable(counts: IntArray, private val values: IntArray) {
        private val minCode = IntArray(17)
        private val maxCode = IntArray(17) { -1 }
        private val valPtr = IntArray(17)

        init {
            var code = 0
            var idx = 0
            for (len in 1..16) {
                val count = counts[len]
                if (count > 0) {
                    valPtr[len] = idx
                    minCode[len] = code
                    maxCode[len] = code + count - 1
                    idx += count
                    code += count
                }
                code = code shl 1
            }
        }

        fun decode(reader: BitReader): Int {
            var code = 0
            for (len in 1..16) {
                code = (code shl 1) or reader.readBit()
                val max = maxCode[len]
                if (max >= 0 && code <= max) {
                    val index = valPtr[len] + (code - minCode[len])
                    return if (index in values.indices) values[index] else 0
                }
            }
            return 0
        }
    }

    private class BitReader(private val data: ByteArray, startPos: Int) {
        var pos = startPos
        private var bitBuf = 0
        private var bitCount = 0

        private fun nextByte(): Int {
            if (pos >= data.size) return 0
            val b = data[pos++].toInt() and 0xFF
            if (b == 0xFF) {
                while (pos < data.size) {
                    val next = data[pos++].toInt() and 0xFF
                    if (next == 0x00) return 0xFF
                    if (next == 0xFF) continue
                    // Marker (RST veya EOI) denk geldi, geri al
                    pos -= 2
                    return 0
                }
            }
            return b
        }

        fun readBit(): Int {
            if (bitCount == 0) {
                bitBuf = nextByte()
                bitCount = 8
            }
            bitCount--
            return (bitBuf ushr bitCount) and 1
        }

        fun readBits(n: Int): Int {
            var result = 0
            for (i in 0 until n) {
                result = (result shl 1) or readBit()
            }
            return result
        }

        fun skipRestartMarker() {
            bitBuf = 0
            bitCount = 0
            while (pos + 1 < data.size) {
                if ((data[pos].toInt() and 0xFF) == 0xFF) {
                    val m = data[pos + 1].toInt() and 0xFF
                    if (m == 0xFF) {
                        pos++
                        continue
                    }
                    if (m in 0xD0..0xD7) {
                        pos += 2
                    }
                    return
                } else {
                    pos++
                }
            }
        }
    }

    fun decode(data: ByteArray, bitsAllocated: Int): ByteArray {
        var pos = 0

        fun readU8(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else 0
        fun readU16(): Int {
            val hi = readU8()
            val lo = readU8()
            return (hi shl 8) or lo
        }

        var precision = 8
        var height = 0
        var width = 0
        var numComponents = 1
        var restartInterval = 0
        val componentIds = IntArray(4)
        val huffmanTables = arrayOfNulls<HuffmanTable>(4)

        var selectionValue = 1
        var pointTransform = 0
        val scanTableIds = IntArray(4)
        var scanStart = -1

        while (pos + 1 < data.size) {
            if (readU8() != 0xFF) continue
            var marker = readU8()
            while (marker == 0xFF && pos < data.size) {
                marker = readU8()
            }
            if (marker == 0x00 || marker == 0xD8) continue // SOI veya dolgu
            if (marker == 0xD9) break // EOI
            if (marker in 0xD0..0xD7 || marker == 0x01) continue

            val segLen = readU16()
            val segEnd = (pos + segLen - 2).coerceAtMost(data.size)

            when (marker) {
                0xC3, 0xC7 -> { // SOF3 / SOF7 (Lossless Huffman)
                    precision = readU8()
                    height = readU16()
                    width = readU16()
                    numComponents = readU8().coerceIn(1, 4)
                    for (i in 0 until numComponents) {
                        componentIds[i] = readU8()
                        readU8() // sampling factors
                        readU8() // quant table
                    }
                }
                0xC4 -> { // DHT (Huffman Tablosu)
                    while (pos < segEnd) {
                        val tcTh = readU8()
                        val th = tcTh and 0x0F
                        val counts = IntArray(17)
                        var total = 0
                        for (len in 1..16) {
                            counts[len] = readU8()
                            total += counts[len]
                        }
                        val values = IntArray(total) { readU8() }
                        if (th in 0..3) {
                            huffmanTables[th] = HuffmanTable(counts, values)
                        }
                    }
                }
                0xDD -> { // DRI (Restart Interval)
                    restartInterval = readU16()
                }
                0xDA -> { // SOS (Start of Scan)
                    val ns = readU8().coerceIn(1, 4)
                    for (i in 0 until ns) {
                        val cs = readU8()
                        val tdTa = readU8()
                        val td = (tdTa ushr 4) and 0x0F
                        val compIdx = (0 until numComponents).firstOrNull { componentIds[it] == cs } ?: i
                        if (compIdx in 0..3) {
                            scanTableIds[compIdx] = td
                        }
                    }
                    selectionValue = readU8()
                    readU8() // Se
                    val ahAl = readU8()
                    pointTransform = ahAl and 0x0F
                    scanStart = segEnd
                    break
                }
            }
            pos = segEnd
        }

        if (scanStart < 0 || width <= 0 || height <= 0) {
            throw IllegalStateException("JPEG Lossless akışı (SOF3/SOS) çözümlenemedi.")
        }

        val reader = BitReader(data, scanStart)
        val use16BitOutput = bitsAllocated > 8 || precision > 8
        val out = ByteArray(width * height * numComponents * if (use16BitOutput) 2 else 1)

        val defaultPred = 1 shl ((precision - pointTransform - 1).coerceIn(0, 15))
        val mask = if (precision <= 8) 0xFF else 0xFFFF

        var prevRow = IntArray(width * numComponents)
        var currRow = IntArray(width * numComponents)

        var mcuSinceRestart = 0
        var restartRow = 0
        val totalPixels = width * height

        for (y in 0 until height) {
            for (x in 0 until width) {
                for (c in 0 until numComponents) {
                    val table = huffmanTables[scanTableIds[c]]
                        ?: huffmanTables[0]
                        ?: throw IllegalStateException("Huffman tablosu eksik.")

                    val ssss = table.decode(reader)
                    val diff = when (ssss) {
                        0 -> 0
                        16 -> 32768
                        in 1..15 -> {
                            val v = reader.readBits(ssss)
                            val half = 1 shl (ssss - 1)
                            if (v < half) v - ((1 shl ssss) - 1) else v
                        }
                        else -> 0
                    }

                    val px = when {
                        mcuSinceRestart == 0 -> {
                            restartRow = y
                            defaultPred
                        }
                        y == restartRow && x > 0 -> currRow[(x - 1) * numComponents + c]
                        x == 0 -> prevRow[c]
                        else -> {
                            val ra = currRow[(x - 1) * numComponents + c]
                            val rb = prevRow[x * numComponents + c]
                            val rc = prevRow[(x - 1) * numComponents + c]
                            when (selectionValue) {
                                1 -> ra
                                2 -> rb
                                3 -> rc
                                4 -> ra + rb - rc
                                5 -> ra + ((rb - rc) shr 1)
                                6 -> rb + ((ra - rc) shr 1)
                                7 -> (ra + rb) shr 1
                                else -> ra
                            }
                        }
                    }

                    val recon = (px + diff) and mask
                    currRow[x * numComponents + c] = recon

                    val sample = if (pointTransform > 0) (recon shl pointTransform) and mask else recon
                    val sampleIdx = (y * width + x) * numComponents + c
                    if (use16BitOutput) {
                        val byteIdx = sampleIdx * 2
                        out[byteIdx] = (sample and 0xFF).toByte()
                        out[byteIdx + 1] = ((sample ushr 8) and 0xFF).toByte()
                    } else {
                        out[sampleIdx] = (sample and 0xFF).toByte()
                    }
                }

                mcuSinceRestart++
                val processed = y * width + x + 1
                if (restartInterval > 0 && mcuSinceRestart == restartInterval && processed < totalPixels) {
                    reader.skipRestartMarker()
                    mcuSinceRestart = 0
                }
            }

            val tmp = prevRow
            prevRow = currRow
            currRow = tmp
        }

        return out
    }
}
