package com.example.tvhub

import android.app.Activity
import android.os.Build
import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Auto frame rate (Settings > Player Behavior): switches the TV's refresh rate to match the video
 * (24p films at 24/48 Hz, UK channels at 50 Hz, US at 60 Hz) so motion is smooth, then switches back.
 */
object Afr {
    const val KEY = "afr"
    private var original: Int = 0

    fun enabled() = try { Opt.bool(KEY, false) } catch (_: Exception) { false }

    /** Picks the display mode at the video's size whose refresh rate is a whole multiple of [fps]. */
    fun match(activity: Activity?, fps: Float) {
        if (!enabled() || activity == null || fps <= 1f || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val window = activity.window ?: return
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display else @Suppress("DEPRECATION") window.windowManager.defaultDisplay
        display ?: return
        val cur = display.mode
        if (original == 0) original = cur.modeId
        val best = display.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .mapNotNull { m -> score(m.refreshRate, fps)?.let { m to it } }
            .minByOrNull { it.second }?.first ?: return
        if (best.modeId == cur.modeId) return
        activity.runOnUiThread {
            window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
        }
    }

    /** Lower is better; null when the rate doesn't fit the video. */
    private fun score(rate: Float, fps: Float): Float? {
        val ratio = rate / fps
        val n = ratio.roundToInt()
        if (n < 1 || abs(ratio - n) > 0.02f) return null
        return n.toFloat() + abs(ratio - n) * 10   // 1x before 2x before 5x
    }

    /** Back to the TV's own refresh rate. */
    fun reset(activity: Activity?) {
        if (original == 0 || activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val id = original
        original = 0
        activity.runOnUiThread { activity.window?.let { w -> w.attributes = w.attributes.also { it.preferredDisplayModeId = id } } }
    }

    @Suppress("unused") private fun unused(d: Display) = d
}
