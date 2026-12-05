package com.marios.swipephotocleaner.m06fixture

import android.app.Activity
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Choreographer
import android.os.Bundle
import android.view.View
import android.util.Log
import android.view.MotionEvent

/** Disposable CI-only screen. Real touch must change the rendered content. */
class DisplayProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("spcMotion", false)) {
            setContentView(MotionProbe(this))
            return
        }
        setContentView(View(this).apply {
            setBackgroundColor(Color.rgb(181, 27, 40))
            contentDescription = "CI display probe before touch"
            setOnTouchListener { _, event ->
                if (event.actionMasked in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL))
                    Log.i("SPCDisplayProbe", "touch action=${event.actionMasked} focus=${hasWindowFocus()}")
                false
            }
            setOnClickListener {
                Log.i("SPCDisplayProbe", "real click received")
                setBackgroundColor(Color.rgb(25, 118, 59))
                contentDescription = "CI display probe after touch"
            }
        })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        Log.i("SPCDisplayProbe", "window focus=$hasFocus")
    }
}

/** Independent physical display/encoder calibration, not organizer evidence.
 * One real tap starts ordinary wall-clock 300 ms motion even when the CI
 * default animator scale is zero. No production code, clock or data is touched.
 */
private class MotionProbe(activity: Activity) : View(activity) {
    private val paint = Paint()
    private var accepted = false
    private var started = 0L
    private var progress = 0f
    private val clock = Choreographer.getInstance()
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            progress = ((frameTimeNanos - started) / 300_000_000f).coerceIn(0f, 1f)
            invalidate()
            if (progress < 1f) clock.postFrameCallback(this)
        }
    }

    init {
        contentDescription = "CI temporal display calibration"
        setOnClickListener {
            if (!accepted) {
                accepted = true
                started = System.nanoTime()
                invalidate()
                clock.postFrameCallback(frame)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.YELLOW)
        val shade = (255f * progress).toInt()
        paint.color = Color.rgb(shade, shade, 255 - shade)
        canvas.drawRect(0f, 0f, width * .5f, height.toFloat(), paint)
        paint.color = if (accepted) Color.CYAN else Color.MAGENTA
        canvas.drawRect(width * .47f, height * .90f, width * .53f, height * .94f, paint)
    }

    override fun onDetachedFromWindow() {
        clock.removeFrameCallback(frame)
        super.onDetachedFromWindow()
    }
}
