package com.threedphoto.app

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.min

/**
 * Minimal GIF89a encoder written for this app: fixed 256-color 3-3-2
 * palette and standard LZW compression. No native code, no dependencies.
 */
class GifEncoder(private val width: Int, private val height: Int) {

    private class Frame(val pixels: ByteArray, val delayMs: Int)

    private val frames = mutableListOf<Frame>()

    private val palette = IntArray(256) { i ->
        val r = ((i shr 5) and 0x7) * 255 / 7
        val g = ((i shr 2) and 0x7) * 255 / 7
        val b = (i and 0x3) * 255 / 3
        (r shl 16) or (g shl 8) or b
    }

    fun addFrame(bitmap: Bitmap, delayMs: Int) {
        val scaled = if (bitmap.width == width && bitmap.height == height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        }
        val px = IntArray(width * height)
        scaled.getPixels(px, 0, width, 0, 0, width, height)
        val idx = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val r3 = (c shr 16 and 0xFF) shr 5
            val g3 = (c shr 8 and 0xFF) shr 5
            val b2 = (c and 0xFF) shr 6
            idx[i] = ((r3 shl 5) or (g3 shl 2) or b2).toByte()
        }
        frames.add(Frame(idx, delayMs))
    }

    fun encode(out: OutputStream) {
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(out, width)
        writeShort(out, height)
        out.write(0xF7) // global color table, 256 entries
        out.write(0)    // background color index
        out.write(0)    // pixel aspect ratio
        for (c in palette) {
            out.write(c shr 16 and 0xFF)
            out.write(c shr 8 and 0xFF)
            out.write(c and 0xFF)
        }
        // NETSCAPE2.0 looping extension (loop forever)
        out.write(0x21)
        out.write(0xFF)
        out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3)
        out.write(1)
        writeShort(out, 0)
        out.write(0)

        for (f in frames) {
            out.write(0x21) // graphic control extension
            out.write(0xF9)
            out.write(4)
            out.write(0)
            writeShort(out, (f.delayMs / 10).coerceIn(2, 65535))
            out.write(0)
            out.write(0)
            out.write(0x2C) // image descriptor
            writeShort(out, 0)
            writeShort(out, 0)
            writeShort(out, width)
            writeShort(out, height)
            out.write(0)
            out.write(8) // LZW minimum code size
            val compressed = lzw(f.pixels)
            var off = 0
            while (off < compressed.size) {
                val chunk = min(255, compressed.size - off)
                out.write(chunk)
                out.write(compressed, off, chunk)
                off += chunk
            }
            out.write(0) // block terminator
        }
        out.write(0x3B)
        out.flush()
    }

    private fun writeShort(out: OutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write(v shr 8 and 0xFF)
    }

    private fun lzw(data: ByteArray): ByteArray {
        val result = ByteArrayOutputStream()
        val minCode = 8
        val clear = 1 shl minCode // 256
        val eoi = clear + 1       // 257
        var codeSize = minCode + 1
        var nextCode = eoi + 1
        var dict = HashMap<Int, Int>()
        var bitBuffer = 0
        var bitCount = 0

        fun emit(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                result.write(bitBuffer and 0xFF)
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }

        fun resetDict() {
            dict = HashMap()
            nextCode = eoi + 1
            codeSize = minCode + 1
        }

        emit(clear)
        var prefix = data[0].toInt() and 0xFF
        for (i in 1 until data.size) {
            val k = data[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val existing = dict[key]
            if (existing != null) {
                prefix = existing
            } else {
                emit(prefix)
                if (nextCode > 4095) {
                    emit(clear)
                    resetDict()
                } else {
                    dict[key] = nextCode++
                    if (nextCode >= (1 shl codeSize) && codeSize < 12) codeSize++
                }
                prefix = k
            }
        }
        emit(prefix)
        emit(eoi)
        if (bitCount > 0) result.write(bitBuffer and 0xFF)
        return result.toByteArray()
    }
}
