package com.dessalines.thumbkey.utils

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf

/**
 * How far the keyboard sits in from the left and right edges of the screen, in dp, for a tablet
 * held in both hands. Moves a keyboard on the left to the right, one on the right to the left,
 * and the two sides of the dual and triple positions inward; a centred keyboard stays put. Set in
 * Look and feel, and kept apart from the app's settings database, so settings backups from
 * Thumbkey still import unchanged.
 */
object SideOffset {
    private const val PREFS = "fork_settings"
    const val KEY = "side_offset"
    const val MAX = 400

    private var state: MutableState<Int>? = null

    private fun stateOf(context: Context): MutableState<Int> =
        state ?: mutableStateOf(
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY, 0)
                .coerceIn(0, MAX),
        ).also { state = it }

    fun get(context: Context): Int = stateOf(context).value

    /**
     * The offset the keyboard is drawn with: the one set, but never more than a quarter of the
     * screen's width on each side, so a large offset on a narrow screen can't squeeze the keys away.
     */
    fun effective(context: Context): Int {
        val m = context.resources.displayMetrics
        val screenDp = (m.widthPixels / m.density).toInt()
        return get(context).coerceAtMost(screenDp / 4).coerceAtLeast(0)
    }

    fun set(
        context: Context,
        dp: Int,
    ) {
        val v = dp.coerceIn(0, MAX)
        stateOf(context).value = v
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY, v)
            .apply()
    }
}
