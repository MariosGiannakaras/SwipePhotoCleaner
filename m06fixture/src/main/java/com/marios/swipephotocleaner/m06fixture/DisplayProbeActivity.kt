package com.marios.swipephotocleaner.m06fixture

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.util.Log
import android.view.MotionEvent

/** Disposable CI-only screen. Real touch must change the rendered content. */
class DisplayProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
