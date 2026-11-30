package com.marios.swipephotocleaner.m06fixture

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.View

/** Disposable CI-only screen. Real touch must change the rendered content. */
class DisplayProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(View(this).apply {
            setBackgroundColor(Color.rgb(181, 27, 40))
            contentDescription = "CI display probe before touch"
            setOnClickListener {
                setBackgroundColor(Color.rgb(25, 118, 59))
                contentDescription = "CI display probe after touch"
            }
        })
    }
}
