package com.marios.swipephotocleaner.testsupport

import androidx.activity.ComponentActivity
import android.content.Intent
import android.content.IntentSender
import java.util.concurrent.LinkedBlockingQueue

/**
 * Debug-only blank host for Android's actual MediaStore consent dialogs.
 * Not included in the release variant; never exports an activity.
 */
class ConsentProbeActivity : ComponentActivity() {
    companion object {
        const val REQUEST = 439
        val results = LinkedBlockingQueue<Int>()
    }

    fun ask(sender: IntentSender) {
        @Suppress("DEPRECATION")
        startIntentSenderForResult(sender, REQUEST, null, 0, 0, 0)
    }

    @Deprecated("Activity result API required for the IntentSender test host only")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST) results.offer(resultCode)
    }
}
