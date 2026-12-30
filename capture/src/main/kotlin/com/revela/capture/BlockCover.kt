package com.revela.capture

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/** Hides a page for the moment it takes to leave it, and says why. It always goes away by itself. */
internal class BlockCover(private val service: AccessibilityService) {

    enum class Reason(val text: String) {
        SITE("This site is blocked"),
        BROWSER("Only Chrome opens while sites are blocked, because Revela can't check other browsers"),
        SETTINGS("Blocking is on.\nTo change this, turn it off in Revela with your code."),
    }

    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: View? = null
    private var shownFor: Reason? = null
    private val remove = Runnable {
        view?.let { runCatching { windows.removeViewImmediate(it) } }
        view = null
        shownFor = null
    }

    fun show(reason: Reason) {
        if (view == null || shownFor != reason) {
            remove.run()
            val text = TextView(service).apply {
                text = reason.text
                textSize = 20f
                gravity = Gravity.CENTER
                val side = (32 * resources.displayMetrics.density).toInt()
                setPadding(side, side, side, side)
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.rgb(24, 24, 27))
            }
            // Not focusable: the page below stays the one that is left.
            val place = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE,
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    fitInsetsTypes = 0
                } else {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            try {
                windows.addView(text, place)
                view = text
                shownFor = reason
            } catch (e: RuntimeException) { // leaving the page matters more than covering it
                Log.w("Revela", "No cover", e)
            }
        }
        stayFor(LONGEST_MS)
    }

    /** Leaves enough time to read it. */
    fun hide() {
        if (view != null && !leaving) {
            leaving = true
            main.removeCallbacks(remove)
            main.postDelayed(remove, READ_MS)
        }
    }

    private var leaving = false

    private fun stayFor(ms: Long) {
        leaving = false
        main.removeCallbacks(remove)
        main.postDelayed(remove, ms)
    }

    private companion object {
        const val LONGEST_MS = 3_000L
        const val READ_MS = 1_200L
    }
}
