package com.threedphoto.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.max

/** One parallax layer: a full-frame bitmap plus how strongly it shifts. */
class Layer(val bitmap: Bitmap, val factor: Float)

object ImageFx {

    /**
     * Draws [layers] back-to-front into [canvas], covering the w x h area.
     * Offset is normalized (-1..1); [depth] scales the total shift.
     * The base layer is scaled up more so its edges never show.
     */
    fun renderLayers(
        canvas: Canvas, layers: List<Layer>, w: Int, h: Int,
        offX: Float, offY: Float, depth: Float,
    ) {
        canvas.drawColor(Color.BLACK)
        if (layers.isEmpty() || w <= 0 || h <= 0) return
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val maxShiftX = w * 0.055f * depth
        val maxShiftY = h * 0.055f * depth
        val dst = RectF()
        for ((i, layer) in layers.withIndex()) {
            val bw = layer.bitmap.width
            val bh = layer.bitmap.height
            if (bw <= 0 || bh <= 0) continue
            val fill = max(w.toFloat() / bw, h.toFloat() / bh)
            val margin = if (i == 0) 0.14f else 0.04f
            val s = fill * (1f + margin)
            val dw = bw * s
            val dh = bh * s
            val cx = w / 2f + offX * maxShiftX * layer.factor
            val cy = h / 2f + offY * maxShiftY * layer.factor
            dst.set(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f)
            canvas.drawBitmap(layer.bitmap, null, dst, paint)
        }
    }

    /** Renders a still composite at the given output size. */
    fun composite(
        layers: List<Layer>, w: Int, h: Int,
        offX: Float, offY: Float, depth: Float,
    ): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        renderLayers(Canvas(out), layers, w, h, offX, offY, depth)
        return out
    }

    /** Red/cyan anaglyph: red channel from [left], green+blue from [right]. */
    fun anaglyph(left: Bitmap, right: Bitmap): Bitmap {
        val w = left.width
        val h = left.height
        val lp = IntArray(w * h)
        val rp = IntArray(w * h)
        left.getPixels(lp, 0, w, 0, 0, w, h)
        right.getPixels(rp, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        for (i in out.indices) {
            out[i] = (0xFF shl 24) or (lp[i] and 0x00FF0000) or (rp[i] and 0x0000FFFF)
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Separable box blur over a float plane (used for depth/detail maps). */
    fun boxBlurFloat(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0 || w <= 0 || h <= 0) return src.copyOf()
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        val win = (2 * radius + 1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (i in -radius..radius) acc += src[row + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc / win
                val drop = (x - radius).coerceIn(0, w - 1)
                val add = (x + radius + 1).coerceIn(0, w - 1)
                acc += src[row + add] - src[row + drop]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (i in -radius..radius) acc += tmp[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = acc / win
                val drop = (y - radius).coerceIn(0, h - 1)
                val add = (y + radius + 1).coerceIn(0, h - 1)
                acc += tmp[add * w + x] - tmp[drop * w + x]
            }
        }
        return out
    }

    /** Returns a downscaled, strongly blurred copy (used for backgrounds). */
    fun blurredCopy(src: Bitmap, scale: Float, radius: Int): Bitmap {
        val w = max(1, (src.width * scale).toInt())
        val h = max(1, (src.height * scale).toInt())
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        var r = FloatArray(px.size)
        var g = FloatArray(px.size)
        var b = FloatArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            r[i] = (c shr 16 and 0xFF).toFloat()
            g[i] = (c shr 8 and 0xFF).toFloat()
            b[i] = (c and 0xFF).toFloat()
        }
        repeat(2) {
            r = boxBlurFloat(r, w, h, radius)
            g = boxBlurFloat(g, w, h, radius)
            b = boxBlurFloat(b, w, h, radius)
        }
        for (i in px.indices) {
            px[i] = (0xFF shl 24) or
                (r[i].toInt().coerceIn(0, 255) shl 16) or
                (g[i].toInt().coerceIn(0, 255) shl 8) or
                b[i].toInt().coerceIn(0, 255)
        }
        small.setPixels(px, 0, w, 0, 0, w, h)
        return small
    }
}
