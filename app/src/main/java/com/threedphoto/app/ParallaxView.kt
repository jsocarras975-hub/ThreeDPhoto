package com.threedphoto.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Live parallax preview. The shown offset eases toward
 * (sensor tilt + finger drag), so motion feels smooth and responsive.
 */
class ParallaxView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var layers: List<Layer> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    var depth: Float = 0.6f
        set(value) {
            field = value
            invalidate()
        }

    /** Latest tilt target from the rotation sensor, -1..1. */
    @Volatile var sensorX = 0f
    @Volatile var sensorY = 0f

    private var dragX = 0f
    private var dragY = 0f
    private var curX = 0f
    private var curY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downDragX = 0f
    private var downDragY = 0f

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        textSize = 46f
        textAlign = Paint.Align.CENTER
    }

    /** Called on each sensor event; eases the shown offset toward the target. */
    fun onSensorFrame() {
        ease(0.22f)
        invalidate()
    }

    private fun ease(amount: Float) {
        val tx = (sensorX + dragX).coerceIn(-1f, 1f)
        val ty = (sensorY + dragY).coerceIn(-1f, 1f)
        curX += (tx - curX) * amount
        curY += (ty - curY) * amount
    }

    fun currentOffsetX(): Float = curX
    fun currentOffsetY(): Float = curY

    fun resetView() {
        sensorX = 0f
        sensorY = 0f
        dragX = 0f
        dragY = 0f
        curX = 0f
        curY = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (layers.isEmpty()) {
            canvas.drawColor(Color.BLACK)
            canvas.drawText("Pick a photo to make it 3D", width / 2f, height / 2f, hintPaint)
            return
        }
        ImageFx.renderLayers(canvas, layers, width, height, curX, curY, depth)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downDragX = dragX
                downDragY = dragY
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (width > 0) {
                    dragX = (downDragX + (event.x - downX) / (width * 0.28f)).coerceIn(-1f, 1f)
                }
                if (height > 0) {
                    dragY = (downDragY + (event.y - downY) / (height * 0.28f)).coerceIn(-1f, 1f)
                }
                ease(0.4f)
                invalidate()
            }
        }
        return true
    }
}
