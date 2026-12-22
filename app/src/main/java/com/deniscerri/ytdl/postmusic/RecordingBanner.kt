package com.deniscerri.ytdl.postmusic

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi

/**
 * What to do while Instagram is on screen. With the permission to appear on top it is a sign that stays above
 * Instagram; without it, a message that is shown again before the last one fades. Main thread only.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class RecordingBanner(private val context: Context) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var sign: FrameLayout? = null
    private var label: TextView? = null
    private var toast: Toast? = null
    private var toastAt = 0L
    private var closed = false

    fun say(text: String) {
        if (closed) return
        if (label == null && Settings.canDrawOverlays(context)) runCatching { addSign() }
        label?.let {
            if (it.text.toString() != text) it.text = text
            return
        }
        val now = System.currentTimeMillis()
        if (now - toastAt < TOAST_MILLIS) return
        toastAt = now
        toast?.cancel()
        toast = Toast.makeText(context, text, Toast.LENGTH_LONG).also { it.show() }
    }

    fun close() {
        closed = true
        toast?.cancel()
        sign?.let { runCatching { windows.removeView(it) } }
        sign = null
        label = null
    }

    private fun addSign() {
        val text = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(BACKGROUND)
                cornerRadius = dp(16).toFloat()
            }
        }
        val frame = FrameLayout(context).apply {
            setPadding(dp(12), dp(8), dp(12), 0)
            addView(text, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        // At the top, away from the speaker of the photo. It takes the touches it covers: Android makes a sign that
        // lets them through see-through, and Instagram's own text would show behind the words.
        val place = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP }
        windows.addView(frame, place)
        sign = frame
        label = text
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    companion object {
        /** The violet of the app's main buttons */
        private const val BACKGROUND = 0xFF5B57FF.toInt()
        private const val TOAST_MILLIS = 4000L
    }
}
