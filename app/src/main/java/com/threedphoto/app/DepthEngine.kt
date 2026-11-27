package com.threedphoto.app

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Builds the parallax layers for a photo.
 *
 * Best path: ML Kit subject segmentation — a real cutout of the main subject
 * over a blurred copy of the photo. Used when segmentation succeeds and the
 * subject covers a sensible share of the frame.
 *
 * General path (works on ANY image — landscapes, buildings, screenshots,
 * flat graphics): a depth map estimated from the image itself, split into
 * near / mid / far layers that shift at different rates.
 */
object DepthEngine {

    class Result(val layers: List<Layer>, val smartCutout: Boolean)

    suspend fun buildLayers(src: Bitmap): Result {
        val fg = trySegment(src)
        if (fg != null && fg.width == src.width && fg.height == src.height) {
            val coverage = alphaCoverage(fg)
            if (coverage in 0.02..0.90) {
                val bg = ImageFx.blurredCopy(src, 0.3f, 16)
                return Result(listOf(Layer(bg, 0.25f), Layer(fg, 1.0f)), smartCutout = true)
            }
        }
        return Result(depthLayers(src), smartCutout = false)
    }

    // ---- ML Kit subject segmentation ---------------------------------------

    private suspend fun trySegment(src: Bitmap): Bitmap? {
        val segmenter = try {
            val options = SubjectSegmenterOptions.Builder()
                .enableForegroundBitmap()
                .build()
            SubjectSegmentation.getClient(options)
        } catch (e: Exception) {
            return null
        }
        val deferred = CompletableDeferred<Bitmap?>()
        try {
            segmenter.process(InputImage.fromBitmap(src, 0))
                .addOnSuccessListener { result -> deferred.complete(result.foregroundBitmap) }
                .addOnFailureListener { deferred.complete(null) }
        } catch (e: Exception) {
            try { segmenter.close() } catch (_: Exception) {}
            return null
        }
        // The first call may wait for the Play-services model download.
        val bmp = try {
            withTimeoutOrNull(30_000) { deferred.await() }
        } catch (e: Exception) {
            null
        }
        try { segmenter.close() } catch (_: Exception) {}
        return bmp
    }

    private fun alphaCoverage(bmp: Bitmap): Double {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var opaque = 0
        var total = 0
        var i = 0
        while (i < px.size) {
            if ((px[i] ushr 24) > 110) opaque++
            total++
            i += 13
        }
        return if (total == 0) 0.0 else opaque.toDouble() / total
    }

    // ---- General depth-map path --------------------------------------------

    /**
     * Depth estimate = vertical gradient (bottom of the frame reads as
     * nearer) + local detail/contrast (textured areas read as nearer than
     * smooth sky/walls) + a mild center bias. Smoothed, normalized, then
     * split into soft near and mid masks over a softened base (far) layer.
     */
    private fun depthLayers(src: Bitmap): List<Layer> {
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)

        val gray = FloatArray(n)
        for (i in 0 until n) {
            val c = px[i]
            gray[i] = (0.299f * (c shr 16 and 0xFF) +
                0.587f * (c shr 8 and 0xFF) +
                0.114f * (c and 0xFF)) / 255f
        }
        val soft = ImageFx.boxBlurFloat(gray, w, h, max(4, w / 90))
        var dMax = 0.0001f
        val detail = FloatArray(n)
        for (i in 0 until n) {
            val d = abs(gray[i] - soft[i])
            detail[i] = d
            if (d > dMax) dMax = d
        }

        var depth = FloatArray(n)
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        for (y in 0 until h) {
            val v = if (h > 1) y.toFloat() / (h - 1) else 0.5f
            for (x in 0 until w) {
                val i = y * w + x
                val dx = (x - cx) / max(1f, cx)
                val dy = (y - cy) / max(1f, cy)
                val center = exp(-(dx * dx + dy * dy) / 0.9f)
                depth[i] = 0.55f * v + 0.30f * (detail[i] / dMax) + 0.15f * center
            }
        }
        val smoothR = max(6, w / 42)
        depth = ImageFx.boxBlurFloat(depth, w, h, smoothR)
        depth = ImageFx.boxBlurFloat(depth, w, h, smoothR)

        var mn = Float.MAX_VALUE
        var mx = -Float.MAX_VALUE
        for (d in depth) {
            if (d < mn) mn = d
            if (d > mx) mx = d
        }
        val range = max(0.0001f, mx - mn)
        val nearMask = FloatArray(n)
        val midMask = FloatArray(n)
        for (i in 0 until n) {
            val d = (depth[i] - mn) / range
            nearMask[i] = smoothstep(0.58f, 0.78f, d)
            midMask[i] = smoothstep(0.30f, 0.48f, d) * (1f - smoothstep(0.56f, 0.76f, d))
        }

        val nearBmp = applyMask(px, w, h, nearMask)
        val midBmp = applyMask(px, w, h, midMask)
        val base = ImageFx.blurredCopy(src, 0.5f, 8)
        return listOf(
            Layer(base, 0.18f),
            Layer(midBmp, 0.55f),
            Layer(nearBmp, 1.0f),
        )
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun applyMask(px: IntArray, w: Int, h: Int, mask: FloatArray): Bitmap {
        val out = IntArray(px.size)
        for (i in px.indices) {
            val a = (mask[i] * 255f).toInt().coerceIn(0, 255)
            out[i] = (a shl 24) or (px[i] and 0x00FFFFFF)
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
